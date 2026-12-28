"""契约 6.5、9、9.1：DetectionEvent 校验、幂等、SAFETY_HOLD 联锁与自动下发锁死/告警命令、告警时间轴。"""

import copy

HELMET_EVENT = {
    "event_id": "3f2a9c1e-7b4d-4e8a-9c21-5d6f7a8b9c0d",
    "truck_id": "DEMO-01",
    "scenario": "HELMET",
    "event_type": "NO_HELMET",
    "severity": "CRITICAL",
    "label": "head",
    "confidence": 0.87,
    "distance_m": None,
    "bbox": [0.41, 0.22, 0.58, 0.61],
    "frame_source": "camera",
    "frame_id": "road-000173",
    "occurred_at": "2026-12-26T12:03:10.123Z",
    "debounce": {"confirm_frames": 3, "cooldown_ms": 3000, "suppressed_count": 2},
}

ADAS_EVENT = {
    "event_id": "9d81c4a2-1f3e-4b7a-8c55-2e9f1d7a6b30",
    "truck_id": "DEMO-01",
    "scenario": "ADAS",
    "event_type": "ADAS_COLLISION_RISK",
    "severity": "HIGH",
    "label": "person",
    "confidence": 0.74,
    "distance_m": 4.2,
    "bbox": [0.30, 0.35, 0.52, 0.90],
    "frame_source": "sample",
    "frame_id": "road-000201",
    "occurred_at": "2026-12-26T12:06:00.500Z",
    "debounce": {"confirm_frames": 5, "cooldown_ms": 5000, "suppressed_count": 0},
}

DMS_EVENT = {
    "event_id": "c0a71b5e-2d9f-4c36-a8e4-6b1f3d9e2c77",
    "truck_id": "DEMO-01",
    "scenario": "DMS",
    "event_type": "DMS_DRIVER_ALERT",
    "severity": "CRITICAL",
    "label": "Phone",
    "confidence": 0.91,
    "distance_m": None,
    "bbox": [0.52, 0.40, 0.68, 0.66],
    "frame_source": "camera",
    "frame_id": "cab-000305",
    "occurred_at": "2026-12-26T12:07:10.000Z",
    "debounce": {"confirm_frames": 4, "cooldown_ms": 8000, "suppressed_count": 1},
}


def _post_event(twin, event, truck_id=None):
    truck_id = truck_id or event["truck_id"]
    return twin.post(f"/api/v1/trucks/{truck_id}/events", json=event)


def test_critical_detection_event_puts_running_haul_task_into_safety_hold_and_sends_commands(twin):
    task_id = twin.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "HAUL"}).json()["task_id"]

    response = _post_event(twin, HELMET_EVENT)
    assert response.status_code == 202
    assert response.json() == {
        "accepted": True,
        "event_id": HELMET_EVENT["event_id"],
        "task_status": "SAFETY_HOLD",
        "commands": [
            {
                "command_name": "CarEnable",
                "paras": {"armed": False},
                "status": "applied",
                "result_code": 0,
            },
            {
                "command_name": "ActuatorAction",
                "paras": {"mode": "ALARM", "alarm": True},
                "status": "applied",
                "result_code": 0,
            },
        ],
    }

    task = twin.get(f"/api/v1/tasks/{task_id}").json()
    assert task["status"] == "SAFETY_HOLD"
    assert task["held_from"] == "TO_LOAD"
    assert task["history"][-1] == {
        "status": "SAFETY_HOLD",
        "at": "2026-12-26T12:00:00.000Z",
        "event": "DetectionEvent 3f2a9c1e CRITICAL",
    }

    fleet = twin.get("/api/v1/fleet").json()
    demo = fleet["trucks"][0]
    assert demo["telemetry"]["MotorArmed"] is False
    assert demo["telemetry"]["SafetyHold"] is True
    assert demo["telemetry"]["ActuatorMode"] == "ALARM"
    assert demo["last_alert"] is not None
    assert demo["last_alert"]["event"]["event_id"] == HELMET_EVENT["event_id"]
    assert demo["last_alert"]["task_status"] == "SAFETY_HOLD"


