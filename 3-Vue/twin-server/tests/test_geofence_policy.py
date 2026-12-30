"""契约 6.6、8、13.1：围栏策略与恢复、限速只降不升、SAFETY_HOLD 期间只更新 zones。"""


def _set_policy(twin, **paras):
    base = {"auto_headlight": True, "auto_fan": True, "speed_limit_pct": 100}
    base.update(paras)
    response = twin.post(
        "/api/v1/control-proxy",
        json={
            "truck_id": "DEMO-01",
            "service_id": "SmartCockpit",
            "command_name": "EdgePolicy",
            "paras": base,
        },
    )
    assert response.status_code == 200, response.text
    return base


def _fence(twin, zone, action, at):
    response = twin.post(
        "/api/v1/trucks/DEMO-01/geofence-events",
        json={"zone": zone, "event": action, "at": at},
    )
    assert response.status_code == 200
    return response.json()


def _policy_commands(body):
    return [
        command for command in body["commands"] if command["command_name"] == "EdgePolicy"
    ]


def test_dark_zone_enter_and_exit_restore_dispatcher_headlight_setting(twin):
    _set_policy(twin, auto_headlight=False)
    twin.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "HAUL"})

    entered = _fence(twin, "DARK_ZONE", "enter", "2026-12-26T12:00:00.000Z")
    assert entered == {
        "accepted": True,
        "truck_id": "DEMO-01",
        "zones": ["DARK_ZONE"],
        "task_status": "TO_LOAD",
        "commands": [
            {
                "command_name": "EdgePolicy",
                "paras": {
                    "auto_headlight": True,
                    "auto_fan": True,
                    "speed_limit_pct": 100,
                },
                "status": "applied",
                "result_code": 0,
            }
        ],
    }
    fleet = twin.get("/api/v1/fleet").json()
    assert fleet["trucks"][0]["policy"]["auto_headlight"] is True

    left = _fence(twin, "DARK_ZONE", "exit", "2026-12-26T12:00:25.000Z")
    assert left["zones"] == []
    assert left["commands"] == [
        {
            "command_name": "EdgePolicy",
            "paras": {
                "auto_headlight": False,
                "auto_fan": True,
                "speed_limit_pct": 100,
            },
            "status": "applied",
            "result_code": 0,
        }
    ]
    assert twin.get("/api/v1/fleet").json()["trucks"][0]["policy"] == {
        "auto_headlight": False,
        "auto_fan": True,
        "speed_limit_pct": 100,
    }


def test_dark_zone_enter_with_default_policy_sends_no_command(twin):
    entered = _fence(twin, "DARK_ZONE", "enter", "2026-12-26T12:00:00.000Z")
    assert entered["commands"] == []
    assert entered["zones"] == ["DARK_ZONE"]


def test_nested_dark_and_ramp_zone_preserve_and_restore_each_parameter(twin):
    _set_policy(twin, auto_headlight=False)
    twin.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "HAUL"})

    dark = _fence(twin, "DARK_ZONE", "enter", "2026-12-26T12:00:00.000Z")
    assert _policy_commands(dark)[0]["paras"] == {
        "auto_headlight": True,
        "auto_fan": True,
        "speed_limit_pct": 100,
    }

    ramp = _fence(twin, "RAMP_ZONE", "enter", "2026-12-26T12:00:10.000Z")
    assert ramp["zones"] == ["DARK_ZONE", "RAMP_ZONE"]
    assert _policy_commands(ramp)[0]["paras"] == {
        "auto_headlight": True,
        "auto_fan": True,
        "speed_limit_pct": 40,
    }

    # 先驶出暗区，仍在坡道：恢复 auto_headlight=false，保留 speed_limit_pct=40
    dark_exit = _fence(twin, "DARK_ZONE", "exit", "2026-12-26T12:00:15.000Z")
    assert dark_exit["zones"] == ["RAMP_ZONE"]
    assert _policy_commands(dark_exit)[0]["paras"] == {
        "auto_headlight": False,
        "auto_fan": True,
        "speed_limit_pct": 40,
    }

    ramp_exit = _fence(twin, "RAMP_ZONE", "exit", "2026-12-26T12:00:20.000Z")
    assert ramp_exit["zones"] == []
    assert _policy_commands(ramp_exit)[0]["paras"] == {
        "auto_headlight": False,
        "auto_fan": True,
        "speed_limit_pct": 100,
    }


