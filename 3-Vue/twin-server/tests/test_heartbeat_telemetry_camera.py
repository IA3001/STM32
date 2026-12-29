"""契约 6.4、6.7、6.8：车机心跳与离线判定、遥测历史、双路镜头占位。"""


def _heartbeat(twin, payload=None, truck_id="DEMO-01"):
    return twin.post(
        f"/api/v1/trucks/{truck_id}/heartbeat",
        json=payload or {
            "ts": "2026-12-26T12:00:00.000Z",
            "scenario": "HELMET",
            "frame_source": "camera",
            "app_version": "0.2.0",
            "battery_pct": 78,
        },
    )


def test_heartbeat_marks_tablet_online_and_returns_current_task(twin):
    twin.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "HAUL"})

    response = _heartbeat(twin)
    assert response.status_code == 200
    body = response.json()
    assert body["truck_id"] == "DEMO-01"
    assert body["server_time"] == "2026-12-26T12:00:00.000Z"
    task = body["task"]
    assert task["status"] == "TO_LOAD"
    assert task["truck_id"] == "DEMO-01"

    fleet = twin.get("/api/v1/fleet").json()["trucks"][0]
    assert fleet["tablet"] == {
        "online": True,
        "last_heartbeat_at": "2026-12-26T12:00:00.000Z",
        "scenario": "HELMET",
        "frame_source": "camera",
        "scene_mode": None,
        "camera_facing": None,
    }


def test_heartbeat_without_task_returns_null_task(twin):
    response = _heartbeat(twin, payload={"ts": "2026-12-26T12:00:05.120Z", "scenario": None, "frame_source": None})
    assert response.status_code == 200
    assert response.json()["task"] is None
    fleet = twin.get("/api/v1/fleet").json()["trucks"][0]
    assert fleet["tablet"]["online"] is True
    assert fleet["tablet"]["scenario"] is None


def test_tablet_goes_offline_after_fifteen_seconds_without_heartbeat(twin):
    _heartbeat(twin)
    twin.clock.advance(15.0)
    twin.app.state.service.tick()
    assert twin.get("/api/v1/fleet").json()["trucks"][0]["tablet"]["online"] is True

    twin.clock.advance(0.1)
    twin.app.state.service.tick()
    tablets = twin.get("/api/v1/fleet").json()["trucks"][0]["tablet"]
    assert tablets["online"] is False
    assert tablets["last_heartbeat_at"] == "2026-12-26T12:00:00.000Z"


def test_heartbeat_accepts_2x2_fields_and_rejects_invalid_values(twin):
    payload = {
        "ts": "2026-12-26T12:00:00.000Z",
        "scenario": "HELMET",
        "frame_source": "twin",
        "scene_mode": "twin",
        "camera_facing": "front",
    }
    assert _heartbeat(twin, payload=payload).status_code == 200
    tablet = twin.get("/api/v1/fleet").json()["trucks"][0]["tablet"]
    assert tablet["frame_source"] == "twin"
    assert tablet["scene_mode"] == "twin"
    assert tablet["camera_facing"] == "front"

    for bad in (
        {"scenario": "NOPE"},
        {"frame_source": "tape"},
        {"scene_mode": "virtual"},
        {"camera_facing": "up"},
        {"battery_pct": 150},
        {"ts": "not-a-time"},
        {"battery_pct": True},
    ):
        response = _heartbeat(twin, payload=bad)
        assert response.status_code == 400, bad
        assert response.json()["error"]["code"] == "VALIDATION_ERROR"


def test_telemetry_history_accumulates_samples_at_one_hz(twin):
    for _ in range(3):
        twin.clock.advance(1.0)
        twin.app.state.service.tick()

    response = twin.get("/api/v1/trucks/DEMO-01/telemetry")
    assert response.status_code == 200
    body = response.json()
    assert body["truck_id"] == "DEMO-01"
    assert body["interval_ms"] == 1000
    samples = body["samples"]
    assert len(samples) == 3
    timestamps = [sample["ts"] for sample in samples]
    assert timestamps == sorted(timestamps)
    assert timestamps == [
        "2026-12-26T12:00:01.000Z",
        "2026-12-26T12:00:02.000Z",
        "2026-12-26T12:00:03.000Z",
    ]
    assert set(samples[0]["values"]) == {
        "Temp", "Humi", "LightPct", "AmbientOn", "MotorArmed",
        "SpeedPct", "FanPct", "ActuatorMode", "SafetyHold", "LampMask",
        "BuzzerEnabled", "BuzzerActive", "BuzzerAlarmActive",
    }
    assert samples[-1]["source"] == "sim"
    assert samples[-1]["reported_at"] is None
    for sample in samples:
        assert set(sample) == {"ts", "reported_at", "source", "values"}


def test_telemetry_supports_limit_before_and_bounds(twin):
    for _ in range(5):
        twin.clock.advance(1.0)
        twin.app.state.service.tick()

    limited = twin.get("/api/v1/trucks/DEMO-01/telemetry", params={"limit": 2}).json()
    assert [sample["ts"] for sample in limited["samples"]] == [
        "2026-12-26T12:00:04.000Z",
        "2026-12-26T12:00:05.000Z",
    ]
    before = twin.get(
        "/api/v1/trucks/DEMO-01/telemetry",
        params={"before": "2026-12-26T12:00:03.000Z"},
    ).json()
    assert [sample["ts"] for sample in before["samples"]] == [
        "2026-12-26T12:00:01.000Z",
        "2026-12-26T12:00:02.000Z",
    ]
    for bad in ({"limit": 0}, {"limit": 601}, {"limit": "x"}, {"before": "bad"}):
        response = twin.get("/api/v1/trucks/DEMO-01/telemetry", params=bad)
        assert response.status_code == 400, bad


def test_camera_link_accepts_and_validates(twin):
    response = twin.post(
        "/api/v1/trucks/DEMO-01/camera-links",
        json={
            "cab_frame_id": "cab-000173",
            "road_frame_id": "road-000173",
            "captured_at": "2026-12-26T12:03:10.000Z",
        },
    )
    assert response.status_code == 200
    assert response.json() == {
        "status": "ACCEPTED",
        "truck_id": "DEMO-01",
        "cab_frame_id": "cab-000173",
        "road_frame_id": "road-000173",
        "captured_at": "2026-12-26T12:03:10.000Z",
    }

    for bad in (
        {"cab_frame_id": "", "road_frame_id": "road-1", "captured_at": "2026-12-26T12:03:10.000Z"},
        {"cab_frame_id": "cab-1", "road_frame_id": None, "captured_at": "2026-12-26T12:03:10.000Z"},
        {"cab_frame_id": "cab-1", "road_frame_id": "road-1", "captured_at": "12:03"},
    ):
        bad_response = twin.post("/api/v1/trucks/DEMO-01/camera-links", json=bad)
        assert bad_response.status_code == 400, bad
