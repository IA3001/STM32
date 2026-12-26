package com.mine.hmi.data;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.time.Instant;

public final class VehicleTelemetry {
    public final String lampSt;
    public final String temp;
    public final String humi;
    public final String lumi;
    public final String carSpd;
    public final String btrNum;
    public final String doorSt;
    public final String egnSt;
    public final String wheelSt;
    public final Instant sampledAt;

    public VehicleTelemetry(Instant sampledAt, JsonObject properties) {
        this.sampledAt = sampledAt;
        lampSt = value(properties, "lampSt");
        temp = value(properties, "Temp");
        humi = value(properties, "Humi");
        lumi = value(properties, "Lumi");
        carSpd = value(properties, "carSpd");
        btrNum = value(properties, "btrNum");
        doorSt = value(properties, "doorSt");
        egnSt = value(properties, "egnSt");
        wheelSt = value(properties, "wheelSt");
    }

    public boolean lampOn() {
        return "ON".equalsIgnoreCase(lampSt);
    }

    public boolean hasKnownLamp() {
        return lampOn() || "OFF".equalsIgnoreCase(lampSt);
    }

    public boolean confirmsLamp(boolean target, Instant previousSample, Instant sentAt) {
        return hasKnownLamp() && lampOn() == target && sampledAt != null
                && sampledAt.isAfter(previousSample) && !sampledAt.isBefore(sentAt);
    }

    private static String value(JsonObject properties, String key) {
        JsonElement value = properties.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "--";
    }
}
