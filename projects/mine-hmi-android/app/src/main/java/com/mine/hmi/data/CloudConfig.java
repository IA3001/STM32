package com.mine.hmi.data;

import android.content.Context;
import android.content.SharedPreferences;

public final class CloudConfig {
    private static final String PREFS = "mine_hmi_cloud";

    public String endpoint;
    public String projectId;
    public String deviceId;
    public String serviceId;
    public String token;
    public String region;
    public String iamDomain;
    public String iamUser;
    public String iamPassword;
    public String dispatchBaseUrl;
    public String hmiId;

    public static CloudConfig load(Context context) {
        SharedPreferences p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        CloudConfig c = new CloudConfig();
        c.endpoint = p.getString("endpoint", "https://5b0d2d88ef.st1.iotda-app.cn-north-4.myhuaweicloud.com:443");
        c.projectId = p.getString("projectId", "bd212c4e68bb42e59dbe9d772e356d8f");
        c.deviceId = p.getString("deviceId", "");
        c.serviceId = p.getString("serviceId", "SmartCockpit");
        c.token = p.getString("token", "");
        c.region = p.getString("region", "cn-north-4");
        c.iamDomain = p.getString("iamDomain", "");
        c.iamUser = p.getString("iamUser", "");
        c.iamPassword = p.getString("iamPassword", "");
        c.dispatchBaseUrl = p.getString("dispatchBaseUrl", "");
        c.hmiId = p.getString("hmiId", "PAD-01");
        return c;
    }

    public void save(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("endpoint", clean(endpoint))
                .putString("projectId", clean(projectId))
                .putString("deviceId", clean(deviceId))
                .putString("serviceId", clean(serviceId))
                .putString("token", clean(token))
                .putString("region", clean(region))
                .putString("iamDomain", clean(iamDomain))
                .putString("iamUser", clean(iamUser))
                .putString("iamPassword", iamPassword == null ? "" : iamPassword)
                .putString("dispatchBaseUrl", stripTrailingSlash(clean(dispatchBaseUrl)))
                .putString("hmiId", clean(hmiId))
                .apply();
    }

    public boolean hasCloudDevice() {
        return !clean(deviceId).isEmpty();
    }

    public boolean hasAuthSource() {
        return !clean(token).isEmpty()
                || (!clean(iamDomain).isEmpty() && !clean(iamUser).isEmpty() && !iamPassword.isEmpty());
    }

    public boolean isCloudReady() {
        return hasCloudDevice() && hasAuthSource() && !clean(endpoint).isEmpty() && !clean(projectId).isEmpty();
    }

    public boolean hasDispatchTarget() {
        return !clean(dispatchBaseUrl).isEmpty();
    }

    public String shadowUrl() {
        return stripTrailingSlash(endpoint) + "/v5/iot/" + projectId.trim()
                + "/devices/" + deviceId.trim() + "/shadow";
    }

    public String commandUrl() {
        return stripTrailingSlash(endpoint) + "/v5/iot/" + projectId.trim()
                + "/devices/" + deviceId.trim() + "/commands";
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private static String stripTrailingSlash(String value) {
        String s = clean(value);
        while (s.endsWith("/") && !s.equals("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }
}
