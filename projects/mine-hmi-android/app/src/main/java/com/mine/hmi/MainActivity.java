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
    private VehicleTelemetry lastTelemetry;
    private Boolean pendingLampTarget = null;
    private long pendingLampSentAt = 0L;
    private long lastHeartbeatAt = 0L;
    private boolean uploadInFlight = false;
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
            if (config != null && config.hasDispatchTarget() && dispatchClient != null) {
                dispatchClient.fetchStateAsync(config, "TRUCK-01", dispatchStateCallback);
            }
            mainHandler.postDelayed(this, 1000L);
        }
    };
    private final DispatchClient.StateCallback dispatchStateCallback = new DispatchClient.StateCallback() {
        @Override public void onState(MineDispatchState state) {
            lastDispatchState = state;
            renderDispatchState();
        }
        @Override public void onError(String message) {
            t(R.id.tvDispatchStatus).setText("调度服务离线：" + shortText(message, 18));
            t(R.id.tvDispatchStatus).setTextColor(getColor(R.color.red));
        }
    };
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
                uploadHelmetEvent(result.verdict, result.helmetCount, result.headCount, result.confidence, "test_fixture", "样图自检");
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
        if (!config.hasDispatchTarget()) {
            t(R.id.tvDriverActionHint).setText("请先在右上角“连接设置”填写局域网调度地址（http://电脑IP:8787）");
            t(R.id.tvDriverActionHint).setTextColor(getColor(R.color.amber));
            return;
        }
        final String vehicleId = lastDispatchState != null && lastDispatchState.selectedVehicleId != null
                ? lastDispatchState.selectedVehicleId : "TRUCK-01";
        Button btn = findViewById(R.id.btnDriverConfirm);
        btn.setEnabled(false);
        t(R.id.tvDriverActionHint).setText("正在请求 " + vehicleId + " 发车…");
        t(R.id.tvDriverActionHint).setTextColor(getColor(R.color.amber));
        dispatchClient.confirmDepartureAsync(config, vehicleId, (ok, message) -> {
            btn.setEnabled(lastDispatchState == null || lastDispatchState.canConfirmDeparture());
            t(R.id.tvDriverActionHint).setText((ok ? "发车成功：" : "发车未通过：") + message);
            t(R.id.tvDriverActionHint).setTextColor(getColor(ok ? R.color.green : R.color.red));
            dispatchClient.fetchStateAsync(config, "TRUCK-01", dispatchStateCallback);
        });
    }
    private void renderDriverDefaults() {
        t(R.id.tvDriverDispatchUrl).setText(config.hasDispatchTarget() ? config.dispatchBaseUrl : "未配置局域网地址");
        t(R.id.tvTaskVehicle).setText("当前映射车辆：TRUCK-01");
        t(R.id.tvDriverPhase).setText("待命");
        t(R.id.tvDriverReason).setText("大屏派车后，此处同步显示任务状态与原因");
        t(R.id.tvDriverLane).setText("车道状态：--    封闭路段：0");
        updateStepViews("IDLE");
        Button btn = findViewById(R.id.btnDriverConfirm);
        btn.setEnabled(false);
        styleConfirmButton(btn, false);
    }
    private void renderDispatchState() {
        MineDispatchState s = lastDispatchState;
        if (s == null) return;
        t(R.id.tvDispatchStatus).setText("调度在线 · rev " + s.revision);
        t(R.id.tvDispatchStatus).setTextColor(getColor(R.color.green));
        t(R.id.tvTaskVehicle).setText("当前映射车辆：" + s.selectedVehicleId);
        t(R.id.tvDriverPhase).setText(s.phaseLabel());
        t(R.id.tvDriverReason).setText(s.selectedReason);
        t(R.id.tvDriverLane).setText("车道状态：" + (s.laneOccupied ? "占用（禁发车）" : "畅通")
                + "    封闭路段：" + s.closedRoadCount + " 条");
        t(R.id.tvDriverLane).setTextColor(getColor(s.laneOccupied ? R.color.red : R.color.green));
        updateStepViews(s.selectedPhase);
        Button btn = findViewById(R.id.btnDriverConfirm);
        btn.setEnabled(s.canConfirmDeparture());
        styleConfirmButton(btn, s.canConfirmDeparture());
        t(R.id.tvDriverActionHint).setText(s.canConfirmDeparture() ? "通道已清空，确认后可请求发车"
                : (s.laneOccupied && "WAIT_DRIVER".equals(s.selectedPhase) ? "车道被占用，人员/障碍离开后才能发车" : "需在“待确认发车”且车道清空时点击"));
        t(R.id.tvDriverActionHint).setTextColor(getColor(s.laneOccupied ? R.color.red : s.canConfirmDeparture() ? R.color.green : R.color.muted));
        String echo;
        switch (s.helmetVerdict) {
            case "WORN": echo = "大屏收到：已佩戴头盔"; break;
            case "SUSPECTED_NO_HELMET": echo = "大屏收到：疑似无帽"; break;
            case "UNKNOWN": echo = "大屏收到：结果不确定"; break;
            case "NO_TARGET": echo = "大屏收到：检查区无目标"; break;
            default: echo = "大屏尚无头盔回报";
        }
        t(R.id.tvDriverHelmetEcho).setText(echo);
        String srcLabel = "camera_live".equals(s.helmetSource) ? "来源：实机摄像头 " + s.helmetDeviceId
                : "test_fixture".equals(s.helmetSource) ? "来源：测试/自检注入" : "尚未收到设备上报";
        t(R.id.tvDriverHelmetMeta).setText(srcLabel + (s.helmetReceivedAt > 0 ? "\n时间：" + timeFormat.format(new Date(s.helmetReceivedAt)) : ""));
    }
    private void updateStepViews(String phase) {
        int activeGroup;
        boolean doneAll = "DONE".equals(phase);
        switch (phase) {
            case "TO_LOAD": activeGroup = 0; break;
            case "LOADING": activeGroup = 1; break;
            case "WAIT_DRIVER": activeGroup = 2; break;
            case "HAULING": case "WAIT_ROUTE": case "UNLOADING": activeGroup = 3; break;
            default: activeGroup = -1;
        }
        for (int i = 0; i < 4; i++) {
            TextView tv = t(i == 0 ? R.id.step0 : i == 1 ? R.id.step1 : i == 2 ? R.id.step2 : R.id.step3);
            boolean current = activeGroup == i;
            boolean done = doneAll || (activeGroup >= 0 && i < activeGroup);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(8f);
            bg.setColor(getColor(current ? R.color.amber_dark : done ? 0xFF163D30 : R.color.panel_alt));
            tv.setBackground(bg);
            tv.setTextColor(getColor(current ? R.color.amber : done ? R.color.green : R.color.muted));
        }
    }
    private void styleConfirmButton(Button btn, boolean enabled) {
        btn.setBackgroundTintList(ColorStateList.valueOf(getColor(enabled ? R.color.green : R.color.panel_alt)));
        btn.setTextColor(getColor(enabled ? R.color.black : R.color.muted));
    }
    private void onLampSwitchClicked() {
        if (pendingLampTarget != null) {
            swLamp.setChecked(lastTelemetry != null && lastTelemetry.lampOn());
            return;
        }
        if (!config.isCloudReady()) {
            swLamp.setChecked(lastTelemetry != null && lastTelemetry.lampOn());
            t(R.id.tvControlNotice).setText("请先在右上角“连接设置”配置 Device ID 与认证信息");
            return;
        }
        final boolean desiredOn = swLamp.isChecked();
        swLamp.setEnabled(false);
        t(R.id.tvLampPending).setText("正在向 IoTDA 提交命令…");
        t(R.id.tvControlNotice).setText("命令发送中，尚未视为板端已执行");
        iotdaClient.sendLampAsync(config, desiredOn, new IotdaClient.Callback<String>() {
            @Override public void onSuccess(String value) {
                pendingLampTarget = desiredOn;
                pendingLampSentAt = System.currentTimeMillis();
                t(R.id.tvCommandLog).setText("最近命令：" + value + "\n发送时间：" + timeFormat.format(new Date()));
                mainHandler.removeCallbacks(pendingTick);
                mainHandler.post(pendingTick);
                mainHandler.postDelayed(MainActivity.this::refreshShadow, 900L);
            }
            @Override public void onError(String message) {
                swLamp.setEnabled(true);
                swLamp.setChecked(lastTelemetry != null && lastTelemetry.lampOn());
                t(R.id.tvLampPending).setText("命令未确认：" + message);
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
        iotdaClient.fetchShadowAsync(config, new IotdaClient.Callback<VehicleTelemetry>() {
            @Override public void onSuccess(VehicleTelemetry value) {
                inFlightShadow = false;
                lastTelemetry = value;
                renderTelemetry();
            }
            @Override public void onError(String message) {
                inFlightShadow = false;
                TextView nav = findViewById(R.id.navCloudStatus);
                nav.setText("IoTDA 异常");
                nav.setTextColor(getColor(R.color.red));
                t(R.id.tvOverviewBadge).setText("同步失败");
                t(R.id.tvControlNotice).setText("影子同步失败：" + message);
                t(R.id.tvLastSync).setText("最近错误：" + timeFormat.format(new Date()) + " · " + message);
            }
        });
    }
    private void renderTelemetry() {
        if (lastTelemetry == null) return;
        VehicleTelemetry d = lastTelemetry;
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
        t(R.id.tvLastSync).setText("最近同步：" + timeFormat.format(new Date(d.receivedAt)));
        t(R.id.tvOverviewBadge).setText("已同步 · " + timeFormat.format(new Date(d.receivedAt)));
        t(R.id.tvCtrlTemp).setText("温度：" + d.temp + " °C");
        t(R.id.tvCtrlHumi).setText("湿度：" + d.humi + " %");
        t(R.id.tvCtrlLumi).setText("光照：" + d.lumi);
        t(R.id.tvCtrlDoor).setText("车门：" + d.doorSt + "    引擎：" + d.egnSt);
        TextView nav = findViewById(R.id.navCloudStatus);
        nav.setText("IoTDA 在线");
        nav.setTextColor(getColor(R.color.green));
        renderLampState();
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
            long elapsed = System.currentTimeMillis() - pendingLampSentAt;
            if (hasLamp && on == pendingLampTarget) {
                pendingLampTarget = null;
                swLamp.setEnabled(true);
                swLamp.setChecked(on);
                t(R.id.tvLampPending).setText("闭环已确认 · lampSt=" + lastTelemetry.lampSt);
                t(R.id.tvLampPending).setTextColor(getColor(R.color.green));
                t(R.id.tvControlNotice).setText("板端状态回报已追上目标值");
            } else if (elapsed > 9000L) {
                pendingLampTarget = null;
                swLamp.setEnabled(true);
                swLamp.setChecked(on);
                t(R.id.tvLampPending).setText("回报超时（9s），当前 lampSt=" + (lastTelemetry != null ? lastTelemetry.lampSt : "--"));
                t(R.id.tvLampPending).setTextColor(getColor(R.color.red));
                t(R.id.tvControlNotice).setText("已收到旧状态或尚未收到新回报，未把命令成功当作灯亮");
            } else {
                swLamp.setChecked(on);
                t(R.id.tvLampPending).setText("等待板端回报 " + (pendingLampTarget ? "ON" : "OFF") + " · " + (elapsed / 1000) + "s");
                t(R.id.tvLampPending).setTextColor(getColor(R.color.amber));
                t(R.id.tvControlNotice).setText("命令已提交云端，实物状态以 lampSt 新回报为准");
            }
        } else {
            swLamp.setEnabled(true);
            swLamp.setChecked(on);
        }
    }
    private void updateConnectionLabels() {
        t(R.id.tvCloudEndpoint).setText("设备：" + (config.deviceId.isEmpty() ? "未配置" : config.deviceId)
                + "\n服务：" + config.serviceId);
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
        ((EditText) view.findViewById(R.id.etServiceId)).setText(config.serviceId);
        ((EditText) view.findViewById(R.id.etToken)).setText(config.token);
        ((EditText) view.findViewById(R.id.etRegion)).setText(config.region);
        ((EditText) view.findViewById(R.id.etIamDomain)).setText(config.iamDomain);
        ((EditText) view.findViewById(R.id.etIamUser)).setText(config.iamUser);
        ((EditText) view.findViewById(R.id.etIamPassword)).setText(config.iamPassword);
        ((EditText) view.findViewById(R.id.etDispatchUrl)).setText(config.dispatchBaseUrl);
        ((EditText) view.findViewById(R.id.etHmiId)).setText(config.hmiId);
        new AlertDialog.Builder(this)
                .setTitle("连接设置")
                .setView(view)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (dialog, which) -> {
                    CloudConfig next = new CloudConfig();
                    next.endpoint = text(view, R.id.etEndpoint);
                    next.projectId = text(view, R.id.etProjectId);
                    next.deviceId = text(view, R.id.etDeviceId);
                    next.serviceId = text(view, R.id.etServiceId);
                    if (next.serviceId.isEmpty()) next.serviceId = "SmartCockpit";
                    next.token = text(view, R.id.etToken);
                    next.region = text(view, R.id.etRegion);
                    if (next.region.isEmpty()) next.region = "cn-north-4";
                    next.iamDomain = text(view, R.id.etIamDomain);
                    next.iamUser = text(view, R.id.etIamUser);
                    next.iamPassword = ((EditText) view.findViewById(R.id.etIamPassword)).getText().toString();
                    next.dispatchBaseUrl = text(view, R.id.etDispatchUrl);
                    next.hmiId = text(view, R.id.etHmiId);
                    if (next.hmiId.isEmpty()) next.hmiId = "PAD-01";
                    next.save(this);
                    config = next;
                    iotdaClient.invalidateToken();
                    lastTelemetry = null;
                    updateConnectionLabels();
                    renderLampState();
                    refreshShadow();
                    if (config.hasDispatchTarget()) dispatchClient.fetchStateAsync(config, "TRUCK-01", dispatchStateCallback);
                    else renderDriverDefaults();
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
        t(R.id.tvVerdictDetail).setText(fromSelfCheck ? "离线自检结论 · 将按 test_fixture 标记上报" : (r.stable ? "连续样本已稳定 · 置信度 " + Math.round(r.confidence * 100) + "%" : "正在积累连续样本…"));
    }
    private void maybeUploadVerdict(HelmetDecisionEngine.Result r) {
        if (r.verdict.equals(HelmetDecisionEngine.DISABLED)) return;
        long now = System.currentTimeMillis();
        boolean repeat = r.verdict.equals(HelmetDecisionEngine.WORN) || r.verdict.equals(HelmetDecisionEngine.SUSPECTED_NO_HELMET);
        if (r.eventGenerated || (repeat && now - lastHeartbeatAt > 5000L)) {
            if (!config.hasDispatchTarget() || uploadInFlight) return;
            lastHeartbeatAt = now;
            uploadHelmetEvent(r.verdict, r.helmetCount, r.headCount, r.confidence, "camera_live", "实机摄像头");
        }
    }
    private void uploadHelmetEvent(String verdict, int helmets, int heads, float confidence, String source, String tagLabel) {
        uploadInFlight = true;
        dispatchClient.postHelmetAsync(config, verdict, helmets, heads, confidence, source, (success, message) -> {
            uploadInFlight = false;
            lastUploadSummary = tagLabel + " · " + timeFormat.format(new Date()) + " · " + (success ? "已送达调度大屏" : message);
            t(R.id.tvUploadStatus).setText(lastUploadSummary);
            t(R.id.tvUploadStatus).setTextColor(getColor(success ? R.color.green : R.color.red));
        });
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
        config = CloudConfig.load(this);
        mainHandler.removeCallbacks(cloudPoll);
        mainHandler.removeCallbacks(dispatchPoll);
        mainHandler.post(cloudPoll);
        mainHandler.post(dispatchPoll);
        if (currentPage == PAGE_SAFETY && !inSelfCheck && hasCameraPermission()) helmetController.start();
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
