package com.mine.hmi.data;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public final class MineDispatchState {
    public final String vehicleId;
    public final boolean vehicleFound;
    public final String taskId;
    public final String checkId;
    public final String phase;
    public final Boolean departureAreaClear;
    public final int closedRoadCount;
    public final long lastSample;
    public final String helmetVerdict;
    public final String helmetSource;

    private MineDispatchState(String vehicleId, boolean vehicleFound, JSONObject task, JSONObject root) {
        this.vehicleId = vehicleId;
        this.vehicleFound = vehicleFound;
        taskId = task.optString("task_id", "");
        checkId = text(task, "check_id");
        phase = task.optString("phase", "IDLE");
        departureAreaClear = task.opt("departure_area_clear") instanceof Boolean clear ? clear : null;
        JSONArray closed = root.optJSONArray("closed");
        closedRoadCount = closed == null ? 0 : closed.length();
        lastSample = task.optLong("last_sample", -1L);
        helmetVerdict = isWaitingForDriver() && lastSample >= 0 ? task.optString("ppe_result", "UNKNOWN") : "";
        helmetSource = helmetVerdict.isEmpty() ? "" : root.optString("source", "");
    }

    public static MineDispatchState parse(String json, String vehicleId) throws JSONException {
        JSONObject root = new JSONObject(json);
        JSONArray cars = root.getJSONArray("cars");
        JSONObject tasks = root.getJSONObject("tasks");
        for (int index = 0; index < cars.length(); index++) {
            JSONObject car = cars.getJSONObject(index);
            if (!vehicleId.equals(car.optString("vehicle_id"))) continue;
            JSONObject task = tasks.optJSONObject(text(car, "task_id"));
            if (task == null || !vehicleId.equals(task.optString("vehicle_id"))) task = new JSONObject();
            return new MineDispatchState(vehicleId, true, task, root);
        }
        return new MineDispatchState(vehicleId, false, new JSONObject(), root);
    }

    private static String text(JSONObject object, String key) {
        return object.isNull(key) ? "" : object.optString(key, "");
    }

    public boolean isWaitingForDriver() {
        return "WAIT_DRIVER".equals(phase) && !taskId.isEmpty() && !checkId.isEmpty();
    }

    public boolean canConfirmDeparture() {
        return isWaitingForDriver() && Boolean.TRUE.equals(departureAreaClear);
    }

    public String phaseLabel() {
        return switch (phase) {
            case "TO_LOAD" -> "前往装载";
            case "LOADING" -> "装载中";
            case "WAIT_DRIVER" -> "待确认发车";
            case "HAULING" -> "运输中";
            case "WAIT_ROUTE" -> "等待道路恢复";
            case "WAIT_UNLOAD" -> "等待卸料";
            case "UNLOADING" -> "卸料中";
            case "DONE" -> "已完成";
            default -> "待命";
        };
    }
}
