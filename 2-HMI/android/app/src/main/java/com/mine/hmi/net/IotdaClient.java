package com.mine.hmi.net;

import android.os.Handler;
import android.os.Looper;
import com.mine.hmi.data.CloudConfig;
import com.mine.hmi.data.VehicleTelemetry;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class IotdaClient implements AutoCloseable {
    public interface Callback<T> {
        void onSuccess(T value);
        void onError(String message);
    }

    private interface Request<T> {
        T run() throws IOException;
    }

    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean closed;

    public void fetchShadowAsync(CloudConfig config, Callback<VehicleTelemetry> cb) {
        submit(() -> {
            IotdaApi.Shadow shadow = api(config).read();
            return new VehicleTelemetry(shadow.sampledAt, shadow.properties);
        }, cb);
    }

    public void sendLampAsync(CloudConfig config, boolean turnOn, Callback<String> cb) {
        submit(() -> {
            String state = turnOn ? "ON" : "OFF";
            if (!api(config).setLight(state)) throw new IOException("设备拒绝灯控");
            return "Light=" + state;
        }, cb);
    }

    private static IotdaApi api(CloudConfig c) {
        return new IotdaApi(c.endpoint, c.projectId, c.instanceId, c.deviceId, c.token);
    }

    private <T> void submit(Request<T> request, Callback<T> cb) {
        if (closed) return;
        executor.execute(() -> {
            try {
                T value = request.run();
                main.post(() -> {
                    if (!closed) cb.onSuccess(value);
                });
            } catch (IllegalArgumentException | IOException error) {
                String message = error.getMessage();
                main.post(() -> {
                    if (!closed) cb.onError(message == null ? "IoTDA 请求失败" : message);
                });
            }
        });
    }

    @Override public void close() {
        closed = true;
        main.removeCallbacksAndMessages(null);
        executor.shutdownNow();
    }
}
