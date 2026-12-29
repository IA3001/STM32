import re

TIMESTAMP = re.compile(r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z$")
PROPERTIES = {
    "Temp",
    "Humi",
    "LightPct",
    "AmbientOn",
    "MotorArmed",
    "SpeedPct",
    "FanPct",
    "ActuatorMode",
    "SafetyHold",
    "LampMask",
    "BuzzerEnabled",
    "BuzzerActive",
    "BuzzerAlarmActive",
}


def test_fleet_snapshot_lists_both_trucks_in_mock_mode(twin):
    response = twin.get("/api/v1/fleet")

    assert response.status_code == 200
    body = response.json()
    assert body["mode"] == "mock"
    assert TIMESTAMP.match(body["server_time"])
    trucks = {truck["truck_id"]: truck for truck in body["trucks"]}
    assert list(trucks) == ["DEMO-01", "SIM-02"]

    demo = trucks["DEMO-01"]
    assert demo["kind"] == "real"
    assert demo["device_id"] is None
    assert demo["online"] is True
    assert set(demo["telemetry"]) == PROPERTIES
    assert demo["telemetry_source"]["kind"] == "sim"
    assert TIMESTAMP.match(demo["telemetry_source"]["observed_at"])
    assert demo["telemetry_source"]["reported_at"] is None
    assert demo["telemetry_source"]["age_ms"] == 0
    assert demo["policy"] == {
        "auto_headlight": True,
        "auto_fan": True,
        "speed_limit_pct": 100,
    }
    assert demo["zones"] == []
    assert demo["tablet"] == {
        "online": False,
        "last_heartbeat_at": None,
        "scenario": None,
        "frame_source": None,
        "scene_mode": None,
        "camera_facing": None,
    }
    assert demo["task"] is None
    assert demo["last_alert"] is None

    sim = trucks["SIM-02"]
    assert sim["kind"] == "sim"
    assert sim["device_id"] is None
    assert sim["online"] is True
    assert sim["telemetry"]["Temp"] == 32.0
    assert sim["telemetry"]["FanPct"] == 13
    assert TIMESTAMP.match(sim["telemetry_source"]["reported_at"])


def test_mock_fleet_reflects_simulated_vehicle_after_command(twin):
    response = twin.post(
        "/api/v1/control-proxy",
        json={
            "truck_id": "DEMO-01",
            "service_id": "SmartCockpit",
            "command_name": "CarEnable",
            "paras": {"armed": True},
        },
    )
    assert response.status_code == 200

    fleet = twin.get("/api/v1/fleet").json()
    demo = fleet["trucks"][0]
    assert demo["telemetry"]["MotorArmed"] is True
    assert demo["telemetry"]["LampMask"] == 16
