"""契约 6.10–6.13、7.2：任务派发、复位、安全解除与 HAUL/INSPECT 流转。"""


def _dispatch(twin, truck_id="DEMO-01", task_type="HAUL", **extra):
    return twin.post("/api/v1/tasks", json={"truck_id": truck_id, "task_type": task_type, **extra})


def _geofence(twin, zone, event, at, truck_id="DEMO-01", **extra):
    # 让假时钟跟上上报时刻，后台 tick 才能结算停留计时
    from datetime import datetime

    moment = datetime.fromisoformat(at.replace("Z", "+00:00"))
    if moment > twin.clock.now():
        twin.clock.advance((moment - twin.clock.now()).total_seconds())
    return twin.post(
        f"/api/v1/trucks/{truck_id}/geofence-events",
        json={"zone": zone, "event": event, "at": at, **extra},
    )


def test_dispatch_haul_task_starts_in_to_load(twin):
    response = _dispatch(twin)

    assert response.status_code == 200
    task = response.json()
    assert task["truck_id"] == "DEMO-01"
    assert task["task_type"] == "HAUL"
    assert task["status"] == "TO_LOAD"
    assert task["held_from"] is None
    assert task["duration_s"] is None
    assert task["created_at"] == task["updated_at"]
    assert task["history"] == [
        {"status": "TO_LOAD", "at": task["created_at"], "event": "dispatch"}
    ]
    assert task["task_id"].startswith("t-20261226-")


def test_second_dispatch_while_task_unfinished_is_conflict(twin):
    first = _dispatch(twin).json()

    response = _dispatch(twin)
    assert response.status_code == 409
    body = response.json()
    assert body["error"]["code"] == "CONFLICT"
    assert body["error"]["details"] == {
        "truck_id": "DEMO-01",
        "task_id": first["task_id"],
        "status": "TO_LOAD",
    }


def test_dispatch_rejects_invalid_task_type_and_duration(twin):
    for payload in (
        {"truck_id": "DEMO-01", "task_type": "HAUL", "duration_s": 30},
        {"truck_id": "DEMO-01", "task_type": "INSPECT", "duration_s": 5},
        {"truck_id": "DEMO-01", "task_type": "INSPECT", "duration_s": 4000},
        {"truck_id": "DEMO-01", "task_type": "INSPECT", "duration_s": "60"},
        {"truck_id": "DEMO-01"},
    ):
        response = twin.post("/api/v1/tasks", json=payload)
        assert response.status_code == 400, payload
        assert response.json()["error"]["code"] == "VALIDATION_ERROR"


def test_dispatch_inspect_defaults_to_default_duration_and_goes_straight_to_hauling(twin):
    task = _dispatch(twin, task_type="INSPECT").json()
    assert task["status"] == "HAULING"
    assert task["duration_s"] == 60
    assert task["history"] == [
        {"status": "HAULING", "at": task["created_at"], "event": "dispatch"}
    ]


def test_dispatch_after_completed_task_is_allowed_and_list_is_newest_first(twin):
    first_id = _dispatch(twin).json()["task_id"]
    twin.post(f"/api/v1/tasks/{first_id}/reset", json={"operator": "dispatcher-01"})
    twin.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "INSPECT", "duration_s": 30})

    listing = twin.get("/api/v1/tasks", params={"truck_id": "DEMO-01"}).json()
    assert [task["task_type"] for task in listing["tasks"]] == ["INSPECT", "HAUL"]
    assert all(task["truck_id"] == "DEMO-01" for task in listing["tasks"])


def test_task_query_and_list_without_filter(twin):
    task_id = _dispatch(twin).json()["task_id"]
    fetched = twin.get(f"/api/v1/tasks/{task_id}")
    assert fetched.status_code == 200
    assert fetched.json()["task_id"] == task_id

    twin.app.state.service.tick()  # 触发 SIM-02 的 mock 自动派车
    listing = twin.get("/api/v1/tasks").json()
    mine = [task for task in listing["tasks"] if task["task_id"] == task_id]
    assert len(mine) == 1 and mine[0]["truck_id"] == "DEMO-01"
    assert any(task["truck_id"] == "SIM-02" for task in listing["tasks"])


def test_sim02_is_auto_dispatched_in_mock_mode(twin):
    twin.app.state.service.tick()
    listing = twin.get("/api/v1/tasks", params={"truck_id": "SIM-02"}).json()
    assert len(listing["tasks"]) == 1
    sim = listing["tasks"][0]
    assert sim["status"] == "TO_LOAD"
    assert sim["history"][0]["event"] == "auto dispatch"


