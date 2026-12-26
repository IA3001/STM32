package com.mine.hmi;
import android.Manifest;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import com.google.gson.JsonObject;
import com.mine.hmi.ai.Detection;
import com.mine.hmi.ai.HelmetDecisionEngine;
import com.mine.hmi.ai.HelmetSafetyController;
import com.mine.hmi.ai.HelmetSelfCheckRunner;
import com.mine.hmi.data.CloudConfig;
import com.mine.hmi.data.MineDispatchState;
import com.mine.hmi.data.VehicleTelemetry;
import com.mine.hmi.net.DispatchClient;
import com.mine.hmi.net.IotdaClient;
import com.mine.hmi.ui.OverlayView;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Locale;
public class MainActivity extends AppCompatActivity implements HelmetSafetyController.Listener {
    private static final int REQUEST_CAMERA = 1001;
    private static final int PAGE_SAFETY = 0;
    private static final int PAGE_DRIVER = 1;
    private static final int PAGE_OVERVIEW = 2;
    private static final int PAGE_CONTROL = 3;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm:ss", Locale.CHINA);
    private CloudConfig config;
    private IotdaClient iotdaClient;
    private DispatchClient dispatchClient;
    private HelmetSafetyController helmetController;
    private HelmetSelfCheckRunner selfCheckRunner;
    private View overviewContainer;
    private View controlContainer;
    private View safetyContainer;
    private View driverContainer;
    private TextView navSafety;
    private TextView navDriver;
    private TextView navOverview;
    private TextView navControl;
    private Switch swLamp;
    private Switch swHelmet;
    private int currentPage = PAGE_SAFETY;
    private boolean inFlightShadow = false;
    private boolean shadowAvailable;
    private boolean commandInFlight;
    private VehicleTelemetry lastTelemetry;
    private Boolean pendingLampTarget = null;
    private Instant previousLampSample;
    private Instant lampSentAt;
    private long pendingLampSince;
    private long lastVisionAttemptAt;
    private boolean uploadInFlight = false;
    private boolean departureInFlight;
    private String lastUploadSummary = "局域网回报：未触发";
    private boolean inSelfCheck = false;
    private MineDispatchState lastDispatchState;
    private final Runnable cloudPoll = new Runnable() {
        @Override public void run() {
            refreshShadow();
            mainHandler.postDelayed(this, 2500L);
        }
    };
    private final Runnable dispatchPoll = new Runnable() {
        @Override public void run() {
            refreshDispatch();
            mainHandler.postDelayed(this, 1000L);
        }
    };
    private void refreshDispatch() {
        CloudConfig target = config;
        dispatchClient.fetchStateAsync(target, new DispatchClient.StateCallback() {
            @Override public void onState(MineDispatchState state) {
                if (!isCurrentDispatch(target)) return;
                lastDispatchState = state;
                renderDispatchState();
            }
            @Override public void onError(String message) {
                if (!isCurrentDispatch(target)) return;
                lastDispatchState = null;
                renderDriverDefaults();
                t(R.id.tvDispatchStatus).setText("调度连接失败：" + shortText(message, 18));
                t(R.id.tvDispatchStatus).setTextColor(getColor(R.color.red));
            }
        });
    }
    private boolean isCurrentDispatch(CloudConfig target) {
        return config == target && !isDestroyed();
    }
    private final Runnable pendingTick = new Runnable() {
        @Override public void run() {
            renderLampState();
            if (pendingLampTarget != null) mainHandler.postDelayed(this, 400L);
        }
    };
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        config = CloudConfig.load(this);
        if (getLastCustomNonConfigurationInstance() instanceof String token) config.token = token;
        iotdaClient = new IotdaClient();
        dispatchClient = new DispatchClient();
        selfCheckRunner = new HelmetSelfCheckRunner(this);
        overviewContainer = findViewById(R.id.overviewContainer);
        controlContainer = findViewById(R.id.controlContainer);
        safetyContainer = findViewById(R.id.safetyContainer);
        driverContainer = findViewById(R.id.driverContainer);
        navSafety = findViewById(R.id.navSafety);
        navDriver = findViewById(R.id.navDriver);
        navOverview = findViewById(R.id.navOverview);
        navControl = findViewById(R.id.navControl);
        swLamp = findViewById(R.id.swLamp);
        swHelmet = findViewById(R.id.swHelmet);
        findViewById(R.id.btnSettings).setOnClickListener(v -> showSettingsDialog());
        navSafety.setOnClickListener(v -> showPage(PAGE_SAFETY));
        navDriver.setOnClickListener(v -> showPage(PAGE_DRIVER));
        navOverview.setOnClickListener(v -> showPage(PAGE_OVERVIEW));
        navControl.setOnClickListener(v -> showPage(PAGE_CONTROL));
        findViewById(R.id.btnGoControl).setOnClickListener(v -> showPage(PAGE_CONTROL));
        findViewById(R.id.btnGoSafety).setOnClickListener(v -> showPage(PAGE_SAFETY));
        findViewById(R.id.btnOverviewRefresh).setOnClickListener(v -> refreshShadow());
        swLamp.setOnClickListener(v -> onLampSwitchClicked());
        swHelmet.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (inSelfCheck) return;
            if (isChecked && !hasCameraPermission()) {
                requestCameraPermission();
                return;
            }
            helmetController.setDetectionEnabled(isChecked);
            if (!isChecked) {
                t(R.id.tvSafetyBanner).setText("头盔模型检测已暂停");
                t(R.id.tvSafetyBanner).setTextColor(getColor(R.color.muted));
            }
        });
        SeekBar seek = findViewById(R.id.seekConfidence);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                float threshold = 0.25f + progress * 0.01f;
                t(R.id.tvConfLabel).setText(String.format(Locale.CHINA, "置信度阈值 %.2f", threshold));
                helmetController.setConfidenceThreshold(threshold);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { }
        });
        findViewById(R.id.btnSwitchLens).setOnClickListener(v -> {
            exitSelfCheck();
            boolean nextBack = !helmetController.isLensBack();
            helmetController.setLensBack(nextBack);
            ((Button) v).setText(nextBack ? "切换前置镜头" : "切换后置镜头");
        });
        findViewById(R.id.btnTestWorn).setOnClickListener(v -> runSelfCheck("selfcheck_worn.jpg", "自检：戴帽样图"));
        findViewById(R.id.btnTestNoHelmet).setOnClickListener(v -> runSelfCheck("selfcheck_no_helmet.jpg", "自检：无帽样图"));
        findViewById(R.id.btnExitSelfCheck).setOnClickListener(v -> exitSelfCheck());
        findViewById(R.id.btnDriverConfirm).setOnClickListener(v -> onDriverConfirmClicked());
        helmetController = new HelmetSafetyController(this, this, findViewById(R.id.previewView), (OverlayView) findViewById(R.id.overlayView), this);
        updateConnectionLabels();
        renderLampState();
        renderDriverDefaults();
        showPage(PAGE_SAFETY);
    }
    private void showPage(int page) {
        currentPage = page;
        overviewContainer.setVisibility(page == PAGE_OVERVIEW ? View.VISIBLE : View.GONE);
        controlContainer.setVisibility(page == PAGE_CONTROL ? View.VISIBLE : View.GONE);
        safetyContainer.setVisibility(page == PAGE_SAFETY ? View.VISIBLE : View.GONE);
        driverContainer.setVisibility(page == PAGE_DRIVER ? View.VISIBLE : View.GONE);
        updateNav(navSafety, page == PAGE_SAFETY);
        updateNav(navDriver, page == PAGE_DRIVER);
        updateNav(navOverview, page == PAGE_OVERVIEW);
        updateNav(navControl, page == PAGE_CONTROL);
        if (page == PAGE_SAFETY) {
            if (!inSelfCheck) startCameraIfAllowed();
        } else {
            if (inSelfCheck) exitSelfCheck(false);
            helmetController.stopCamera();
        }
    }
    private void updateNav(TextView item, boolean selected) {
        item.setSelected(selected);
        item.setTextColor(getColor(selected ? R.color.amber : R.color.text));
        item.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
    }
    private boolean hasCameraPermission() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }
    private void startCameraIfAllowed() {
        if (!hasCameraPermission()) {
            t(R.id.tvCameraBadge).setText("等待摄像头权限");
            requestCameraPermission();
            return;
        }
        helmetController.start();
    }
    private void requestCameraPermission() {
        ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA);
    }
    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_CAMERA) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                if (!inSelfCheck && currentPage == PAGE_SAFETY) startCameraIfAllowed();
            } else {
                t(R.id.tvCameraBadge).setText("未授权摄像头权限");
                t(R.id.tvSafetyBanner).setText("可先用右侧“样图自检”验证模型，或授权摄像头后实拍");
            }
        }
    }
    private void runSelfCheck(final String assetName, final String label) {
        inSelfCheck = true;
        selfCheckRunner.cancel();
        helmetController.stopCamera();
        final float threshold = 0.25f + ((SeekBar) findViewById(R.id.seekConfidence)).getProgress() * 0.01f;
        findViewById(R.id.ivSelfCheck).setVisibility(View.VISIBLE);
        findViewById(R.id.btnExitSelfCheck).setVisibility(View.VISIBLE);
        t(R.id.tvSafetyBanner).setText(label + "：正在加载样图与 ONNX 模型…");
        t(R.id.tvSafetyBanner).setTextColor(getColor(R.color.amber));
        selfCheckRunner.run(assetName, label, threshold, new HelmetSelfCheckRunner.Callback() {
            @Override public void onStart(String l) {
                t(R.id.tvModelStatus).setText("自检推理中 · " + l);
                t(R.id.tvModelStatus).setTextColor(getColor(R.color.amber));
            }
            @Override public void onResult(Bitmap image, List<Detection> detections, HelmetDecisionEngine.Result result, long elapsedMs, String l) {
                if (isFinishing()) return;
                ((ImageView) findViewById(R.id.ivSelfCheck)).setImageBitmap(image);
                ((OverlayView) findViewById(R.id.overlayView)).setFrame(detections, image.getWidth(), image.getHeight());
                t(R.id.tvCameraBadge).setText("离线自检 · 原始测试图（非摄像头画面）");
                t(R.id.tvCameraBadge).setTextColor(getColor(R.color.amber));
                t(R.id.tvModelStatus).setText("模型运行正常 · 单张样图耗时 " + elapsedMs + " ms");
                t(R.id.tvModelStatus).setTextColor(getColor(R.color.green));
                t(R.id.tvFpsBadge).setText("自检 " + elapsedMs + " ms/帧");
                renderVerdict(result, true);
                uploadHelmetEvent(visionResult(result.verdict), "test_fixture", "样图自检");
            }
            @Override public void onError(String message) {
                t(R.id.tvModelStatus).setText(message);
                t(R.id.tvModelStatus).setTextColor(getColor(R.color.red));
                t(R.id.tvSafetyBanner).setText(message);
                t(R.id.tvSafetyBanner).setTextColor(getColor(R.color.red));
            }
        });
    }
    private void exitSelfCheck() {
        exitSelfCheck(true);
    }
    private void exitSelfCheck(boolean resumeCamera) {
        inSelfCheck = false;
        selfCheckRunner.cancel();
        findViewById(R.id.ivSelfCheck).setVisibility(View.GONE);
        ((ImageView) findViewById(R.id.ivSelfCheck)).setImageDrawable(null);
        findViewById(R.id.btnExitSelfCheck).setVisibility(View.GONE);
        helmetController.setDetectionEnabled(swHelmet.isChecked());
        if (resumeCamera && currentPage == PAGE_SAFETY && swHelmet.isChecked()) startCameraIfAllowed();
    }
    private void onDriverConfirmClicked() {
        MineDispatchState task = lastDispatchState;
        if (departureInFlight || task == null || !task.canConfirmDeparture()) return;
        CloudConfig target = config;
        departureInFlight = true;
        renderDispatchState();
        dispatchClient.confirmDepartureAsync(target, task, new DispatchClient.StateCallback() {
            @Override public void onState(MineDispatchState state) {
                if (!isCurrentDispatch(target)) return;
                departureInFlight = false;
                lastDispatchState = state;
                renderDispatchState();
            }
            @Override public void onError(String message) {
                if (!isCurrentDispatch(target)) return;
                departureInFlight = false;
                lastDispatchState = null;
                renderDriverDefaults();
                t(R.id.tvDriverActionHint).setText("发车未确认：" + message);
                t(R.id.tvDriverActionHint).setTextColor(getColor(R.color.red));
                refreshDispatch();
            }
        });
    }
    private void renderDriverDefaults() {
        t(R.id.tvDriverDispatchUrl).setText(config.hasDispatchTarget() ? config.dispatchBaseUrl : "未配置局域网地址");
        t(R.id.tvDispatchStatus).setText(config.hasDispatchTarget() ? "等待同步" : "调度地址待配置");
        t(R.id.tvDispatchStatus).setTextColor(getColor(R.color.muted));
        t(R.id.tvTaskVehicle).setText("大屏车辆：" + config.dispatchVehicleId);
        t(R.id.tvDriverPhase).setText("待命");
        t(R.id.tvDriverReason).setText("大屏派车后，此处同步显示本车运单");
        t(R.id.tvDriverLane).setText("车道状态：待同步");
        t(R.id.tvDriverLane).setTextColor(getColor(R.color.muted));
        t(R.id.tvDriverHelmetEcho).setText("等待本轮回报");
        t(R.id.tvDriverHelmetMeta).setText("");
        t(R.id.tvDriverActionHint).setText(config.hasDispatchTarget() ? "等待调度状态"
                : "请在连接设置填写本组大屏地址（如 http://电脑IP:8765）");
        t(R.id.tvDriverActionHint).setTextColor(getColor(R.color.muted));
        updateStepViews("IDLE");
        Button btn = findViewById(R.id.btnDriverConfirm);
        btn.setEnabled(false);
        styleConfirmButton(btn, false);
    }
    private void renderDispatchState() {
        MineDispatchState s = lastDispatchState;
        if (s == null) return;
        t(R.id.tvDispatchStatus).setText("调度在线");
        t(R.id.tvDispatchStatus).setTextColor(getColor(R.color.green));
        t(R.id.tvTaskVehicle).setText("大屏车辆：" + s.vehicleId);
        t(R.id.tvDriverPhase).setText(s.phaseLabel());
        t(R.id.tvDriverReason).setText(!s.vehicleFound ? "大屏中找不到该车号，请检查连接设置"
                : s.taskId.isEmpty() ? "本车暂无运单" : "运单：" + s.taskId);
        boolean laneClear = Boolean.TRUE.equals(s.departureAreaClear);
        boolean laneOccupied = Boolean.FALSE.equals(s.departureAreaClear);
        t(R.id.tvDriverLane).setText("车道状态：" + (!s.isWaitingForDriver() || s.departureAreaClear == null
                ? "未确认" : laneClear ? "已清空" : "占用")
                + "    封闭路段：" + s.closedRoadCount + " 条");
        t(R.id.tvDriverLane).setTextColor(getColor(s.isWaitingForDriver() && laneOccupied ? R.color.red : R.color.muted));
        updateStepViews(s.phase);
        Button btn = findViewById(R.id.btnDriverConfirm);
        boolean canConfirm = s.canConfirmDeparture() && !departureInFlight;
        btn.setEnabled(canConfirm);
        styleConfirmButton(btn, canConfirm);
        t(R.id.tvDriverActionHint).setText(departureInFlight ? "等待大屏确认…"
                : canConfirm ? "通道已清空，可以确认仿真发车" : "等待本车检查与大屏确认通道清空");
        t(R.id.tvDriverActionHint).setTextColor(getColor(canConfirm ? R.color.green : R.color.muted));
        String echo;
        switch (s.helmetVerdict) {
            case "WORN": echo = "大屏收到：已佩戴头盔"; break;
            case "SUSPECTED_NO_HELMET": echo = "大屏收到：疑似无帽"; break;
            case "UNKNOWN": echo = "大屏收到：结果不确定"; break;
            default: echo = "等待本轮回报";
        }
        t(R.id.tvDriverHelmetEcho).setText(echo);
        String srcLabel = "android_camera".equals(s.helmetSource) ? "来源：平板摄像头"
                : "test_fixture".equals(s.helmetSource) ? "来源：测试输入" : "";
        t(R.id.tvDriverHelmetMeta).setText(srcLabel);
    }
    private void updateStepViews(String phase) {
        int activeGroup;
        boolean doneAll = "DONE".equals(phase);
        switch (phase) {
            case "TO_LOAD": activeGroup = 0; break;
            case "LOADING": activeGroup = 1; break;
            case "WAIT_DRIVER": activeGroup = 2; break;
            case "HAULING": case "WAIT_ROUTE": case "WAIT_UNLOAD": case "UNLOADING": activeGroup = 3; break;
            default: activeGroup = -1;
        }
        for (int i = 0; i < 4; i++) {
            TextView tv = t(i == 0 ? R.id.step0 : i == 1 ? R.id.step1 : i == 2 ? R.id.step2 : R.id.step3);
            boolean current = activeGroup == i;
            boolean done = doneAll || (activeGroup >= 0 && i < activeGroup);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(8f);
            bg.setColor(getColor(current ? R.color.amber_dark : done ? R.color.green_dark : R.color.panel_alt));
            tv.setBackground(bg);
            tv.setTextColor(getColor(current ? R.color.amber : done ? R.color.green : R.color.muted));
        }
    }
    private void styleConfirmButton(Button btn, boolean enabled) {
        btn.setBackgroundTintList(ColorStateList.valueOf(getColor(enabled ? R.color.green : R.color.panel_alt)));
        btn.setTextColor(getColor(enabled ? R.color.black : R.color.muted));
    }
    private void onLampSwitchClicked() {
        if (commandInFlight || pendingLampTarget != null || !canControlLamp()) {
            swLamp.setChecked(lastTelemetry != null && lastTelemetry.lampOn());
            return;
        }
        final boolean desiredOn = swLamp.isChecked();
        final CloudConfig targetConfig = config;
        previousLampSample = lastTelemetry.sampledAt;
        lampSentAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        commandInFlight = true;
        swLamp.setEnabled(false);
        t(R.id.tvLampPending).setTextColor(getColor(R.color.amber));
        t(R.id.tvLampPending).setText("正在向 IoTDA 提交命令…");
        t(R.id.tvControlNotice).setText("命令发送中，尚未视为板端已执行");
        iotdaClient.sendLampAsync(targetConfig, desiredOn, new IotdaClient.Callback<String>() {
            @Override public void onSuccess(String value) {
                if (targetConfig != config) return;
                commandInFlight = false;
                pendingLampTarget = desiredOn;
                pendingLampSince = SystemClock.elapsedRealtime();
                t(R.id.tvCommandLog).setText("最近命令：" + value + "\n发送时间：" + timeFormat.format(new Date()));
                mainHandler.removeCallbacks(pendingTick);
                mainHandler.post(pendingTick);
                mainHandler.postDelayed(MainActivity.this::refreshShadow, 900L);
            }
            @Override public void onError(String message) {
                if (targetConfig != config) return;
                commandInFlight = false;
                renderLampState();
                t(R.id.tvLampPending).setText("命令未确认：" + message);
                t(R.id.tvLampPending).setTextColor(getColor(R.color.red));
                t(R.id.tvControlNotice).setText("请核对实体灯和下一帧上报");
                t(R.id.tvCommandLog).setText("最近命令失败：" + message);
            }
        });
    }
    private void refreshShadow() {
        if (inFlightShadow || config == null || !config.isCloudReady()) {
            if (config != null && !config.isCloudReady()) updateConnectionLabels();
            return;
        }
        inFlightShadow = true;
        final CloudConfig targetConfig = config;
        iotdaClient.fetchShadowAsync(targetConfig, new IotdaClient.Callback<VehicleTelemetry>() {
            @Override public void onSuccess(VehicleTelemetry value) {
                if (targetConfig != config) return;
                inFlightShadow = false;
                shadowAvailable = true;
                lastTelemetry = value;
                renderTelemetry();
            }
            @Override public void onError(String message) {
                if (targetConfig != config) return;
                inFlightShadow = false;
                shadowAvailable = false;
                TextView nav = findViewById(R.id.navCloudStatus);
                nav.setText("IoTDA 异常");
                nav.setTextColor(getColor(R.color.red));
                t(R.id.tvOverviewBadge).setText("同步失败");
                t(R.id.tvControlNotice).setText("影子同步失败：" + message);
                t(R.id.tvLastSync).setText("最近错误：" + timeFormat.format(new Date()) + " · " + message);
                renderLampState();
            }
        });
    }
    private void renderTelemetry() {
        VehicleTelemetry d = lastTelemetry == null
                ? new VehicleTelemetry(null, new JsonObject()) : lastTelemetry;
        boolean lampOn = d.lampOn();
        t(R.id.tvLampMetric).setText(d.hasKnownLamp() ? (lampOn ? "亮" : "灭") : d.lampSt);
        t(R.id.tvLampMetric).setTextColor(d.hasKnownLamp() ? getColor(lampOn ? R.color.amber : R.color.muted) : getColor(R.color.text));
        t(R.id.tvLampSub).setText("lampSt = " + d.lampSt);
        t(R.id.tvTempMetric).setText(d.temp + "° / " + d.humi + "%");
        t(R.id.tvSpeedMetric).setText(d.carSpd);
        t(R.id.tvBatteryMetric).setText(d.btrNum);
        t(R.id.tvShadowLamp).setText("车灯 lampSt：" + d.lampSt);
        t(R.id.tvDoorEngine).setText("车门 doorSt：" + d.doorSt + "    引擎 egnSt：" + d.egnSt);
        t(R.id.tvLumi).setText("光照 Lumi：" + d.lumi + "    胎压 wheelSt：" + d.wheelSt);
        String report = d.sampledAt == null ? "等待有效上报"
                : "设备上报：" + timeFormat.format(Date.from(d.sampledAt));
        t(R.id.tvLastSync).setText(report);
        t(R.id.tvOverviewBadge).setText(report);
        t(R.id.tvCtrlTemp).setText("温度：" + d.temp + " °C");
        t(R.id.tvCtrlHumi).setText("湿度：" + d.humi + " %");
        t(R.id.tvCtrlLumi).setText("光照：" + d.lumi);
        t(R.id.tvCtrlDoor).setText("车门：" + d.doorSt + "    引擎：" + d.egnSt);
        if (shadowAvailable) {
            TextView nav = findViewById(R.id.navCloudStatus);
            nav.setText("IoTDA 已连接");
            nav.setTextColor(getColor(R.color.green));
        }
        renderLampState();
    }
    private boolean canControlLamp() {
        return config.isCloudReady() && shadowAvailable && lastTelemetry != null
                && lastTelemetry.sampledAt != null && lastTelemetry.hasKnownLamp();
    }
    private void renderLampState() {
        if (swLamp == null) return;
        boolean hasLamp = lastTelemetry != null && lastTelemetry.hasKnownLamp();
        boolean on = hasLamp && lastTelemetry.lampOn();
        ((ImageView) findViewById(R.id.ivLampIcon)).setColorFilter(on ? getColor(R.color.amber) : getColor(R.color.muted));
        t(R.id.tvLampStateTitle).setText(!hasLamp ? "车灯状态未知" : (on ? "车灯回报：亮" : "车灯回报：灭"));
        t(R.id.tvLampStateTitle).setTextColor(hasLamp && on ? getColor(R.color.amber) : getColor(R.color.text));
        t(R.id.tvLampReadback).setText("云端影子 lampSt = " + (lastTelemetry != null ? lastTelemetry.lampSt : "--"));
        if (pendingLampTarget != null) {
            long elapsed = SystemClock.elapsedRealtime() - pendingLampSince;
            if (shadowAvailable && lastTelemetry.confirmsLamp(pendingLampTarget, previousLampSample, lampSentAt)) {
                pendingLampTarget = null;
                t(R.id.tvLampPending).setText("闭环已确认 · lampSt=" + lastTelemetry.lampSt);
                t(R.id.tvLampPending).setTextColor(getColor(R.color.green));
                t(R.id.tvControlNotice).setText("板端状态回报已追上目标值");
            } else if (elapsed >= 15000L) {
                pendingLampTarget = null;
                t(R.id.tvLampPending).setText("等待新回读超时（15s）");
                t(R.id.tvLampPending).setTextColor(getColor(R.color.red));
                t(R.id.tvControlNotice).setText("请核对实体灯和下一帧上报");
            } else {
                swLamp.setChecked(on);
                t(R.id.tvLampPending).setText("等待板端回报 " + (pendingLampTarget ? "ON" : "OFF") + " · " + (elapsed / 1000) + "s");
                t(R.id.tvLampPending).setTextColor(getColor(R.color.amber));
                t(R.id.tvControlNotice).setText("命令已提交云端，实物状态以 lampSt 新回报为准");
            }
        }
        swLamp.setEnabled(!commandInFlight && pendingLampTarget == null && canControlLamp());
        swLamp.setChecked(on);
    }
    private void updateConnectionLabels() {
        t(R.id.tvCloudEndpoint).setText("设备：" + (config.deviceId.isEmpty() ? "未配置" : config.deviceId)
                + "\n服务：SmartCockpit");
        t(R.id.tvDispatchTarget).setText("局域网调度：" + (config.hasDispatchTarget() ? config.dispatchBaseUrl : "未配置"));
        t(R.id.tvDriverDispatchUrl).setText(config.hasDispatchTarget() ? config.dispatchBaseUrl : "未配置局域网地址");
        if (!config.hasDispatchTarget()) lastUploadSummary = "局域网回报：未配置调度地址";
        t(R.id.tvUploadStatus).setText(lastUploadSummary);
        if (!config.isCloudReady()) {
            TextView nav = findViewById(R.id.navCloudStatus);
            nav.setText("IoTDA 待配置");
            nav.setTextColor(getColor(R.color.muted));
        }
    }
    private void showSettingsDialog() {
        View view = getLayoutInflater().inflate(R.layout.dialog_settings, null, false);
        ((EditText) view.findViewById(R.id.etEndpoint)).setText(config.endpoint);
        ((EditText) view.findViewById(R.id.etProjectId)).setText(config.projectId);
        ((EditText) view.findViewById(R.id.etDeviceId)).setText(config.deviceId);
        ((EditText) view.findViewById(R.id.etInstanceId)).setText(config.instanceId);
        ((EditText) view.findViewById(R.id.etToken)).setText(config.token);
        ((EditText) view.findViewById(R.id.etDispatchUrl)).setText(config.dispatchBaseUrl);
        ((EditText) view.findViewById(R.id.etDispatchVehicleId)).setText(config.dispatchVehicleId);
        new AlertDialog.Builder(this)
                .setTitle("连接设置")
                .setView(view)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (dialog, which) -> {
                    CloudConfig next = new CloudConfig();
                    next.endpoint = text(view, R.id.etEndpoint);
                    next.projectId = text(view, R.id.etProjectId);
                    next.deviceId = text(view, R.id.etDeviceId);
                    next.instanceId = text(view, R.id.etInstanceId);
                    next.token = text(view, R.id.etToken);
                    next.dispatchBaseUrl = CloudConfig.normalizeDispatchUrl(text(view, R.id.etDispatchUrl));
                    String vehicleId = text(view, R.id.etDispatchVehicleId);
                    if (!vehicleId.isEmpty()) next.dispatchVehicleId = vehicleId;
                    next.save(this);
                    config = next;
                    lastDispatchState = null;
                    departureInFlight = false;
                    uploadInFlight = false;
                    lastVisionAttemptAt = 0L;
                    lastUploadSummary = "局域网回报：等待本车进入检查";
                    mainHandler.removeCallbacks(pendingTick);
                    inFlightShadow = false;
                    shadowAvailable = false;
                    commandInFlight = false;
                    pendingLampTarget = null;
                    lastTelemetry = null;
                    t(R.id.tvCommandLog).setText("最近命令：—");
                    t(R.id.tvLampPending).setText("等待有效车灯上报");
                    t(R.id.tvControlNotice).setText("灯控使用当前配置的车辆");
                    TextView nav = findViewById(R.id.navCloudStatus);
                    nav.setText("IoTDA 待同步");
                    nav.setTextColor(getColor(R.color.muted));
                    updateConnectionLabels();
                    renderTelemetry();
                    refreshShadow();
                    renderDriverDefaults();
                    refreshDispatch();
                })
                .show();
    }
    private static String text(View root, int id) {
        return ((EditText) root.findViewById(id)).getText().toString().trim();
    }
    @Override public void onModelStatus(String text, boolean ready) {
        if (inSelfCheck) return;
        t(R.id.tvModelStatus).setText(text);
        t(R.id.tvModelStatus).setTextColor(getColor(ready ? R.color.green : R.color.muted));
    }
    @Override public void onCameraStatus(String text, boolean connected) {
        if (inSelfCheck) return;
        t(R.id.tvCameraBadge).setText(text);
        t(R.id.tvCameraBadge).setTextColor(getColor(connected ? R.color.green : R.color.muted));
    }
    @Override public void onVerdict(HelmetDecisionEngine.Result r) {
        if (inSelfCheck) return;
        renderVerdict(r, false);
        maybeUploadVerdict(r);
    }
    private void renderVerdict(HelmetDecisionEngine.Result r, boolean fromSelfCheck) {
        t(R.id.tvHelmetCount).setText("helmet: " + r.helmetCount);
        t(R.id.tvHeadCount).setText("head: " + r.headCount);
        String title;
        String banner;
        int color = getColor(R.color.amber);
        switch (r.verdict) {
            case HelmetDecisionEngine.WORN:
                title = "已佩戴头盔";
                banner = fromSelfCheck ? "自检通过：模型检出安全帽（测试来源）" : "防护提示：检查区已检出安全帽";
                color = getColor(R.color.green);
                break;
            case HelmetDecisionEngine.SUSPECTED_NO_HELMET:
                title = "疑似未戴头盔";
                banner = fromSelfCheck ? "自检通过：模型检出无帽头部（测试来源）" : "安全提醒：疑似未佩戴头盔 · 请安全员复核";
                color = getColor(R.color.red);
                break;
            case HelmetDecisionEngine.NO_TARGET:
                title = "检查区无明确目标";
                banner = fromSelfCheck ? "自检结果：样图检查区未检出目标" : (swHelmet.isChecked() ? "监测中 · 头部检查区无稳定目标" : "头盔模型检测已暂停");
                color = getColor(R.color.muted);
                break;
            case HelmetDecisionEngine.DISABLED:
                title = "检测已暂停";
                banner = "头盔模型检测已暂停";
                color = getColor(R.color.muted);
                break;
            default:
                title = "判定不确定";
                banner = fromSelfCheck ? "自检结果：样图框存在冲突或多人" : "识别中 · 多人、遮挡或目标证据冲突";
                color = getColor(R.color.amber);
                break;
        }
        t(R.id.tvVerdictTitle).setText(title);
        t(R.id.tvVerdictTitle).setTextColor(color);
        t(R.id.tvSafetyBanner).setText(banner);
        t(R.id.tvSafetyBanner).setTextColor(color);
        t(R.id.tvVerdictDetail).setText(fromSelfCheck ? "样图结论 · 大屏检查中记为测试输入" : (r.stable ? "连续样本已稳定 · 置信度 " + Math.round(r.confidence * 100) + "%" : "正在积累连续样本…"));
    }
    private void maybeUploadVerdict(HelmetDecisionEngine.Result r) {
        MineDispatchState task = lastDispatchState;
        if (!r.stable || task == null || !task.isWaitingForDriver() || uploadInFlight) return;
        String verdict = visionResult(r.verdict);
        if (verdict.equals(task.helmetVerdict) && "android_camera".equals(task.helmetSource)) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastVisionAttemptAt < 1500L) return;
        lastVisionAttemptAt = now;
        uploadHelmetEvent(verdict, "android_camera", "实机摄像头");
    }
    private static String visionResult(String verdict) {
        return switch (verdict) {
            case HelmetDecisionEngine.WORN, HelmetDecisionEngine.SUSPECTED_NO_HELMET -> verdict;
            default -> "UNKNOWN";
        };
    }
    private void uploadHelmetEvent(String verdict, String source, String label) {
        MineDispatchState task = lastDispatchState;
        if (!config.hasDispatchTarget() || task == null || !task.isWaitingForDriver()) {
            showVisionStatus(false, config.hasDispatchTarget() ? "等待本车进入检查" : "未配置调度地址");
            return;
        }
        if (uploadInFlight) {
            showVisionStatus(false, "上一条回报正在发送");
            return;
        }
        CloudConfig target = config;
        uploadInFlight = true;
        dispatchClient.postHelmetAsync(target, task, verdict, source, new DispatchClient.StateCallback() {
            @Override public void onState(MineDispatchState state) {
                if (!isCurrentDispatch(target)) return;
                uploadInFlight = false;
                lastDispatchState = state;
                renderDispatchState();
                showVisionStatus(true, label + " · " + task.taskId + " · 大屏已接收");
            }
            @Override public void onError(String message) {
                if (!isCurrentDispatch(target)) return;
                uploadInFlight = false;
                showVisionStatus(false, label + " · " + message);
                refreshDispatch();
            }
        });
    }
    private void showVisionStatus(boolean success, String message) {
        lastUploadSummary = "局域网回报：" + message;
        t(R.id.tvUploadStatus).setText(lastUploadSummary);
        t(R.id.tvUploadStatus).setTextColor(getColor(success ? R.color.green : R.color.muted));
    }
    @Override public void onFps(float fps) {
        if (!inSelfCheck) t(R.id.tvFpsBadge).setText(String.format(Locale.CHINA, "AI %.1f FPS", fps));
    }
    @Override public void onError(String message) {
        if (!inSelfCheck) t(R.id.tvVerdictDetail).setText(message);
    }
    private static String shortText(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
    private TextView t(int id) {
        return findViewById(id);
    }
    @Override
    protected void onResume() {
        super.onResume();
        mainHandler.removeCallbacks(cloudPoll);
        mainHandler.removeCallbacks(dispatchPoll);
        mainHandler.post(cloudPoll);
        mainHandler.post(dispatchPoll);
        if (pendingLampTarget != null) mainHandler.post(pendingTick);
        if (currentPage == PAGE_SAFETY && !inSelfCheck && hasCameraPermission()) helmetController.start();
    }
    @Override
    public Object onRetainCustomNonConfigurationInstance() {
        return config.token;
    }
    @Override
    protected void onPause() {
        super.onPause();
        mainHandler.removeCallbacks(cloudPoll);
        mainHandler.removeCallbacks(dispatchPoll);
        mainHandler.removeCallbacks(pendingTick);
        if (helmetController != null) helmetController.stopCamera();
    }
    @Override
    protected void onDestroy() {
        super.onDestroy();
        mainHandler.removeCallbacksAndMessages(null);
        helmetController.release();
        selfCheckRunner.close();
        dispatchClient.close();
        iotdaClient.close();
    }
}