def test_high_adas_event_triggers_same_safety_hold(twin):
    task_id = twin.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "HAUL"}).json()["task_id"]

    response = _post_event(twin, ADAS_EVENT)
    assert response.status_code == 202
    body = response.json()
    assert body["task_status"] == "SAFETY_HOLD"
    assert [c["command_name"] for c in body["commands"]] == ["CarEnable", "ActuatorAction"]
    assert twin.get(f"/api/v1/tasks/{task_id}").json()["held_from"] == "TO_LOAD"


def test_same_event_id_replay_returns_200_without_retriggering(twin):
    task_id = twin.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "HAUL"}).json()["task_id"]
    first = _post_event(twin, HELMET_EVENT)
    assert first.status_code == 202

    history_len = len(twin.get(f"/api/v1/tasks/{task_id}").json()["history"])
    replay = _post_event(twin, HELMET_EVENT)
    assert replay.status_code == 200
    assert replay.json() == first.json()
    assert len(twin.get(f"/api/v1/tasks/{task_id}").json()["history"]) == history_len

    timeline = twin.get("/api/v1/trucks/DEMO-01/events").json()["events"]
    assert len(timeline) == 1


def test_second_event_while_safety_hold_keeps_held_from_and_commands_still_sent(twin):
    task_id = twin.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "HAUL"}).json()["task_id"]
    _post_event(twin, HELMET_EVENT)
    task_before = twin.get(f"/api/v1/tasks/{task_id}").json()

    response = _post_event(twin, DMS_EVENT)
    assert response.status_code == 202
    assert response.json()["task_status"] == "SAFETY_HOLD"
    assert [c["command_name"] for c in response.json()["commands"]] == ["CarEnable", "ActuatorAction"]
    task_after = twin.get(f"/api/v1/tasks/{task_id}").json()
    assert task_after["held_from"] == "TO_LOAD"
    assert len(task_after["history"]) == len(task_before["history"])
    assert task_after["updated_at"] == task_before["updated_at"]


def test_event_without_running_task_leaves_task_and_still_locks_and_alarms(twin):
    task_id = twin.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "HAUL"}).json()["task_id"]
    twin.post(f"/api/v1/tasks/{task_id}/reset", json={})
    completed = twin.get(f"/api/v1/tasks/{task_id}").json()
    assert completed["status"] == "IDLE"

    response = _post_event(twin, ADAS_EVENT)
    assert response.status_code == 202
    assert response.json()["task_status"] == "IDLE"
    assert [c["command_name"] for c in response.json()["commands"]] == ["CarEnable", "ActuatorAction"]
    assert twin.get(f"/api/v1/tasks/{task_id}").json()["status"] == "IDLE"

    fleet = twin.get("/api/v1/fleet").json()["trucks"][0]
    assert fleet["telemetry"]["SafetyHold"] is True
    assert fleet["telemetry"]["MotorArmed"] is False


def test_event_for_truck_with_no_task_reports_null_task_status(twin):
    event = {**ADAS_EVENT, "truck_id": "SIM-02"}
    response = twin.post("/api/v1/trucks/SIM-02/events", json=event)
    assert response.status_code == 202
    assert response.json()["task_status"] is None
    assert [c["command_name"] for c in response.json()["commands"]] == ["CarEnable", "ActuatorAction"]


