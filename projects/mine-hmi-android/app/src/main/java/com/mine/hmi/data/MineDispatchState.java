package com.mine.hmi.data;
import org.json.JSONArray;
import org.json.JSONObject;
public final class MineDispatchState {
    public long revision;
    public String serverReachableText;
    public String laneKind = "none";
    public boolean laneOccupied;
    public int closedRoadCount;
    public String selectedVehicleId;
    public String selectedPhase = "IDLE";
    public String selectedReason = "暂无任务";
    public String helmetVerdict = "none";
    public String helmetSource = "none";
    public String helmetDeviceId = "";
    public long helmetReceivedAt;
    public static final String[] PHASE_ORDER = {"TO_LOAD", "LOADING", "WAIT_DRIVER", "HAULING", "UNLOADING", "DONE"};
    public static final String[] PHASE_LABELS = {"前往装载", "装载中", "待确认发车", "运输中", "卸料中", "已完成"};
    public static MineDispatchState parse(String json, String preferredVehicleId) throws Exception {
        JSONObject root = new JSONObject(json);
        MineDispatchState s = new MineDispatchState();
        s.revision = root.optLong("revision", 0L);
        JSONObject lane = root.optJSONObject("lane");
        if (lane != null) {
            s.laneOccupied = lane.optBoolean("occupied", false);
            s.laneKind = lane.optString("kind", "none");
        }
        JSONArray closed = root.optJSONArray("closedRoadIds");
        s.closedRoadCount = closed != null ? closed.length() : 0;
        JSONObject helmet = root.optJSONObject("helmet");
        if (helmet != null) {
            s.helmetVerdict = helmet.optString("verdict", "none");
            s.helmetSource = helmet.optString("source", "none");
            s.helmetDeviceId = helmet.optString("deviceId", "");
            s.helmetReceivedAt = helmet.optLong("receivedAt", 0L);
        }
        JSONArray vehicles = root.optJSONArray("vehicles");
        JSONObject chosen = null;
        JSONObject physical = null;
        if (vehicles != null) {
            for (int i = 0; i < vehicles.length(); i++) {
                JSONObject v = vehicles.optJSONObject(i);
                if (v == null) continue;
                if (preferredVehicleId != null && preferredVehicleId.equals(v.optString("id"))) chosen = v;
                if ("physical".equals(v.optString("kind"))) physical = v;
            }
        }
        if (chosen == null) chosen = physical;
        if (chosen == null && vehicles != null && vehicles.length() > 0) chosen = vehicles.optJSONObject(0);
        if (chosen != null) {
            s.selectedVehicleId = chosen.optString("id", "TRUCK-01");
            s.selectedPhase = chosen.optString("phase", "IDLE");
            s.selectedReason = chosen.optString("reason", "");
        }
        return s;
    }
    public boolean canConfirmDeparture() {
        return "WAIT_DRIVER".equals(selectedPhase) && !laneOccupied;
    }
    public String phaseLabel() {
        for (int i = 0; i < PHASE_ORDER.length; i++) {
            if (PHASE_ORDER[i].equals(selectedPhase)) return PHASE_LABELS[i];
        }
        if ("WAIT_ROUTE".equals(selectedPhase)) return "等待道路恢复";
        return selectedPhase;
    }
}