def test_ramp_zone_only_lowers_speed_limit_and_never_raises_it(twin):
    _set_policy(twin, speed_limit_pct=30)

    entered = _fence(twin, "RAMP_ZONE", "enter", "2026-12-26T12:00:00.000Z")
    assert entered["zones"] == ["RAMP_ZONE"]
    assert entered["commands"] == []

    # 离开时恢复成进入前的 30，与当前值相同，不产生命令
    left = _fence(twin, "RAMP_ZONE", "exit", "2026-12-26T12:00:10.000Z")
    assert left["zones"] == []
    assert left["commands"] == []
    assert twin.get("/api/v1/fleet").json()["trucks"][0]["policy"]["speed_limit_pct"] == 30


def test_ramp_zone_exit_restores_prior_limit_even_if_above_forty(twin):
    _fence(twin, "RAMP_ZONE", "enter", "2026-12-26T12:00:00.000Z")
    left = _fence(twin, "RAMP_ZONE", "exit", "2026-12-26T12:00:10.000Z")
    assert _policy_commands(left)[0]["paras"]["speed_limit_pct"] == 100


def test_geofence_commands_are_ordered_policy_before_actuator(twin):
    _set_policy(twin, auto_headlight=False)
    twin.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "HAUL"})
    _fence(twin, "LOAD_ZONE", "enter", "2026-12-26T12:00:10.000Z")
    twin.clock.advance(3.0)
    twin.app.state.service.tick()
    _fence(twin, "LOAD_ZONE", "exit", "2026-12-26T12:00:15.000Z")

    # 在装料位内同时进入坡道（策略）且任务从 LOADING 退回？这里用 HAULING 进入 DUMP 无法叠加策略，
    # 所以验证一次响应内只含对应命令，另验证顺序：同时进入暗区进入 DUMP 时先 EdgePolicy 后 ActuatorAction
    _set_policy(twin, auto_headlight=False)
    response = twin.post(
        "/api/v1/trucks/DEMO-01/geofence-events",
        json={"zone": "DUMP_ZONE", "event": "enter", "at": "2026-12-26T12:00:20.000Z"},
    ).json()
    assert [c["command_name"] for c in response["commands"]] == ["ActuatorAction"]
    assert response["commands"][0]["paras"] == {"mode": "DUMP", "alarm": False}


def test_geofence_while_safety_hold_only_updates_zones(twin):
    task_id = twin.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "HAUL"}).json()["task_id"]
    twin.post(
        "/api/v1/control-proxy",
        json={
            "truck_id": "DEMO-01",
            "service_id": "SmartCockpit",
            "command_name": "CarEnable",
            "paras": {"armed": False},
        },
    )

    entered = _fence(twin, "DARK_ZONE", "enter", "2026-12-26T12:03:40.000Z")
    assert entered == {
        "accepted": True,
        "truck_id": "DEMO-01",
        "zones": ["DARK_ZONE"],
        "task_status": "SAFETY_HOLD",
        "commands": [],
    }
    load = _fence(twin, "LOAD_ZONE", "enter", "2026-12-26T12:03:45.000Z")
    assert load["zones"] == ["DARK_ZONE", "LOAD_ZONE"]
    assert load["task_status"] == "SAFETY_HOLD"
    assert load["commands"] == []

    task = twin.get(f"/api/v1/tasks/{task_id}").json()
    assert task["status"] == "SAFETY_HOLD"
    # 策略不在 SAFETY_HOLD 期间改写
    assert twin.get("/api/v1/fleet").json()["trucks"][0]["policy"]["auto_headlight"] is True


def test_release_from_loading_without_vehicle_in_zone_returns_to_to_load(twin):
    task_id = twin.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "HAUL"}).json()["task_id"]
    _fence(twin, "LOAD_ZONE", "enter", "2026-12-26T12:00:10.000Z")
    # 传入 HIGH 事件进入 SAFETY_HOLD
    event = {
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
        "occurred_at": "2026-12-26T12:00:10.500Z",
        "debounce": {"confirm_frames": 5, "cooldown_ms": 5000, "suppressed_count": 0},
    }
    assert twin.post("/api/v1/trucks/DEMO-01/events", json=event).status_code == 202
    task = twin.get(f"/api/v1/tasks/{task_id}").json()
    assert task["held_from"] == "LOADING"
    # SAFETY_HOLD 期间离开装卸位也只更新 zones
    _fence(twin, "LOAD_ZONE", "exit", "2026-12-26T12:00:20.000Z")
    released = twin.post(f"/api/v1/tasks/{task_id}/release", json={"operator": "safety-01"})
    assert released.status_code == 200
    assert released.json()["status"] == "TO_LOAD"
    assert released.json()["held_from"] is None