def test_validation_rejects_unpaired_scenario_event_type_and_helmet_non_critical(twin):
    invalid = copy.deepcopy(HELMET_EVENT)
    invalid["severity"] = "HIGH"
    cases = [invalid]
    mismatch = copy.deepcopy(HELMET_EVENT)
    mismatch["event_type"] = "ADAS_COLLISION_RISK"
    cases.append(mismatch)
    bad_scenario = copy.deepcopy(HELMET_EVENT)
    bad_scenario["scenario"] = "NOPE"
    cases.append(bad_scenario)
    bad_uuid = copy.deepcopy(HELMET_EVENT)
    bad_uuid["event_id"] = "not-a-uuid"
    cases.append(bad_uuid)
    bad_severity = copy.deepcopy(ADAS_EVENT)
    bad_severity["severity"] = "LOW"
    cases.append(bad_severity)
    bad_debounce = copy.deepcopy(ADAS_EVENT)
    bad_debounce["debounce"] = {"confirm_frames": 5, "cooldown_ms": 5000}
    cases.append(bad_debounce)
    bad_bbox = copy.deepcopy(ADAS_EVENT)
    bad_bbox["bbox"] = [0.1, 0.2, 1.5, 0.9]
    cases.append(bad_bbox)
    bad_source = copy.deepcopy(ADAS_EVENT)
    bad_source["frame_source"] = "tape"
    cases.append(bad_source)
    bad_mode = copy.deepcopy(ADAS_EVENT)
    bad_mode["scene_mode"] = "virtual"
    cases.append(bad_mode)
    bad_facing = copy.deepcopy(ADAS_EVENT)
    bad_facing["camera_facing"] = "back"
    cases.append(bad_facing)
    for payload in cases:
        response = _post_event(twin, payload)
        assert response.status_code == 400, payload
        assert response.json()["error"]["code"] == "VALIDATION_ERROR"

    mismatched_truck = {**ADAS_EVENT, "truck_id": "SIM-02"}
    response = twin.post("/api/v1/trucks/DEMO-01/events", json=mismatched_truck)
    assert response.status_code == 400
    assert response.json()["error"]["code"] == "VALIDATION_ERROR"


def test_event_accepts_optional_source_mode_and_facing_fields(twin):
    event = copy.deepcopy(ADAS_EVENT)
    event["event_id"] = "a7c9f5df-58b6-4bf1-9e99-1d6e0c4b5e52"
    event["frame_source"] = "twin"
    event["scene_mode"] = "twin"
    event["camera_facing"] = "front"
    response = _post_event(twin, event)
    assert response.status_code == 202
    stored = twin.get("/api/v1/trucks/DEMO-01/events").json()["events"][0]
    assert stored["frame_source"] == "twin"
    assert stored["scene_mode"] == "twin"
    assert stored["camera_facing"] == "front"


def test_event_timeline_returns_newest_first_with_server_fields(twin):
    twin.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "HAUL"})
    _post_event(twin, HELMET_EVENT)
    twin.clock.advance(1.0)
    _post_event(twin, DMS_EVENT)

    response = twin.get("/api/v1/trucks/DEMO-01/events")
    assert response.status_code == 200
    body = response.json()
    assert body["truck_id"] == "DEMO-01"
    events = body["events"]
    assert [event["event_id"] for event in events] == [DMS_EVENT["event_id"], HELMET_EVENT["event_id"]]
    newest = events[0]
    assert newest["received_at"] == "2026-12-26T12:00:01.000Z"
    assert newest["task_status"] == "SAFETY_HOLD"
    assert newest["hold_triggered"] is False
    assert newest["commands"][0] == {
        "command_name": "CarEnable",
        "paras": {"armed": False},
        "status": "applied",
        "result_code": 0,
    }
    oldest = events[1]
    assert oldest["hold_triggered"] is True
    assert oldest["received_at"] == "2026-12-26T12:00:00.000Z"

    limited = twin.get("/api/v1/trucks/DEMO-01/events", params={"limit": 1}).json()
    assert [event["event_id"] for event in limited["events"]] == [DMS_EVENT["event_id"]]

    bad = twin.get("/api/v1/trucks/DEMO-01/events", params={"limit": "0"})
    assert bad.status_code == 400