def test_haul_flow_enters_loading_and_completes_after_three_seconds_in_load_zone(twin):
    task_id = _dispatch(twin).json()["task_id"]

    loading = _geofence(twin, "LOAD_ZONE", "enter", "2026-12-26T12:00:30.000Z")
    assert loading.status_code == 200
    assert loading.json() == {
        "accepted": True,
        "truck_id": "DEMO-01",
        "zones": ["LOAD_ZONE"],
        "task_status": "LOADING",
        "commands": [
            {
                "command_name": "ActuatorAction",
                "paras": {"mode": "LOAD", "alarm": False},
                "status": "applied",
                "result_code": 0,
            }
        ],
    }

    # 12:00:33 满 3 s：后台 tick 推进到 HAULING 并下发 IDLE
    twin.clock.advance(3.0)
    twin.app.state.service.tick()

    task = twin.get(f"/api/v1/tasks/{task_id}").json()
    assert task["status"] == "HAULING"
    assert task["history"][-1] == {
        "status": "HAULING",
        "at": "2026-12-26T12:00:33.000Z",
        "event": "loading done",
    }
    fleet = twin.get("/api/v1/fleet").json()
    assert fleet["trucks"][0]["telemetry"]["ActuatorMode"] == "IDLE"

    exiting = _geofence(twin, "LOAD_ZONE", "exit", "2026-12-26T12:00:45.000Z")
    assert exiting.json()["task_status"] == "HAULING"
    assert exiting.json()["commands"] == []


def test_loading_exit_before_dwell_falls_back_to_to_load_with_idle(twin):
    task_id = _dispatch(twin).json()["task_id"]
    _geofence(twin, "LOAD_ZONE", "enter", "2026-12-26T12:00:30.000Z")

    response = _geofence(twin, "LOAD_ZONE", "exit", "2026-12-26T12:00:32.000Z")
    assert response.json() == {
        "accepted": True,
        "truck_id": "DEMO-01",
        "zones": [],
        "task_status": "TO_LOAD",
        "commands": [
            {
                "command_name": "ActuatorAction",
                "paras": {"mode": "IDLE", "alarm": False},
                "status": "applied",
                "result_code": 0,
            }
        ],
    }
    task = twin.get(f"/api/v1/tasks/{task_id}").json()
    assert task["status"] == "TO_LOAD"
    assert task["history"][-1]["event"] == "exit LOAD_ZONE"


def test_dwell_completion_takes_precedence_when_vehicle_stays_past_three_seconds(twin):
    task_id = _dispatch(twin).json()["task_id"]
    _geofence(twin, "LOAD_ZONE", "enter", "2026-12-26T12:00:30.000Z")

    # 离开上报晚到（12:00:40），但停留早已满 3 s：任务业已推进到 HAULING
    response = _geofence(twin, "LOAD_ZONE", "exit", "2026-12-26T12:00:40.000Z")
    assert response.json()["task_status"] == "HAULING"
    assert response.json()["commands"] == []
    task = twin.get(f"/api/v1/tasks/{task_id}").json()
    assert [entry["status"] for entry in task["history"]] == ["TO_LOAD", "LOADING", "HAULING"]
    assert task["history"][-1]["at"] == "2026-12-26T12:00:33.000Z"


def test_dumping_flow_and_completion_and_hauls_ignore_zones_when_wrong_state(twin):
    task_id = _dispatch(twin).json()["task_id"]
    # TO_LOAD 时进入 DUMP_ZONE：不是运石任务的卸料时机，任务不变
    ignored = _geofence(twin, "DUMP_ZONE", "enter", "2026-12-26T12:00:01.000Z")
    assert ignored.json()["task_status"] == "TO_LOAD"
    assert ignored.json()["commands"] == []
    _geofence(twin, "DUMP_ZONE", "exit", "2026-12-26T12:00:02.000Z")

    _geofence(twin, "LOAD_ZONE", "enter", "2026-12-26T12:00:10.000Z")
    twin.clock.advance(3.0)
    twin.app.state.service.tick()
    _geofence(twin, "LOAD_ZONE", "exit", "2026-12-26T12:00:15.000Z")

    dumping = _geofence(twin, "DUMP_ZONE", "enter", "2026-12-26T12:00:20.000Z")
    assert dumping.json()["task_status"] == "DUMPING"
    assert dumping.json()["commands"][0]["paras"] == {"mode": "DUMP", "alarm": False}

    twin.clock.advance(3.0)
    twin.app.state.service.tick()
    task = twin.get(f"/api/v1/tasks/{task_id}").json()
    assert task["status"] == "COMPLETED"
    assert task["history"][-1]["event"] == "dumping done"

    exiting = _geofence(twin, "DUMP_ZONE", "exit", "2026-12-26T12:00:30.000Z")
    assert exiting.json()["task_status"] == "COMPLETED"
    assert exiting.json()["commands"] == []