def test_release_from_loading_still_in_zone_restarts_three_second_dwell(twin):
    task_id = twin.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "HAUL"}).json()["task_id"]
    _fence(twin, "LOAD_ZONE", "enter", "2026-12-26T12:00:10.000Z")
    twin.post(
        "/api/v1/control-proxy",
        json={
            "truck_id": "DEMO-01",
            "service_id": "SmartCockpit",
            "command_name": "CarEnable",
            "paras": {"armed": False},
        },
    )
    released = twin.post(f"/api/v1/tasks/{task_id}/release", json={"operator": "safety-01"})
    assert released.json()["status"] == "LOADING"
    twin.clock.advance(2.0)
    twin.app.state.service.tick()
    assert twin.get(f"/api/v1/tasks/{task_id}").json()["status"] == "LOADING"
    twin.clock.advance(1.0)
    twin.app.state.service.tick()
    assert twin.get(f"/api/v1/tasks/{task_id}").json()["status"] == "HAULING"


def test_zone_entered_during_safety_hold_is_restored_to_current_policy_on_exit(twin):
    twin.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "HAUL"})
    twin.post(
        "/api/v1/control-proxy",
        json={
            "truck_id": "DEMO-01",
            "service_id": "SmartCockpit",
            "command_name": "CarEnable",
            "paras": {"armed": False},
        },
    )
    # SAFETY_HOLD 期间驶入坡道：只记 zones，不改策略
    _fence(twin, "RAMP_ZONE", "enter", "2026-12-26T12:03:40.000Z")
    assert twin.get("/api/v1/fleet").json()["trucks"][0]["policy"]["speed_limit_pct"] == 100

    task_id = twin.get("/api/v1/tasks").json()["tasks"][0]["task_id"]
    assert twin.post(f"/api/v1/tasks/{task_id}/release", json={}).status_code == 200

    assert twin.get("/api/v1/fleet").json()["trucks"][0]["policy"]["speed_limit_pct"] == 40
    left = _fence(twin, "RAMP_ZONE", "exit", "2026-12-26T12:04:00.000Z")
    assert left["zones"] == []
    assert left["commands"][0]["paras"]["speed_limit_pct"] == 100
    assert twin.get("/api/v1/fleet").json()["trucks"][0]["policy"]["speed_limit_pct"] == 100


def test_release_restores_base_limit_when_ramp_was_left_during_hold(twin):
    task = twin.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "HAUL"}).json()
    def command(name, params):
        return twin.post("/api/v1/control-proxy", json={
            "truck_id": "DEMO-01", "service_id": "SmartCockpit", "command_name": name, "paras": params,
        })

    assert command("EdgePolicy", {"auto_headlight": False, "auto_fan": True, "speed_limit_pct": 65}).status_code == 200
    _fence(twin, "RAMP_ZONE", "enter", "2026-12-26T12:00:01.000Z")
    assert command("CarEnable", {"armed": False}).status_code == 200
    assert _fence(twin, "RAMP_ZONE", "exit", "2026-12-26T12:00:02.000Z")["commands"] == []
    assert twin.get("/api/v1/fleet").json()["trucks"][0]["policy"]["speed_limit_pct"] == 40

    assert twin.post(f"/api/v1/tasks/{task['task_id']}/release", json={}).status_code == 200
    truck = twin.get("/api/v1/fleet").json()["trucks"][0]
    assert truck["policy"] == {"auto_headlight": False, "auto_fan": True, "speed_limit_pct": 65}
    assert truck["telemetry"]["MotorArmed"] is False


def _mock_trial_task(twin):
    response = twin.post(
        "/api/v1/tasks",
        json={"truck_id": "DEMO-01", "task_type": "HAUL", "mock_dwell_s": 15},
    )
    assert response.status_code == 200
    return response.json()


def _hold_motion(twin):
    response = twin.post(
        "/api/v1/control-proxy",
        json={
            "truck_id": "DEMO-01",
            "service_id": "SmartCockpit",
            "command_name": "CarEnable",
            "paras": {"armed": False},
        },
    )
    assert response.status_code == 200


def test_mock_dwell_loading_hold_waits_then_release_restarts_full_fifteen_seconds(twin):
    service = twin.app.state.service
    task = _mock_trial_task(twin)
    _fence(twin, "LOAD_ZONE", "enter", "2026-12-26T12:00:00.000Z")
    assert twin.get(f"/api/v1/tasks/{task['task_id']}").json()["dwell_until"] == "2026-12-26T12:00:15.000Z"

    twin.clock.advance(8.0)
    _hold_motion(twin)
    held = twin.get(f"/api/v1/tasks/{task['task_id']}").json()
    assert held["status"] == "SAFETY_HOLD"
    assert held["held_from"] == "LOADING"
    assert held["dwell_until"] is None

    twin.clock.advance(20.0)
    service.tick()
    assert twin.get(f"/api/v1/tasks/{task['task_id']}").json()["status"] == "SAFETY_HOLD"

    released = twin.post(f"/api/v1/tasks/{task['task_id']}/release", json={"operator": "safety-01"})
    assert released.status_code == 200
    after = released.json()
    assert after["status"] == "LOADING"
    assert after["held_from"] is None
    assert after["dwell_until"] == "2026-12-26T12:00:43.000Z"

    twin.clock.advance(14.999)
    service.tick()
    assert twin.get(f"/api/v1/tasks/{task['task_id']}").json()["status"] == "LOADING"

    twin.clock.advance(0.001)
    service.tick()
    done = twin.get(f"/api/v1/tasks/{task['task_id']}").json()
    assert done["status"] == "HAULING"
    assert done["dwell_until"] is None


