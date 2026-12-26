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
import org.json.JSONException;
import org.json.JSONObject;

public final class DispatchClient {
    public interface StateCallback {
        void onState(MineDispatchState state);
        void onError(String message);
    }

    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private final OkHttpClient http = new OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .callTimeout(4, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build();
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean pollInFlight;

    public void fetchStateAsync(CloudConfig config, StateCallback callback) {
        if (!config.hasDispatchTarget() || pollInFlight) return;
        pollInFlight = true;
        execute(config, "state", null, true, callback);
    }

    public void confirmDepartureAsync(CloudConfig config, MineDispatchState state, StateCallback callback) {
        post(config, "approve", state, null, null, callback);
    }

    public void postHelmetAsync(CloudConfig config, MineDispatchState state, String verdict,
                                String source, StateCallback callback) {
        post(config, "vision-events", state, verdict, source, callback);
    }

    private void post(CloudConfig config, String operation, MineDispatchState state, String verdict,
                      String source, StateCallback callback) {
        try {
            JSONObject data = new JSONObject()
                    .put("taskId", state.taskId)
                    .put("vehicleId", state.vehicleId)
                    .put("checkId", state.checkId);
            if (verdict != null) {
                data.put("result", verdict).put("source", source).put("sampleSeq", state.lastSample + 1);
            }
            execute(config, operation, data.toString(), false, callback);
        } catch (JSONException e) {
            callback.onError("无法构造调度请求");
        }
    }

    private void execute(CloudConfig config, String operation, String body, boolean poll, StateCallback callback) {
        executor.execute(() -> {
            try {
                Request.Builder builder = new Request.Builder().url(config.dispatchBaseUrl + "/api/mine/" + operation);
                if (body != null) builder.post(RequestBody.create(JSON, body));
                try (Response response = http.newCall(builder.build()).execute()) {
                    String reply = response.body() == null ? "" : response.body().string();
                    if (!response.isSuccessful()) throw new IOException(errorMessage(response.code(), reply));
                    MineDispatchState parsed = MineDispatchState.parse(reply, config.dispatchVehicleId);
                    main.post(() -> {
                        if (poll) pollInFlight = false;
                        callback.onState(parsed);
                    });
                }
            } catch (IOException | IllegalArgumentException | JSONException e) {
                main.post(() -> {
                    if (poll) pollInFlight = false;
                    callback.onError(e.getMessage() == null ? "调度请求失败" : e.getMessage());
                });
            }
        });
    }

    private static String errorMessage(int code, String reply) {
        try {
            return new JSONObject(reply).optString("error", "HTTP " + code);
        } catch (JSONException e) {
            return "HTTP " + code;
        }
    }

    public void close() {
        executor.shutdownNow();
        http.dispatcher().cancelAll();
        http.connectionPool().evictAll();
    }
}
