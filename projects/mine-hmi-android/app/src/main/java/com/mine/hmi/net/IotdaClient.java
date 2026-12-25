package com.mine.hmi.net;

import android.os.Handler;
import android.os.Looper;

import com.mine.hmi.data.CloudConfig;
import com.mine.hmi.data.VehicleTelemetry;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

public final class IotdaClient {
    public interface Callback<T> {
        void onSuccess(T value);
        void onError(String message);
    }

    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private final OkHttpClient http;
    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final Handler main = new Handler(Looper.getMainLooper());

    private String cachedToken = "";
    private long cachedTokenUntil = 0L;

    public IotdaClient() {
        http = new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .build();
    }

    public void invalidateToken() {
        cachedToken = "";
        cachedTokenUntil = 0L;
    }

    public void fetchShadowAsync(final CloudConfig config, final Callback<VehicleTelemetry> cb) {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final VehicleTelemetry telemetry = fetchShadowSync(config);
                    postSuccess(cb, telemetry);
                } catch (final Exception e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            cb.onError(readableError(e));
                        }
                    });
                }
            }
        });
    }

    public void sendLampAsync(final CloudConfig config, final boolean turnOn, final Callback<String> cb) {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    String token = ensureToken(config);
                    JSONObject paras = new JSONObject().put("Light", turnOn ? "ON" : "OFF");
                    JSONObject payload = new JSONObject()
                            .put("service_id", config.serviceId)
                            .put("command_name", "Light")
                            .put("paras", paras);
                    Request request = new Request.Builder()
                            .url(config.commandUrl())
                            .header("X-Auth-Token", token)
                            .post(RequestBody.create(JSON, payload.toString()))
                            .build();
                    try (Response response = http.newCall(request).execute()) {
                        String body = response.body() != null ? response.body().string() : "";
                        if (response.code() == 401) invalidateToken();
                        if (!response.isSuccessful()) {
                            throw new IOException("命令下发失败 HTTP " + response.code() + shortBody(body));
                        }
                    }
                    final String summary = "Light=" + (turnOn ? "ON" : "OFF") + " 已提交云端";
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            cb.onSuccess(summary);
                        }
                    });
                } catch (final Exception e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            cb.onError(readableError(e));
                        }
                    });
                }
            }
        });
    }

    private <T> void postSuccess(final Callback<T> cb, final T value) {
        main.post(new Runnable() {
            @Override
            public void run() {
                cb.onSuccess(value);
            }
        });
    }

    private VehicleTelemetry fetchShadowSync(CloudConfig config) throws Exception {
        String token = ensureToken(config);
        Request request = new Request.Builder()
                .url(config.shadowUrl())
                .header("X-Auth-Token", token)
                .header("Content-Type", "application/json")
                .get()
                .build();
        try (Response response = http.newCall(request).execute()) {
            String body = response.body() != null ? response.body().string() : "";
            if (response.code() == 401) invalidateToken();
            if (!response.isSuccessful()) {
                throw new IOException("影子查询失败 HTTP " + response.code() + shortBody(body));
            }
            return VehicleTelemetry.fromShadowJson(body, config.serviceId);
        }
    }

    private String ensureToken(CloudConfig config) throws Exception {
        if (config.token != null && !config.token.trim().isEmpty()) {
            return config.token.trim();
        }
        long now = System.currentTimeMillis();
        if (!cachedToken.isEmpty() && now < cachedTokenUntil) {
            return cachedToken;
        }
        if (config.iamDomain.trim().isEmpty() || config.iamUser.trim().isEmpty() || config.iamPassword.isEmpty()) {
            throw new IllegalStateException("未配置 Device ID 或认证信息");
        }

        JSONObject user = new JSONObject()
                .put("name", config.iamUser.trim())
                .put("password", config.iamPassword)
                .put("domain", new JSONObject().put("name", config.iamDomain.trim()));
        JSONObject payload = new JSONObject().put("auth", new JSONObject()
                .put("identity", new JSONObject().put("methods", new JSONArray().put("password"))
                        .put("password", new JSONObject().put("user", user)))
                .put("scope", new JSONObject().put("project", new JSONObject().put("name", config.region.trim()))));

        Request request = new Request.Builder()
                .url("https://iam." + config.region.trim() + ".myhuaweicloud.com/v3/auth/tokens")
                .header("Content-Type", "application/json;charset=utf-8")
                .post(RequestBody.create(JSON, payload.toString()))
                .build();
        try (Response response = http.newCall(request).execute()) {
            String token = response.header("X-Subject-Token");
            if (!response.isSuccessful() || token == null || token.trim().isEmpty()) {
                String body = response.body() != null ? response.body().string() : "";
                throw new IOException("IAM 认证失败 HTTP " + response.code() + shortBody(body));
            }
            cachedToken = token.trim();
            cachedTokenUntil = now + 23 * 60 * 60 * 1000L;
            return cachedToken;
        }
    }

    private static String shortBody(String body) {
        if (body == null || body.trim().isEmpty()) return "";
        String compact = body.replace('\n', ' ').trim();
        return ": " + (compact.length() > 140 ? compact.substring(0, 140) : compact);
    }

    private static String readableError(Exception e) {
        String msg = e.getMessage();
        return msg == null || msg.trim().isEmpty() ? e.getClass().getSimpleName() : msg;
    }

    public void close() {
        executor.shutdownNow();
        http.dispatcher().executorService().shutdown();
        http.connectionPool().evictAll();
    }
}