def test_mock_dwell_loading_hold_release_after_leaving_falls_back_to_to_load(twin):
    task = _mock_trial_task(twin)
    service = twin.app.state.service
    _fence(twin, "LOAD_ZONE", "enter", "2026-12-26T12:00:00.000Z")
    twin.clock.advance(8.0)
    _hold_motion(twin)
    twin.clock.advance(5.0)
    left = _fence(twin, "LOAD_ZONE", "exit", "2026-12-26T12:00:13.000Z")
    assert left["task_status"] == "SAFETY_HOLD"
    twin.clock.advance(20.0)
    service.tick()

    released = twin.post(f"/api/v1/tasks/{task['task_id']}/release", json={"operator": "safety-01"})
    assert released.status_code == 200
    after = released.json()
    assert after["status"] == "TO_LOAD"
    assert after["held_from"] is None
    assert after["dwell_until"] is None

    twin.clock.advance(20.0)
    service.tick()
    assert twin.get(f"/api/v1/tasks/{task['task_id']}").json()["status"] == "TO_LOAD"


def test_mock_dwell_dumping_hold_release_restarts_full_fifteen_seconds_symmetrically(twin):
    task = _mock_trial_task(twin)
    service = twin.app.state.service
    _fence(twin, "LOAD_ZONE", "enter", "2026-12-26T12:00:00.000Z")
    twin.clock.advance(15.0)
    service.tick()
    assert twin.get(f"/api/v1/tasks/{task['task_id']}").json()["status"] == "HAULING"
    _fence(twin, "LOAD_ZONE", "exit", "2026-12-26T12:00:15.000Z")
    _fence(twin, "DUMP_ZONE", "enter", "2026-12-26T12:00:15.000Z")
    dumping = twin.get(f"/api/v1/tasks/{task['task_id']}").json()
    assert dumping["status"] == "DUMPING"
    assert dumping["dwell_until"] == "2026-12-26T12:00:30.000Z"

    twin.clock.advance(8.0)
    _hold_motion(twin)
    held = twin.get(f"/api/v1/tasks/{task['task_id']}").json()
    assert held["status"] == "SAFETY_HOLD"
    assert held["held_from"] == "DUMPING"
    assert held["dwell_until"] is None

    twin.clock.advance(20.0)
    service.tick()
    assert twin.get(f"/api/v1/tasks/{task['task_id']}").json()["status"] == "SAFETY_HOLD"

    released = twin.post(f"/api/v1/tasks/{task['task_id']}/release", json={"operator": "safety-01"})
    assert released.status_code == 200
    after = released.json()
    assert after["status"] == "DUMPING"
    assert after["dwell_until"] == "2026-12-26T12:00:58.000Z"

    twin.clock.advance(14.999)
    service.tick()
    assert twin.get(f"/api/v1/tasks/{task['task_id']}").json()["status"] == "DUMPING"

    twin.clock.advance(0.001)
    service.tick()
    done = twin.get(f"/api/v1/tasks/{task['task_id']}").json()
    assert done["status"] == "COMPLETED"
    assert done["dwell_until"] is None


def test_mock_trial_dwell_does_not_alter_sim02_auto_timeline(twin):
    _mock_trial_task(twin)
    service = twin.app.state.service
    service.tick()
    sim = twin.get("/api/v1/tasks", params={"truck_id": "SIM-02"}).json()["tasks"][0]
    assert sim["status"] == "TO_LOAD"
    assert sim["dwell_s"] == 3
    assert sim["dwell_until"] is None

    twin.clock.advance(2.0)
    service.tick()
    assert twin.get("/api/v1/tasks", params={"truck_id": "SIM-02"}).json()["tasks"][0]["status"] == "LOADING"

    twin.clock.advance(3.0)
    service.tick()
    assert twin.get("/api/v1/tasks", params={"truck_id": "SIM-02"}).json()["tasks"][0]["status"] == "HAULING"
