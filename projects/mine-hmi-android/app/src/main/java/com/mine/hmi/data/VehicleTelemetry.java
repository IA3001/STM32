package com.mine.hmi.data;

import org.json.JSONArray;
import org.json.JSONObject;

public final class VehicleTelemetry {
    public String lampSt = "--";
    public String temp = "--";
    public String humi = "--";
    public String lumi = "--";
    public String carSpd = "--";
    public String btrNum = "--";
    public String doorSt = "--";
    public String egnSt = "--";
    public String wheelSt = "--";
    public long receivedAt = System.currentTimeMillis();

    public static VehicleTelemetry fromShadowJson(String body, String preferredServiceId) throws Exception {
        JSONObject root = new JSONObject(body);
        JSONArray shadows = root.optJSONArray("shadow");
        if (shadows == null || shadows.length() == 0) {
            throw new IllegalStateException("影子响应中没有 shadow 属性");
        }

        JSONObject selected = null;
        JSONObject fallback = null;
        for (int i = 0; i < shadows.length(); i++) {
            JSONObject service = shadows.optJSONObject(i);
            if (service == null) continue;
            JSONObject reported = service.optJSONObject("reported");
            if (reported == null) continue;
            JSONObject props = reported.optJSONObject("properties");
            if (props == null) continue;
            if (preferredServiceId != null && preferredServiceId.equals(service.optString("service_id"))) {
                selected = props;
                break;
            }
            if (fallback == null && (props.has("lampSt") || props.has("Temp"))) {
                fallback = props;
            }
        }
        JSONObject props = selected != null ? selected : fallback;
        if (props == null) {
            throw new IllegalStateException("影子中没有匹配的 reported.properties");
        }

        VehicleTelemetry t = new VehicleTelemetry();
        t.lampSt = value(props, "lampSt");
        t.temp = value(props, "Temp", "temp");
        t.humi = value(props, "Humi", "humi");
        t.lumi = value(props, "Lumi", "lumi");
        t.carSpd = value(props, "carSpd");
        t.btrNum = value(props, "btrNum");
        t.doorSt = value(props, "doorSt");
        t.egnSt = value(props, "egnSt");
        t.wheelSt = value(props, "wheelSt");
        return t;
    }

    public boolean lampOn() {
        return "ON".equalsIgnoreCase(lampSt.trim());
    }

    public boolean hasKnownLamp() {
        return "ON".equalsIgnoreCase(lampSt) || "OFF".equalsIgnoreCase(lampSt);
    }

    private static String value(JSONObject obj, String... keys) {
        for (String key : keys) {
            if (obj.has(key) && !obj.isNull(key)) {
                return String.valueOf(obj.opt(key));
            }
        }
        return "--";
    }
}
