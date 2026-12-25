package com.mine.hmi.net;
import android.os.Handler;
import android.os.Looper;
import com.mine.hmi.data.CloudConfig;
import com.mine.hmi.data.MineDispatchState;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
public final class DispatchClient {
    public interface StateCallback {
        void onState(MineDispatchState state);
        void onError(String message);
    }
    public interface ActionCallback {
        void onDone(boolean ok, String message);
    }
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private final OkHttpClient http = new OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .writeTimeout(4, TimeUnit.SECONDS)
            .build();
    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean inFlightPoll = false;
    public void fetchStateAsync(final CloudConfig config, final String preferredVehicleId, final StateCallback cb) {
        if (!config.hasDispatchTarget() || inFlightPoll) return;
        inFlightPoll = true;
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Request request = new Request.Builder().url(config.dispatchBaseUrl + "/api/mine/state").get().build();
                    try (Response response = http.newCall(request).execute()) {
                        String body = response.body() != null ? response.body().string() : "";
                        if (!response.isSuccessful()) throw new IOException("HTTP " + response.code());
                        final MineDispatchState parsed = MineDispatchState.parse(body, preferredVehicleId);
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                cb.onState(parsed);
                            }
                        });
                    }
                } catch (final Exception e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            cb.onError(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                        }
                    });
                } finally {
                    inFlightPoll = false;
                }
            }
        });
    }
    public void confirmDepartureAsync(final CloudConfig config, final String vehicleId, final ActionCallback cb) {
        postAsync(config, "/api/mine/driver-confirm", "{\"vehicleId\":\"" + safe(vehicleId) + "\"}", cb);
    }
    public void postHelmetAsync(final CloudConfig config, final String verdict,
                                final int helmets, final int heads, final float confidence,
                                final String source, final ActionCallback cb) {
        String json;
        try {
            json = new org.json.JSONObject()
                    .put("deviceId", safe(config.hmiId))
                    .put("verdict", safe(verdict))
                    .put("helmetCount", helmets)
                    .put("headCount", heads)
                    .put("confidence", confidence)
                    .put("source", safe(source))
                    .put("timestamp", System.currentTimeMillis())
                    .toString();
        } catch (Exception e) {
            if (cb != null) cb.onDone(false, "事件构造失败");
            return;
        }
        postAsync(config, "/api/mine/helmet-events", json, cb);
    }
    private void postAsync(final CloudConfig config, final String path, final String json, final ActionCallback cb) {
        if (!config.hasDispatchTarget()) {
            if (cb != null) main.post(new Runnable() {
                @Override public void run() { cb.onDone(false, "未配置局域网调度地址"); }
            });
            return;
        }
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Request request = new Request.Builder()
                            .url(config.dispatchBaseUrl + path)
                            .post(RequestBody.create(JSON, json))
                            .build();
                    try (Response response = http.newCall(request).execute()) {
                        String body = response.body() != null ? response.body().string() : "";
                        String reason = readReason(body);
                        final boolean ok = response.isSuccessful();
                        final String msg = ok ? (reason.isEmpty() ? "操作成功" : reason) : (reason.isEmpty() ? "HTTP " + response.code() : reason);
                        main.post(new Runnable() {
                            @Override public void run() { if (cb != null) cb.onDone(ok, msg); }
                        });
                    }
                } catch (final Exception e) {
                    main.post(new Runnable() {
                        @Override public void run() {
                            if (cb != null) cb.onDone(false, "连接失败：" + e.getMessage());
                        }
                    });
                }
            }
        });
    }
    private static String readReason(String body) {
        try {
            String r = new org.json.JSONObject(body).optString("reason", "");
            return r == null ? "" : r;
        } catch (Exception e) {
            return "";
        }
    }
    private static String safe(String value) {
        if (value == null) return "";
        return value.replace("\"", "").replace("\\", "").trim();
    }
    public void close() {
        executor.shutdownNow();
        http.dispatcher().executorService().shutdown();
        http.connectionPool().evictAll();
    }
}