def test_dumping_exit_before_dwell_falls_back_to_hauling(twin):
    task_id = _dispatch(twin).json()["task_id"]
    _geofence(twin, "LOAD_ZONE", "enter", "2026-12-26T12:00:10.000Z")
    twin.clock.advance(3.0)
    twin.app.state.service.tick()
    _geofence(twin, "LOAD_ZONE", "exit", "2026-12-26T12:00:15.000Z")
    _geofence(twin, "DUMP_ZONE", "enter", "2026-12-26T12:00:20.000Z")

    response = _geofence(twin, "DUMP_ZONE", "exit", "2026-12-26T12:00:21.000Z")
    assert response.json()["task_status"] == "HAULING"
    assert response.json()["commands"][0]["paras"] == {"mode": "IDLE", "alarm": False}
    assert twin.get(f"/api/v1/tasks/{task_id}").json()["history"][-1]["event"] == "exit DUMP_ZONE"


def test_inspect_task_ignores_load_and_dump_zones_and_completes_after_duration(twin):
    task = _dispatch(twin, task_type="INSPECT", duration_s=10).json()
    task_id = task["task_id"]

    entered = _geofence(twin, "LOAD_ZONE", "enter", "2026-12-26T12:00:05.000Z")
    assert entered.json()["task_status"] == "HAULING"
    assert entered.json()["commands"] == []
    _geofence(twin, "LOAD_ZONE", "exit", "2026-12-26T12:00:06.000Z")

    twin.clock.advance(3.0)
    twin.app.state.service.tick()
    assert twin.get(f"/api/v1/tasks/{task_id}").json()["status"] == "HAULING"

    twin.clock.advance(1.0)
    twin.app.state.service.tick()
    done = twin.get(f"/api/v1/tasks/{task_id}").json()
    assert done["status"] == "COMPLETED"
    assert done["history"][-1] == {
        "status": "COMPLETED",
        "at": "2026-12-26T12:00:10.000Z",
        "event": "inspect done",
    }


def test_duplicate_enter_and_orphan_exit_are_ignored(twin):
    _dispatch(twin)
    first = _geofence(twin, "DARK_ZONE", "enter", "2026-12-26T12:00:01.000Z")
    assert first.status_code == 200
    assert first.json()["commands"] == []
    assert first.json()["zones"] == ["DARK_ZONE"]

    again = _geofence(twin, "DARK_ZONE", "enter", "2026-12-26T12:00:02.000Z")
    assert again.status_code == 200
    assert again.json()["commands"] == []
    assert again.json()["zones"] == ["DARK_ZONE"]

    orphan = _geofence(twin, "RAMP_ZONE", "exit", "2026-12-26T12:00:03.000Z")
    assert orphan.status_code == 200
    assert orphan.json()["commands"] == []
    assert orphan.json()["zones"] == ["DARK_ZONE"]


def test_reset_moves_task_to_idle_and_sends_idle_actuator_action(twin):
    task_id = _dispatch(twin).json()["task_id"]
    _geofence(twin, "LOAD_ZONE", "enter", "2026-12-26T12:00:10.000Z")
    assert twin.get("/api/v1/fleet").json()["trucks"][0]["telemetry"]["ActuatorMode"] == "LOAD"

    response = twin.post(f"/api/v1/tasks/{task_id}/reset", json={"operator": "dispatcher-01"})
    assert response.status_code == 200
    task = response.json()
    assert task["status"] == "IDLE"
    assert task["held_from"] is None
    assert task["history"][-1] == {
        "status": "IDLE",
        "at": "2026-12-26T12:00:10.000Z",
        "event": "reset",
    }
    fleet = twin.get("/api/v1/fleet").json()
    assert fleet["trucks"][0]["telemetry"]["ActuatorMode"] == "IDLE"

    twin.clock.advance(3.0)
    twin.app.state.service.tick()
    assert twin.get(f"/api/v1/tasks/{task_id}").json()["status"] == "IDLE"


