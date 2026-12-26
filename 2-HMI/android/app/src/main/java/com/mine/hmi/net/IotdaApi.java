package com.mine.hmi.net;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

final class IotdaApi {
    private static final Gson JSON = new Gson();
    private static final MediaType JSON_TYPE = MediaType.parse("application/json; charset=utf-8");
    private static final DateTimeFormatter IOTDA_TIME =
            DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmssX", Locale.ROOT);
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(5, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build();
    private static final OkHttpClient COMMAND_HTTP = HTTP.newBuilder()
            .readTimeout(65, TimeUnit.SECONDS).build();

    final String deviceId;
    private final HttpUrl deviceUrl;
    private final String instanceId;
    private final String token;
    private final OkHttpClient readHttp;
    private final OkHttpClient commandHttp;

    IotdaApi(String endpoint, String project, String instance, String device, String token) {
        this(endpoint, project, instance, device, token, HTTP, COMMAND_HTTP);
    }

    IotdaApi(String endpoint, String project, String instance, String device, String token,
                OkHttpClient readHttp, OkHttpClient commandHttp) {
        HttpUrl url = HttpUrl.parse(endpoint);
        if (url == null || !url.isHttps() || !url.encodedPath().equals("/") ||
                url.query() != null || url.fragment() != null ||
                !url.username().isEmpty() || !url.password().isEmpty()) {
            throw new IllegalArgumentException("请填写 IoTDA 应用侧 HTTPS 地址");
        }
        if (!validId(project) || !validId(device)) {
            throw new IllegalArgumentException("请填写有效的项目 ID 和设备 ID");
        }
        if (!headerValue(instance) || !headerValue(token)) {
            throw new IllegalArgumentException("实例 ID 或 IAM Token 格式无效");
        }
        this.deviceUrl = url.newBuilder().addPathSegments("v5/iot").addPathSegment(project)
                .addPathSegment("devices").addPathSegment(device).build();
        this.instanceId = instance;
        this.deviceId = device;
        this.token = token;
        this.readHttp = readHttp;
        this.commandHttp = commandHttp;
    }

    private static boolean validId(String value) {
        return !value.isEmpty() && !value.equals(".") && !value.equals("..")
                && value.chars().noneMatch(ch -> "/?#\\%".indexOf(ch) >= 0 || Character.isWhitespace(ch));
    }

    private static boolean headerValue(String value) {
        return value.chars().allMatch(ch -> ch >= 33 && ch <= 126);
    }

    private Request.Builder request(String path) {
        Request.Builder request = new Request.Builder()
                .url(deviceUrl.newBuilder().addPathSegment(path).build())
                .header("X-Auth-Token", token);
        if (!instanceId.isEmpty()) request.header("Instance-Id", instanceId);
        return request;
    }

    private static JsonObject execute(OkHttpClient http, Request request) throws IOException {
        try (Response response = http.newCall(request).execute()) {
            int code = response.code();
            if (code == 401 || code == 403) throw new IOException("请检查 IAM Token 和 IoTDA 权限");
            if (!response.isSuccessful() || response.body() == null) {
                throw new IOException("IoTDA 请求失败（HTTP " + code + "）");
            }
            JsonObject result = JSON.fromJson(response.body().charStream(), JsonObject.class);
            if (result == null) throw new IOException("IoTDA 返回空响应");
            return result;
        } catch (JsonParseException | IllegalStateException error) {
            throw new IOException("IoTDA 响应格式不正确");
        }
    }

    Shadow read() throws IOException {
        JsonObject result = execute(readHttp, request("shadow").build());
        if (!deviceId.equals(value(result, "device_id"))) {
            throw new IOException("IoTDA 返回的设备 ID 与设置不匹配");
        }
        if (result.has("shadow") && result.get("shadow").isJsonArray()) {
            for (JsonElement entry : result.getAsJsonArray("shadow")) {
                if (!entry.isJsonObject()) continue;
                JsonObject service = entry.getAsJsonObject();
                if (!"SmartCockpit".equals(value(service, "service_id"))) continue;
                JsonObject reported = object(service, "reported");
                return new Shadow(value(reported, "event_time"), object(reported, "properties"));
            }
        }
        return new Shadow("", new JsonObject());
    }

    boolean setLight(String value) throws IOException {
        if (!value.equals("ON") && !value.equals("OFF")) {
            throw new IllegalArgumentException("Light 只能设置为 ON 或 OFF");
        }
        JsonObject parameters = new JsonObject();
        parameters.addProperty("Light", value);
        JsonObject command = new JsonObject();
        command.addProperty("service_id", "SmartCockpit");
        command.addProperty("command_name", "Light");
        command.add("paras", parameters);
        JsonObject reply = execute(commandHttp, request("commands")
                .post(RequestBody.create(JSON_TYPE, JSON.toJson(command))).build());
        String result = value(object(reply, "response"), "result_code");
        return value(reply, "error_code").isEmpty() && (result.isEmpty() || result.equals("0"));
    }

    private static JsonObject object(JsonObject parent, String key) {
        JsonElement value = parent.get(key);
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : new JsonObject();
    }

    static String value(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }

    static final class Shadow {
        final String sampleTime;
        final Instant sampledAt;
        final JsonObject properties;

        Shadow(String sampleTime, JsonObject properties) {
            this.sampleTime = sampleTime;
            this.properties = properties;
            sampledAt = parseTime(sampleTime);
        }

        private static Instant parseTime(String value) {
            try {
                return IOTDA_TIME.parse(value, Instant::from);
            } catch (DateTimeParseException ignored) {
                try {
                    return Instant.parse(value);
                } catch (DateTimeParseException invalid) {
                    return null;
                }
            }
        }
    }
}
