from datetime import timedelta

import pytest

from twin_server.backend import CommandOutcome, TelemetrySnapshot


def _proxy(twin, **overrides):
    payload = {
        "truck_id": "DEMO-01",
        "service_id": "SmartCockpit",
        "command_name": "VehicleMotion",
        "paras": {"throttle": 40, "steer": 0, "duration_ms": 300},
    }
    payload.update(overrides)
    return twin.post("/api/v1/control-proxy", json=payload)


def test_control_proxy_mock_applies_motion_and_echoes_paras(twin):
    assert _proxy(twin, command_name="CarEnable", paras={"armed": True}).status_code == 200

    response = _proxy(twin)
    assert response.status_code == 200
    body = response.json()
    assert body["command_id"] is None
    assert body["service_id"] == "SmartCockpit"
    assert body["command_name"] == "VehicleMotion"
    assert body["paras"] == {"throttle": 40, "steer": 0, "duration_ms": 300}
    assert body["result_code"] == 0
    assert body["response_paras"] == {"throttle": 40, "steer": 0, "duration_ms": 300}
    assert body["completed_at"].endswith("Z")
    assert body["execution"]["delivery_status"] == "accepted"
    assert body["execution"]["readback_status"] == "simulated"
    assert body["execution"]["physical_status"] == "simulated"
    assert body["execution"]["telemetry"]["MotorArmed"] is True

    demo = twin.get("/api/v1/fleet").json()["trucks"][0]
    assert demo["telemetry"]["SpeedPct"] == 40
    assert demo["telemetry"]["MotorArmed"] is True


def test_buzzer_control_is_idempotent_and_preserves_actuator_and_alarm_state(twin):
    def telemetry():
        return twin.get("/api/v1/fleet").json()["trucks"][0]["telemetry"]

    assert _proxy(twin, command_name="ActuatorAction", paras={"mode": "LOAD", "alarm": False}).status_code == 200
    before = telemetry()
    for enabled in (True, True, False):
        result = _proxy(twin, command_name="BuzzerControl", paras={"enabled": enabled})
        assert result.status_code == 200
        response = result.json()
        assert response["response_paras"] == {"enabled": enabled}
        assert response["execution"]["readback_status"] == "simulated"
        assert response["execution"]["telemetry"] == telemetry()
        assert telemetry() == {**before, "BuzzerEnabled": enabled, "BuzzerActive": enabled}

    assert _proxy(twin, command_name="ActuatorAction", paras={"mode": "ALARM", "alarm": True}).status_code == 200
    assert _proxy(twin, command_name="BuzzerControl", paras={"enabled": True}).status_code == 200
    alarm = telemetry()
    assert alarm["SafetyHold"] and alarm["BuzzerAlarmActive"]
    assert _proxy(twin, command_name="BuzzerControl", paras={"enabled": False}).status_code == 200
    muted = telemetry()
    assert muted == {**alarm, "BuzzerEnabled": False, "BuzzerActive": False}
    assert muted["SafetyHold"] and muted["ActuatorMode"] == "ALARM" and muted["BuzzerAlarmActive"]
    assert _proxy(twin, command_name="ActuatorAction", paras={"mode": "IDLE", "alarm": False}).status_code == 200
    cleared = telemetry()
    assert not cleared["BuzzerActive"]
    assert not cleared["BuzzerAlarmActive"]
    assert not cleared["SafetyHold"]
    assert cleared["ActuatorMode"] == "IDLE"


