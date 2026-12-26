package com.mine.hmi.data;

import android.content.Context;
import android.content.SharedPreferences;
import com.mine.hmi.BuildConfig;
import java.text.Normalizer;

public final class CloudConfig {
    private static final String PREFS = "mine_hmi_cloud";
    public static final String DEFAULT_DISPATCH_VEHICLE_ID = "TRUCK-01";

    public String endpoint = "";
    public String projectId = "";
    public String instanceId = "";
    public String deviceId = "";
    public String token = "";
    public String dispatchBaseUrl = "";
    public String dispatchVehicleId = DEFAULT_DISPATCH_VEHICLE_ID;

    public static CloudConfig load(Context context) {
        SharedPreferences p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        p.edit().remove("token").remove("iamDomain").remove("iamUser").remove("iamPassword").apply();
        CloudConfig c = new CloudConfig();
        c.endpoint = p.getString("endpoint", BuildConfig.IOTDA_APP_ENDPOINT);
        c.projectId = p.getString("projectId", BuildConfig.IOTDA_PROJECT_ID);
        c.instanceId = p.getString("instanceId", BuildConfig.IOTDA_INSTANCE_ID);
        c.deviceId = p.getString("deviceId", BuildConfig.IOTDA_DEVICE_ID);
        c.dispatchBaseUrl = normalizeDispatchUrl(p.getString("dispatchBaseUrl", BuildConfig.DISPATCH_BASE_URL));
        String vehicleId = p.getString("dispatchVehicleId", BuildConfig.DISPATCH_VEHICLE_ID).trim();
        c.dispatchVehicleId = vehicleId.isEmpty() ? DEFAULT_DISPATCH_VEHICLE_ID : vehicleId;
        return c;
    }

    public void save(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("endpoint", endpoint)
                .putString("projectId", projectId)
                .putString("instanceId", instanceId)
                .putString("deviceId", deviceId)
                .putString("dispatchBaseUrl", dispatchBaseUrl)
                .putString("dispatchVehicleId", dispatchVehicleId)
                .apply();
    }

    public boolean isCloudReady() {
        return !endpoint.isEmpty() && !projectId.isEmpty() && !deviceId.isEmpty() && !token.isEmpty();
    }

    public boolean hasDispatchTarget() {
        return !dispatchBaseUrl.isEmpty();
    }

    public static String normalizeDispatchUrl(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).trim()
                .replace('。', '.').replaceFirst("/+$", "");
    }
}