def test_reset_historical_task_preserves_current_loading_and_its_timer(twin):
    old_id = _dispatch(twin, task_type="INSPECT", duration_s=10).json()["task_id"]
    twin.clock.advance(10)
    twin.app.state.service.tick()
    old_url = f"/api/v1/tasks/{old_id}"
    old_task = twin.get(old_url).json()
    assert old_task["status"] == "COMPLETED"

    current_id = _dispatch(twin).json()["task_id"]
    _geofence(twin, "LOAD_ZONE", "enter", "2026-12-26T12:00:10.000Z")
    before = twin.get("/api/v1/fleet").json()["trucks"][0]
    assert before["task"]["status"] == "LOADING"
    assert before["telemetry"]["ActuatorMode"] == "LOAD"

    rejected = twin.post(f"{old_url}/reset", json={})
    assert rejected.status_code == 409
    assert rejected.json()["error"]["code"] == "CONFLICT"
    assert twin.get(old_url).json() == old_task
    assert twin.get("/api/v1/fleet").json()["trucks"][0] == before

    twin.clock.advance(3)
    twin.app.state.service.tick()
    assert twin.get(f"/api/v1/tasks/{current_id}").json()["status"] == "HAULING"


def test_reset_historical_task_does_not_clear_current_interlock(twin):
    old_id = _dispatch(twin).json()["task_id"]
    assert twin.post(f"/api/v1/tasks/{old_id}/reset", json={}).status_code == 200
    _dispatch(twin)
    assert twin.post("/api/v1/control-proxy", json={
        "truck_id": "DEMO-01", "service_id": "SmartCockpit",
        "command_name": "CarEnable", "paras": {"armed": False},
    }).status_code == 200
    before = twin.get("/api/v1/fleet").json()["trucks"][0]
    assert before["task"]["status"] == "SAFETY_HOLD"
    assert before["telemetry"]["SafetyHold"] is True

    rejected = twin.post(f"/api/v1/tasks/{old_id}/reset", json={})
    assert rejected.status_code == 409
    assert rejected.json()["error"]["code"] == "CONFLICT"
    assert twin.get("/api/v1/fleet").json()["trucks"][0] == before


def test_release_returns_to_held_from_and_clears_safety_state(twin):
    task_id = _dispatch(twin).json()["task_id"]
    _geofence(twin, "LOAD_ZONE", "enter", "2026-12-26T12:00:10.000Z")
    twin.clock.advance(3.0)
    twin.app.state.service.tick()
    assert twin.get(f"/api/v1/tasks/{task_id}").json()["status"] == "HAULING"

    event = {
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
        "occurred_at": "2026-12-26T12:00:10.123Z",
        "debounce": {"confirm_frames": 3, "cooldown_ms": 3000, "suppressed_count": 2},
    }
    twin.post("/api/v1/trucks/DEMO-01/events", json=event)

    response = twin.post(
        f"/api/v1/tasks/{task_id}/release",
        json={"operator": "safety-01", "note": "已确认装卸区无人滞留"},
    )
    assert response.status_code == 200
    task = response.json()
    assert task["status"] == "HAULING"
    assert task["held_from"] is None
    assert task["history"][-1]["event"] == "release"
    fleet = twin.get("/api/v1/fleet").json()
    omitted = fleet["trucks"][0]["telemetry"]
    assert omitted["SafetyHold"] is False
    assert omitted["ActuatorMode"] == "IDLE"
    assert omitted["MotorArmed"] is False


def test_release_without_safety_hold_is_conflict_and_reset_while_hold_is_conflict(twin):
    task_id = _dispatch(twin).json()["task_id"]
    not_held = twin.post(f"/api/v1/tasks/{task_id}/release", json={})
    assert not_held.status_code == 409
    assert not_held.json()["error"]["code"] == "CONFLICT"

    twin.post(
        "/api/v1/control-proxy",
        json={
            "truck_id": "DEMO-01",
            "service_id": "SmartCockpit",
            "command_name": "CarEnable",
            "paras": {"armed": False},
        },
    )
    blocked = twin.post(f"/api/v1/tasks/{task_id}/reset", json={})
    assert blocked.status_code == 409
    assert blocked.json()["error"]["code"] == "CONFLICT"