@pytest.mark.parametrize(
    ("command_name", "paras", "values", "source", "delay_ms", "expected"),
    [
        (
            "VehicleMotion", {"throttle": 40, "steer": 0, "duration_ms": 300},
            {"SpeedPct": 0, "MotorArmed": False, "SafetyHold": True}, "iotda_shadow", 100, "mismatch",
        ),
        (
            "VehicleMotion", {"throttle": 40, "steer": 0, "duration_ms": 300},
            {"SpeedPct": 20, "MotorArmed": True, "SafetyHold": False}, "iotda_shadow", 100, "confirmed",
        ),
        (
            "VehicleMotion", {"throttle": 40, "steer": 0, "duration_ms": 300},
            {"SpeedPct": 0, "MotorArmed": True, "SafetyHold": False}, "iotda_shadow", 1000, "motion_not_observed",
        ),
        (
            "VehicleMotion", {"throttle": 40, "steer": 0, "duration_ms": 300},
            {"SpeedPct": -20, "MotorArmed": True, "SafetyHold": False}, "iotda_shadow", 100, "mismatch",
        ),
        (
            "VehicleMotion", {"throttle": 40, "steer": 0, "duration_ms": 300},
            {"SpeedPct": 40, "MotorArmed": True, "SafetyHold": False}, "iotda_shadow", 0, "pending",
        ),
        (
            "VehicleMotion", {"throttle": 0, "steer": 0, "duration_ms": 100},
            {"SpeedPct": 0, "MotorArmed": True, "SafetyHold": False}, "iotda_shadow", 100, "confirmed",
        ),
        (
            "CarEnable", {"armed": False},
            {"SpeedPct": 40, "MotorArmed": False, "SafetyHold": False}, "iotda_shadow", 100, "mismatch",
        ),
        (
            "CarEnable", {"armed": True},
            {"MotorArmed": True, "SafetyHold": False}, "iotda_shadow", 100, "pending",
        ),
        (
            "CarEnable", {"armed": True},
            {"SpeedPct": 0, "MotorArmed": True, "SafetyHold": False}, "sim", 100, "simulated",
        ),
        ("BuzzerControl", {"enabled": False},
         {"BuzzerEnabled": False, "BuzzerActive": True, "BuzzerAlarmActive": True, "SafetyHold": True}, "iotda_shadow", 100, "mismatch"),
        ("BuzzerControl", {"enabled": False},
         {"BuzzerEnabled": False, "BuzzerActive": False, "BuzzerAlarmActive": True, "SafetyHold": True}, "iotda_shadow", 100, "confirmed"),
        ("BuzzerControl", {"enabled": False}, {"BuzzerEnabled": True}, "iotda_shadow", 100, "mismatch"),
        ("BuzzerControl", {"enabled": False}, {"BuzzerActive": False}, "iotda_shadow", 100, "pending"),
    ],
)
def test_readback_checks_freshness_source_and_values(
    twin, monkeypatch, command_name, paras, values, source, delay_ms, expected
):
    service = twin.app.state.service
    completed_at = twin.clock.now()
    reported_at = completed_at + timedelta(milliseconds=delay_ms)
    outcome = CommandOutcome(status="confirmed", result_code=0, completed_at=completed_at)
    snapshot = TelemetrySnapshot(
        values=values, source=source, observed_at=reported_at, reported_at=reported_at, online=True,
    )
    monkeypatch.setattr(service.backend, "mode", "live")
    monkeypatch.setattr(service, "control_proxy", lambda *args: (outcome, completed_at, snapshot))

    response = _proxy(twin, command_name=command_name, paras=paras)
    assert response.status_code == 200
    execution = response.json()["execution"]
    assert execution["delivery_status"] == "accepted"
    assert execution["readback_status"] == expected
    assert execution["physical_status"] == ("simulated" if source == "sim" else "unverified")


def test_vehicle_motion_rejected_when_locked_returns_409_vehicle_rejected(twin):
    response = _proxy(twin)

    assert response.status_code == 409
    body = response.json()
    assert body["error"]["code"] == "VEHICLE_REJECTED"
    assert body["error"]["details"]["command_name"] == "VehicleMotion"
    assert body["error"]["details"]["result_code"] == 2


def test_invalid_command_parameters_return_validation_error(twin):
    cases = [
        {"command_name": "VehicleMotion", "paras": {"throttle": 150, "steer": 0, "duration_ms": 300}},
        {"command_name": "AmbientStrip", "paras": {"on": "true"}},
        {"command_name": "ActuatorAction", "paras": {"mode": "STOP", "alarm": True}},
        {"command_name": "EdgePolicy", "paras": {"auto_headlight": True, "auto_fan": True, "speed_limit_pct": 10}},
        {"command_name": "CarEnable", "paras": {"armed": 1}},
        {"command_name": "CarEnable", "paras": {"armed": True, "extra": 1}},
        {"command_name": "BuzzerControl", "paras": {"enabled": 1}},
        {"command_name": "BuzzerControl", "paras": {"enabled": True, "alarm": False}},
        {"command_name": "BuzzerControl", "paras": {}},
        {"service_id": "Other", "command_name": "CarEnable", "paras": {"armed": True}},
    ]
    for override in cases:
        response = _proxy(twin, **override)
        assert response.status_code == 400, override
        assert response.json()["error"]["code"] == "VALIDATION_ERROR"


def test_emergency_stop_via_control_proxy_puts_running_task_into_safety_hold(twin):
    created = twin.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "HAUL"})
    task_id = created.json()["task_id"]
    assert twin.post("/api/v1/control-proxy", json={
        "truck_id": "DEMO-01", "service_id": "SmartCockpit",
        "command_name": "CarEnable", "paras": {"armed": True},
    }).status_code == 200

    stopped = _proxy(twin, command_name="CarEnable", paras={"armed": False})
    assert stopped.status_code == 200
    assert stopped.json()["result_code"] == 0

    task = twin.get(f"/api/v1/tasks/{task_id}").json()
    assert task["status"] == "SAFETY_HOLD"
    assert task["held_from"] == "TO_LOAD"
    assert task["history"][-1]["status"] == "SAFETY_HOLD"
    assert task["history"][-1]["event"] == "CarEnable armed=false"

    fleet = twin.get("/api/v1/fleet").json()
    demo = fleet["trucks"][0]
    assert demo["telemetry"]["MotorArmed"] is False
    assert demo["telemetry"]["SafetyHold"] is True

    # SafetyHold 期间再解锁被车端拒绝
    retry = _proxy(twin, command_name="CarEnable", paras={"armed": True})
    assert retry.status_code == 409
    assert retry.json()["error"]["details"]["result_code"] == 2


def test_control_proxy_edge_policy_is_stored_on_truck(twin):
    response = _proxy(twin, command_name="EdgePolicy", paras={
        "auto_headlight": False, "auto_fan": True, "speed_limit_pct": 100,
    })
    assert response.status_code == 200
    fleet = twin.get("/api/v1/fleet").json()
    assert fleet["trucks"][0]["policy"] == {
        "auto_headlight": False, "auto_fan": True, "speed_limit_pct": 100,
    }
