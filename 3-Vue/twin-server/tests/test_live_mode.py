"""契约 2.10、6.3、6.9、6.14、11：live 模式经官方 SDK 接口查询影子与下发命令，上游错误映射为结构化包络。

测试注入 fake IoTDA 客户端（与官方 huaweicloudsdkiotda.v5.IoTDAClient 同形），不访问真实华为云。
"""

import json
from decimal import Decimal

import pytest
from fastapi.testclient import TestClient

from conftest import FakeClock
from twin_server.config import parse_config


def _make_client(handler):
    class FakeIotdaClient:
        def __init__(self):
            self.calls = []

        def show_device_shadow(self, request):
            self.calls.append(("ShowDeviceShadow", request))
            return handler("ShowDeviceShadow", request)

        def create_command(self, request):
            self.calls.append(("CreateCommand", request))
            return handler("CreateCommand", request)

    return FakeIotdaClient()


def _live_config(**overrides):
    data = {
        "mode": "live",
        "iotda": {
            "region": "cn-north-4",
            "project_id": "project-test",
            "device_id": "1a2b3c4d5e_truck-02-board-01",
            "ak": "ak-test",
            "sk": "sk-test",
            "security_token": "token-test",
            "instance_id": "inst-test",
        },
    }
    data["iotda"].update(overrides)
    return parse_config(data)


def _shadow_response(properties=None, event_time="20261226T120000Z", version=3):
    from huaweicloudsdkiotda.v5 import DeviceShadowData, DeviceShadowProperties, ShowDeviceShadowResponse

    props = properties if properties is not None else {
        "Temp": 23.4,
        "Humi": 56,
        "LightPct": 18,
        "AmbientOn": True,
        "MotorArmed": True,
        "SpeedPct": 40,
        "FanPct": 0,
        "ActuatorMode": "LOAD",
        "SafetyHold": False,
        "LampMask": 21,
    }
    reported = DeviceShadowProperties(properties=props, event_time=event_time)
    return ShowDeviceShadowResponse(
        device_id="1a2b3c4d5e_truck-02-board-01",
        shadow=[DeviceShadowData(service_id="SmartCockpit", reported=reported, version=version)],
    )


def _command_response(command_id="cmd-1", result_code=0, paras=None, error_code=None):
    from huaweicloudsdkiotda.v5 import CreateCommandResponse

    response = {"result_code": result_code}
    if paras is not None:
        response["paras"] = paras
    return CreateCommandResponse(
        command_id=command_id,
        response=response if error_code is None else None,
        error_code=error_code,
    )


def _sdk_error(status_code, error_code="APIGW.0301"):
    from huaweicloudsdkcore.exceptions.exceptions import SdkError, ServiceResponseException

    return ServiceResponseException(
        status_code,
        SdkError(request_id="req-1", error_code=error_code, error_msg="upstream denied"),
    )


@pytest.fixture
def live_factory():
    def build(handler, config=None):
        from twin_server.app import create_app

        clock = FakeClock()
        client = _make_client(handler)
        app = create_app(
            clock=clock,
            config=config or _live_config(),
            iotda_client=client,
            tick_interval=3600.0,
            broadcast_interval=3600.0,
        )
        return TestClient(app), clock, client

    return build


@pytest.mark.parametrize("route, payload", [
    ("geofence-events", {"zone": "RAMP_ZONE", "event": "enter", "at": "2026-12-26T12:00:00Z"}),
    ("events", {"event_type": "NO_HELMET", "severity": "CRITICAL"}),
])
def test_mock_events_are_rejected_by_live_before_processing(live_factory, route, payload):
    client, _, iotda = live_factory(lambda op, req: _shadow_response())
    response = client.post(
        f"/api/v1/trucks/DEMO-01/{route}",
        json=payload,
        headers={"X-SmartMine-Expected-Mode": "mock"},
    )
    assert response.status_code == 409
    assert response.json()["error"]["code"] == "CONFLICT"
    assert response.json()["error"]["details"] == {"expected_mode": "mock", "actual_mode": "live"}
    assert iotda.calls == []
    service = client.app.state.service
    assert not service.trucks["DEMO-01"].zones
    assert service.list_events("DEMO-01", 10)["events"] == []


def test_live_health_reports_live_and_configured(live_factory):
    client, _, _ = live_factory(lambda op, req: _shadow_response())
    with client:
        body = client.get("/api/v1/health").json()
    assert body["mode"] == "live"
    assert body["iotda_configured"] is True
    assert body["status"] == "ok"


def test_live_fleet_reads_shadow_via_sdk_and_reports_iotda_source(live_factory):
    client, clock, fake = live_factory(lambda op, req: _shadow_response(event_time="20261226T115900Z"))
    with client:
        response = client.get("/api/v1/fleet")
    assert response.status_code == 200
    body = response.json()
    assert body["mode"] == "live"
    demo = body["trucks"][0]
    assert demo["truck_id"] == "DEMO-01"
    assert demo["kind"] == "real"
    assert demo["device_id"] == "1a2b3c4d5e_truck-02-board-01"
    assert demo["online"] is True
    assert demo["telemetry"] == {
        "Temp": 23.4,
        "Humi": 56,
        "LightPct": 18,
        "AmbientOn": True,
        "MotorArmed": True,
        "SpeedPct": 40,
        "FanPct": 0,
        "ActuatorMode": "LOAD",
        "SafetyHold": False,
        "LampMask": 21,
    }
    source = demo["telemetry_source"]
    assert source["kind"] == "iotda_shadow"
    assert source["observed_at"] == "2026-12-26T12:00:00.000Z"
    assert source["reported_at"] == "2026-12-26T11:59:00.000Z"
    assert source["age_ms"] == 60000

    # 确认官方 SDK 请求对象字段
    op, request = fake.calls[-1]
    assert op == "ShowDeviceShadow"
    assert request.device_id == "1a2b3c4d5e_truck-02-board-01"
    assert request.instance_id == "inst-test"

    # SIM-02 保持本地仿真
    sim = body["trucks"][1]
    assert sim["kind"] == "sim"
    assert sim["telemetry_source"]["kind"] == "sim"


def test_live_shadow_tolerates_string_values_from_platform(live_factory):
    props = {
        "Temp": "23.4",
        "Humi": "56",
        "LightPct": "62",
        "AmbientOn": "true",
        "MotorArmed": "false",
        "SpeedPct": "0",
        "FanPct": "0",
        "ActuatorMode": "IDLE",
        "SafetyHold": "false",
        "LampMask": "2",
    }
    client, _, _ = live_factory(lambda op, req: _shadow_response(properties=props))
    with client:
        demo = client.get("/api/v1/fleet").json()["trucks"][0]
    assert demo["telemetry"]["Temp"] == 23.4
    assert demo["telemetry"]["Humi"] == 56
    assert demo["telemetry"]["AmbientOn"] is True
    assert demo["telemetry"]["MotorArmed"] is False
    assert demo["telemetry"]["LampMask"] == 2


def test_parse_property_normalizes_decimal_without_changing_other_types():
    from twin_server.live import _parse_property

    assert _parse_property(Decimal("23.4")) == 23.4
    assert type(_parse_property(Decimal("23.4"))) is float
    assert _parse_property(Decimal("56")) == 56
    assert type(_parse_property(Decimal("56"))) is int
    assert _parse_property(Decimal("-0.5")) == -0.5
    assert _parse_property(Decimal("56.0")) == 56
    assert _parse_property("23.4") == 23.4
    assert _parse_property("56") == 56
    assert _parse_property("true") is True
    assert _parse_property(True) is True
    assert _parse_property(None) is None


def test_live_decimal_shadow_values_are_json_native_and_websocket_hello_works(live_factory):
    props = {
        "Temp": Decimal("23.4"),
        "Humi": Decimal("56"),
        "LightPct": Decimal("62"),
        "AmbientOn": True,
        "MotorArmed": True,
        "SpeedPct": Decimal("40"),
        "FanPct": Decimal("0"),
        "ActuatorMode": "LOAD",
        "SafetyHold": False,
        "LampMask": Decimal("21"),
    }
    client, _, _ = live_factory(lambda op, req: _shadow_response(properties=props))
    with client:
        fleet = client.get("/api/v1/fleet")
        assert fleet.status_code == 200
        telemetry = fleet.json()["trucks"][0]["telemetry"]
        assert telemetry["Temp"] == 23.4
        assert type(telemetry["Temp"]) is float
        assert telemetry["Humi"] == 56
        assert type(telemetry["Humi"]) is int
        assert telemetry["LightPct"] == 62
        assert telemetry["SpeedPct"] == 40
        assert telemetry["LampMask"] == 21

        service = client.app.state.service
        queue, hello = service.subscribe()
        try:
            # This is the JSON payload the WebSocket endpoint sends. It used to
            # raise TypeError: Object of type Decimal is not JSON serializable.
            json.dumps(hello, allow_nan=False)
        finally:
            service.hub.unsubscribe(queue)
        raw = hello["data"]["trucks"][0]["telemetry"]
        assert raw["Temp"] == 23.4 and type(raw["Temp"]) is float
        assert raw["Humi"] == 56 and type(raw["Humi"]) is int

        with client.websocket_connect("/api/v1/ws") as ws:
            ws_hello = ws.receive_json()
        assert ws_hello["type"] == "hello"
        assert ws_hello["data"]["trucks"][0]["telemetry"]["Temp"] == 23.4
        assert ws_hello["data"]["trucks"][0]["telemetry"]["Humi"] == 56


@pytest.mark.parametrize(
    "result_code, error_code, expected_status, expected_code",
    [
        (0, None, 502, "IOTDA_ERROR"),  # 接到同步响应，但没有设备回显
        (2, None, 409, "VEHICLE_REJECTED"),
        (0, "IOTDA.014016", 503, "VEHICLE_OFFLINE"),
        (0, "IOTDA.014111", 504, "IOTDA_TIMEOUT"),
    ],
)
def test_live_release_failure_retains_hold_without_ws_recovery(
    live_factory, result_code, error_code, expected_status, expected_code
):
    def handler(operation, request):
        if operation == "ShowDeviceShadow":
            return _shadow_response()
        if request.body.paras == {"mode": "IDLE", "alarm": False}:
            return _command_response(result_code=result_code, error_code=error_code)
        return _command_response(paras=request.body.paras)

    client, _, fake = live_factory(handler)
    with client, client.websocket_connect("/api/v1/ws") as ws:
        assert ws.receive_json()["type"] == "hello"
        task = client.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "HAUL"}).json()
        task_url = f"/api/v1/tasks/{task['task_id']}"
        assert ws.receive_json()["data"]["task"]["status"] == "TO_LOAD"
        assert client.post("/api/v1/control-proxy", json={
            "truck_id": "DEMO-01", "service_id": "SmartCockpit",
            "command_name": "CarEnable", "paras": {"armed": False},
        }).status_code == 200
        held = ws.receive_json()["data"]["task"]
        assert held["status"] == "SAFETY_HOLD"

        release = client.post(f"{task_url}/release", json={})
        assert release.status_code == expected_status
        assert release.json()["error"]["code"] == expected_code
        assert client.get(task_url).json() == held
        assert client.post("/api/v1/trucks/DEMO-01/camera-links", json={
            "cab_frame_id": "cab-1", "road_frame_id": "road-1", "captured_at": task["created_at"],
        }).status_code == 200
        assert ws.receive_json()["type"] == "camera.link"

    assert [(request.body.command_name, request.body.paras) for name, request in fake.calls
            if name == "CreateCommand"] == [
        ("CarEnable", {"armed": False}),
        ("ActuatorAction", {"mode": "ALARM", "alarm": True}),
        ("ActuatorAction", {"mode": "IDLE", "alarm": False}),
    ]


def test_release_requires_effective_ramp_policy_before_clearing_and_can_retry(live_factory):
    fail_policy = True

    def handler(operation, request):
        if operation == "ShowDeviceShadow":
            return _shadow_response()
        if request.body.command_name == "EdgePolicy" and fail_policy:
            return _command_response(result_code=2)
        return _command_response(paras=request.body.paras)

    client, _, fake = live_factory(handler)
    with client, client.websocket_connect("/api/v1/ws") as ws:
        assert ws.receive_json()["type"] == "hello"
        task = client.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "HAUL"}).json()
        assert ws.receive_json()["data"]["task"]["status"] == "TO_LOAD"
        assert client.post("/api/v1/control-proxy", json={
            "truck_id": "DEMO-01", "service_id": "SmartCockpit",
            "command_name": "CarEnable", "paras": {"armed": False},
        }).status_code == 200
        held = ws.receive_json()["data"]["task"]
        assert client.post("/api/v1/trucks/DEMO-01/geofence-events", json={
            "zone": "RAMP_ZONE", "event": "enter", "at": task["created_at"],
        }).json()["commands"] == []
        task_url = f"/api/v1/tasks/{task['task_id']}"
        assert client.post(f"{task_url}/release", json={}).json()["error"]["code"] == "VEHICLE_REJECTED"
        assert client.get(task_url).json() == held
        assert [req.body.command_name for op, req in fake.calls if op == "CreateCommand"] == [
            "CarEnable", "ActuatorAction", "EdgePolicy",
        ]
        assert client.get("/api/v1/fleet").json()["trucks"][0]["policy"]["speed_limit_pct"] == 100

        fail_policy = False
        assert client.post(f"{task_url}/release", json={}).status_code == 200
        assert ws.receive_json()["data"]["task"]["status"] == "TO_LOAD"
        sent = [req.body for op, req in fake.calls if op == "CreateCommand"]
        assert [(body.command_name, body.paras) for body in sent[-2:]] == [
            ("EdgePolicy", {"auto_headlight": True, "auto_fan": True, "speed_limit_pct": 40}),
            ("ActuatorAction", {"mode": "IDLE", "alarm": False}),
        ]


@pytest.mark.parametrize(("command_name", "paras"), [
    ("VehicleMotion", {"throttle": 40, "steer": 0, "duration_ms": 300}),
    ("BuzzerControl", {"enabled": True}),
    ("BuzzerControl", {"enabled": False}),
])
def test_live_control_proxy_sends_command_and_reports_confirmed(live_factory, command_name, paras):

    def handler(operation, request):
        if operation == "CreateCommand":
            return _command_response(paras=request.body.paras)
        return _shadow_response()

    client, _, fake = live_factory(handler)
    with client:
        response = client.post(
            "/api/v1/control-proxy",
            json={
                "truck_id": "DEMO-01",
                "service_id": "SmartCockpit",
                "command_name": command_name,
                "paras": paras,
            },
        )
    assert response.status_code == 200
    body = response.json()
    assert body["command_id"] == "cmd-1"
    assert body["service_id"] == "SmartCockpit"
    assert body["command_name"] == command_name
    assert body["paras"] == paras
    assert body["result_code"] == 0
    assert body["response_paras"] == paras
    assert body["completed_at"].endswith("Z")
    assert body["execution"]["readback_status"] == "pending"
    assert "BuzzerEnabled" not in body["execution"]["telemetry"]

    op, command = fake.calls[-1]
    assert op == "CreateCommand"
    assert command.device_id == "1a2b3c4d5e_truck-02-board-01"
    assert command.instance_id == "inst-test"
    assert command.body.service_id == "SmartCockpit"
    assert command.body.command_name == command_name
    assert command.body.paras == paras


@pytest.mark.parametrize(
    "result_code, echo, cause",
    [
        (False, {"on": True}, "invalid_result_code"),
        (0, {"on": 1}, "paras_mismatch"),
        (0, {"on": True, "extra": False}, "paras_mismatch"),
    ],
)
def test_live_control_proxy_does_not_confirm_malformed_receipt(live_factory, result_code, echo, cause):
    client, _, _ = live_factory(lambda op, req: _command_response(result_code=result_code, paras=echo))
    with client:
        response = client.post(
            "/api/v1/control-proxy",
            json={
                "truck_id": "DEMO-01",
                "service_id": "SmartCockpit",
                "command_name": "AmbientStrip",
                "paras": {"on": True},
            },
        )
    assert response.status_code == 502
    error = response.json()["error"]
    assert error["code"] == "IOTDA_ERROR"
    assert error["details"]["cause"] == cause


def test_live_motion_ack_does_not_replace_reported_speed_with_requested_throttle():
    from twin_server.live import LiveBackend

    def handler(operation, request):
        if operation == "CreateCommand":
            return _command_response(paras=request.body.paras)
        return _shadow_response()

    backend = LiveBackend(_live_config().iotda, _make_client(handler))
    now = FakeClock().now()
    backend.refresh("DEMO-01", now)
    outcome = backend.send_command(
        "DEMO-01", "VehicleMotion", {"throttle": 60, "steer": 0, "duration_ms": 500}, now
    )

    assert outcome.status == "confirmed"
    assert backend.read_telemetry("DEMO-01", now).values["SpeedPct"] == 40


@pytest.mark.parametrize(
    "status,code,http,error_code",
    [
        (401, "APIGW.0301", 401, "UNAUTHORIZED"),
        (403, "APIGW.0302", 403, "FORBIDDEN"),
        (404, "IOTDA.000002", 404, "NOT_FOUND"),
        (500, "IOTDA.000001", 502, "IOTDA_ERROR"),
    ],
)
def test_live_upstream_http_errors_map_to_error_envelope(live_factory, status, code, http, error_code):
    def handler(operation, request):
        raise _sdk_error(status, code)

    client, _, _ = live_factory(handler)
    with client:
        response = client.post(
            "/api/v1/control-proxy",
            json={
                "truck_id": "DEMO-01",
                "service_id": "SmartCockpit",
                "command_name": "CarEnable",
                "paras": {"armed": True},
            },
        )
    assert response.status_code == http
    body = response.json()
    assert body["error"]["code"] == error_code
    assert body["error"]["details"]["http_status"] == status
    assert body["error"]["details"]["operation"] == "CreateCommand"
    assert "message" in body["error"]


def test_live_shadow_401_and_connection_failure_on_fleet(live_factory):
    client, _, _ = live_factory(lambda op, req: (_ for _ in ()).throw(_sdk_error(401)))
    with client:
        response = client.get("/api/v1/fleet")
    assert response.status_code == 401
    assert response.json()["error"]["code"] == "UNAUTHORIZED"

    from huaweicloudsdkcore.exceptions.exceptions import ConnectionException

    client, _, _ = live_factory(
        lambda op, req: (_ for _ in ()).throw(ConnectionException("Connection refused"))
    )
    with client:
        response = client.get("/api/v1/fleet")
    assert response.status_code == 502
    body = response.json()["error"]
    assert body["code"] == "IOTDA_ERROR"
    assert body["details"]["operation"] == "ShowDeviceShadow"
    assert body["details"]["cause"] == "ConnectionException"


def test_live_device_offline_and_timeout_codes_map_to_503_and_504(live_factory):
    def offline(operation, request):
        return _command_response(error_code="IOTDA.014016")

    client, _, _ = live_factory(offline)
    with client:
        response = client.post(
            "/api/v1/control-proxy",
            json={
                "truck_id": "DEMO-01",
                "service_id": "SmartCockpit",
                "command_name": "CarEnable",
                "paras": {"armed": True},
            },
        )
    assert response.status_code == 503
    body = response.json()["error"]
    assert body["code"] == "VEHICLE_OFFLINE"
    assert body["details"] == {
        "truck_id": "DEMO-01",
        "device_id": "1a2b3c4d5e_truck-02-board-01",
        "iotda_error_code": "IOTDA.014016",
    }

    def no_subscription(operation, request):
        return _command_response(error_code="IOTDA.014112")

    client, _, _ = live_factory(no_subscription)
    with client:
        response = client.post(
            "/api/v1/control-proxy",
            json={
                "truck_id": "DEMO-01",
                "service_id": "SmartCockpit",
                "command_name": "CarEnable",
                "paras": {"armed": True},
            },
        )
    assert response.status_code == 503
    assert response.json()["error"]["code"] == "VEHICLE_OFFLINE"

    def timed_out(operation, request):
        return _command_response(error_code="IOTDA.014111")

    client, _, _ = live_factory(timed_out)
    with client:
        response = client.post(
            "/api/v1/control-proxy",
            json={
                "truck_id": "DEMO-01",
                "service_id": "SmartCockpit",
                "command_name": "VehicleMotion",
                "paras": {"throttle": 10, "steer": 0, "duration_ms": 200},
            },
        )
    assert response.status_code == 504
    body = response.json()["error"]
    assert body["code"] == "IOTDA_TIMEOUT"
    assert body["details"] == {
        "command_name": "VehicleMotion",
        "iotda_error_code": "IOTDA.014111",
    }


def test_live_vehicle_rejected_maps_to_409_with_result_code(live_factory):
    def handler(operation, request):
        return _command_response(result_code=2, paras=None)

    client, _, _ = live_factory(handler)
    with client:
        response = client.post(
            "/api/v1/control-proxy",
            json={
                "truck_id": "DEMO-01",
                "service_id": "SmartCockpit",
                "command_name": "VehicleMotion",
                "paras": {"throttle": 40, "steer": 0, "duration_ms": 300},
            },
        )
    assert response.status_code == 409
    body = response.json()["error"]
    assert body["code"] == "VEHICLE_REJECTED"
    assert body["details"] == {
        "command_name": "VehicleMotion",
        "result_code": 2,
        "response": None,
    }


def test_live_event_safety_hold_records_failed_commands_when_vehicle_offline(live_factory):
    def handler(operation, request):
        if operation == "CreateCommand":
            return _command_response(error_code="IOTDA.014016")
        return _shadow_response()

    client, _, _ = live_factory(handler)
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
        "occurred_at": "2026-12-26T12:00:00.500Z",
        "debounce": {"confirm_frames": 5, "cooldown_ms": 5000, "suppressed_count": 0},
    }
    with client:
        client.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "HAUL"})
        response = client.post("/api/v1/trucks/DEMO-01/events", json=event)
        task = client.get("/api/v1/tasks").json()["tasks"][0]
    assert response.status_code == 202
    body = response.json()
    assert body["task_status"] == "SAFETY_HOLD"
    assert task["status"] == "SAFETY_HOLD"
    assert body["commands"] == [
        {
            "command_name": "CarEnable",
            "paras": {"armed": False},
            "status": "failed",
            "error_code": "VEHICLE_OFFLINE",
        },
        {
            "command_name": "ActuatorAction",
            "paras": {"mode": "ALARM", "alarm": True},
            "status": "failed",
            "error_code": "VEHICLE_OFFLINE",
        },
    ]


def test_live_event_safety_hold_records_confirmed_commands(live_factory):
    def handler(operation, request):
        if operation == "CreateCommand":
            return _command_response(result_code=0, paras=request.body.paras)
        return _shadow_response()

    client, _, fake = live_factory(handler)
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
        "occurred_at": "2026-12-26T12:00:00.123Z",
        "debounce": {"confirm_frames": 3, "cooldown_ms": 3000, "suppressed_count": 2},
    }
    with client:
        response = client.post("/api/v1/trucks/DEMO-01/events", json=event)
    assert response.status_code == 202
    body = response.json()
    assert body["task_status"] is None
    assert body["commands"] == [
        {
            "command_name": "CarEnable",
            "paras": {"armed": False},
            "status": "confirmed",
            "result_code": 0,
        },
        {
            "command_name": "ActuatorAction",
            "paras": {"mode": "ALARM", "alarm": True},
            "status": "confirmed",
            "result_code": 0,
        },
    ]
    sent = [request.body.command_name for op, request in fake.calls if op == "CreateCommand"]
    assert sent == ["CarEnable", "ActuatorAction"]


def test_live_without_credentials_returns_401_envelope(live_factory):
    config = parse_config({"mode": "live", "iotda": {"region": "cn-north-4"}})
    client, _, _ = live_factory(lambda op, req: _shadow_response(), config=config)
    with client:
        health = client.get("/api/v1/health").json()
        assert health["mode"] == "live"
        assert health["iotda_configured"] is False
        response = client.get("/api/v1/fleet")
        assert response.status_code == 401
        body = response.json()["error"]
        assert body["code"] == "UNAUTHORIZED"
        assert body["details"]["operation"] == "ShowDeviceShadow"
        assert body["details"]["cause"] == "iotda_credentials_missing"


def test_unexpected_backend_failure_returns_500_internal_error_envelope():
    from twin_server.app import create_app

    class BrokenBackend:
        mode = "mock"
        iotda_configured = False

        def device_id_for(self, truck_id):
            return None

        def poll(self, now):
            raise RuntimeError("boom")

        def refresh(self, truck_id, now, *, allow_failure=False):
            raise RuntimeError("boom")

        def read_telemetry(self, truck_id, now):
            raise RuntimeError("boom")

        def send_command(self, truck_id, command_name, paras, now):
            raise RuntimeError("boom")

    app = create_app(
        clock=FakeClock(),
        backend=BrokenBackend(),
        tick_interval=3600.0,
        broadcast_interval=3600.0,
    )
    with TestClient(app, raise_server_exceptions=False) as client:
        response = client.get("/api/v1/fleet")
    assert response.status_code == 500
    body = response.json()["error"]
    assert body["code"] == "INTERNAL_ERROR"
    assert body["details"]["request_id"].startswith("req-")


def test_live_vehicle_rejected_with_result_code_one_maps_to_409(live_factory):
    def handler(operation, request):
        return _command_response(result_code=1, paras=None)

    client, _, _ = live_factory(handler)
    with client:
        response = client.post(
            "/api/v1/control-proxy",
            json={
                "truck_id": "DEMO-01",
                "service_id": "SmartCockpit",
                "command_name": "AmbientStrip",
                "paras": {"on": True},
            },
        )
    assert response.status_code == 409
    body = response.json()["error"]
    assert body["code"] == "VEHICLE_REJECTED"
    assert body["details"]["result_code"] == 1
    assert body["details"]["command_name"] == "AmbientStrip"


def test_live_event_records_rejected_commands_when_device_rejects(live_factory):
    def handler(operation, request):
        if operation == "CreateCommand":
            return _command_response(result_code=2, paras=None)
        return _shadow_response()

    client, _, _ = live_factory(handler)
    event = {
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
    with client:
        response = client.post("/api/v1/trucks/DEMO-01/events", json=event)
    assert response.status_code == 202
    body = response.json()
    assert body["commands"] == [
        {
            "command_name": "CarEnable",
            "paras": {"armed": False},
            "status": "rejected",
            "result_code": 2,
        },
        {
            "command_name": "ActuatorAction",
            "paras": {"mode": "ALARM", "alarm": True},
            "status": "rejected",
            "result_code": 2,
        },
    ]


def test_live_shadow_without_event_time_reports_null_reported_at(live_factory):
    client, _, _ = live_factory(lambda op, req: _shadow_response(event_time=None))
    with client:
        demo = client.get("/api/v1/fleet").json()["trucks"][0]
    assert demo["telemetry_source"] == {
        "kind": "iotda_shadow",
        "observed_at": "2026-12-26T12:00:00.000Z",
        "reported_at": None,
        "age_ms": 0,
    }


def test_live_duplicate_timed_shadow_cannot_undo_confirmed_stop_or_add_history(live_factory):
    shadow = _shadow_response()

    def handler(operation, request):
        if operation == "CreateCommand":
            return _command_response(paras=request.body.paras)
        return shadow

    client, clock, _ = live_factory(handler)
    with client:
        poll = client.app.state.service.poll_shadow
        fleet_url = "/api/v1/fleet"
        history_url = "/api/v1/trucks/DEMO-01/telemetry"
        poll()
        original = client.get(history_url).json()["samples"]
        assert original[0]["values"]["MotorArmed"] is True
        assert client.post("/api/v1/tasks", json={
            "truck_id": "DEMO-01", "task_type": "HAUL",
        }).status_code == 200
        clock.advance(1)
        assert client.post("/api/v1/control-proxy", json={
            "truck_id": "DEMO-01", "service_id": "SmartCockpit",
            "command_name": "CarEnable", "paras": {"armed": False},
        }).status_code == 200

        for stale_time, version in (("20261226T120000Z", 3), ("20261226T120000Z", 4),
                                    ("20261226T115959Z", 5)):
            shadow = _shadow_response(event_time=stale_time, version=version)
            clock.advance(1)
            poll()
            truck = client.get(fleet_url).json()["trucks"][0]
            assert truck["task"]["status"] == "SAFETY_HOLD"
            assert truck["telemetry"]["SafetyHold"] is True
            assert truck["telemetry"]["MotorArmed"] is False
            assert truck["telemetry"]["SpeedPct"] == 0
            assert truck["telemetry_source"]["observed_at"] == original[0]["ts"]
            assert client.get(history_url).json()["samples"] == original

        # 重启后的版本可以降低，但本轮需要一个可排序且更新的设备时间。
        shadow = _shadow_response(
            properties={"SafetyHold": False, "MotorArmed": False, "SpeedPct": 0, "ActuatorMode": "IDLE"},
            event_time="20261226T120005Z", version=0,
        )
        clock.advance(1)
        poll()
        truck = client.get(fleet_url).json()["trucks"][0]
        assert truck["telemetry"]["SafetyHold"] is False
        assert truck["task"]["status"] == "SAFETY_HOLD"  # 影子不会代替任务 release。
        samples = client.get(history_url).json()["samples"]
        assert [row["reported_at"] for row in samples] == [original[0]["reported_at"], "2026-12-26T12:00:05.000Z"]


def test_live_untimed_shadow_needs_evidence_before_replacing_confirmed_state(live_factory):
    moving = {"Temp": 23.4, "MotorArmed": True, "SafetyHold": False, "SpeedPct": 40, "ActuatorMode": "LOAD"}
    stopped = {**moving, "Temp": 24.0, "MotorArmed": False, "SafetyHold": True, "SpeedPct": 0, "ActuatorMode": "ALARM"}
    shadow = _shadow_response(properties=moving, event_time=None)

    def handler(operation, request):
        if operation == "CreateCommand":
            return _command_response(paras=request.body.paras)
        return shadow

    client, clock, _ = live_factory(handler)
    with client:
        poll = client.app.state.service.poll_shadow
        history_url = "/api/v1/trucks/DEMO-01/telemetry"
        poll()
        original = client.get(history_url).json()["samples"]
        assert len(original) == 1
        assert client.post("/api/v1/tasks", json={
            "truck_id": "DEMO-01", "task_type": "HAUL",
        }).status_code == 200
        assert client.post("/api/v1/control-proxy", json={
            "truck_id": "DEMO-01", "service_id": "SmartCockpit",
            "command_name": "CarEnable", "paras": {"armed": False},
        }).status_code == 200

        for props, version in ((moving, 3), (moving, 4), (stopped, None),
                               (stopped, 2), ({**moving, "Temp": 25}, 5), (stopped, 4)):
            shadow = _shadow_response(properties=props, event_time=None, version=version)
            clock.advance(1)
            poll()
            truck = client.get("/api/v1/fleet").json()["trucks"][0]
            assert truck["telemetry"]["SafetyHold"] is True
            assert truck["telemetry"]["MotorArmed"] is False
            assert truck["telemetry"]["SpeedPct"] == 0
            assert truck["telemetry_source"]["observed_at"] == original[0]["ts"]
            assert client.get(history_url).json()["samples"] == original

        shadow = _shadow_response(properties=stopped, event_time=None, version=6)
        clock.advance(1)
        poll()
        truck = client.get("/api/v1/fleet").json()["trucks"][0]
        assert truck["telemetry"] == stopped
        samples = client.get(history_url).json()["samples"]
        assert len(samples) == 2
        assert samples[-1]["ts"] == "2026-12-26T12:00:07.000Z"
        assert samples[-1]["reported_at"] is None
        assert samples[-1]["values"] == stopped

        # 即使已读到相符的无时间报告，后来的报告也不能退回到确认之前。
        shadow = _shadow_response(properties=moving, event_time=None, version=7)
        clock.advance(1)
        poll()
        assert client.get("/api/v1/fleet").json()["trucks"][0]["telemetry"] == stopped
        assert client.get(history_url).json()["samples"] == samples


def test_live_untimed_motion_speed_still_comes_from_shadow_after_confirmed_rearm(live_factory):
    shadow = _shadow_response(properties={"MotorArmed": False, "SpeedPct": 0}, event_time=None)

    def handler(operation, request):
        return _command_response(paras=request.body.paras) if operation == "CreateCommand" else shadow

    client, clock, _ = live_factory(handler)
    with client:
        fleet_url = "/api/v1/fleet"
        assert client.get(fleet_url).json()["trucks"][0]["telemetry"]["SpeedPct"] == 0
        for command, paras in (
            ("CarEnable", {"armed": False}),
            ("CarEnable", {"armed": True}),
            ("VehicleMotion", {"throttle": 40, "steer": 0, "duration_ms": 300}),
        ):
            assert client.post("/api/v1/control-proxy", json={
                "truck_id": "DEMO-01", "service_id": "SmartCockpit", "command_name": command, "paras": paras,
            }).status_code == 200
        assert client.get(fleet_url).json()["trucks"][0]["telemetry"]["SpeedPct"] == 0
        clock.advance(1)
        shadow = _shadow_response(properties={"MotorArmed": True, "SpeedPct": 25}, event_time=None, version=4)
        assert client.get(fleet_url).json()["trucks"][0]["telemetry"]["SpeedPct"] == 25


def test_live_observation_during_stop_command_does_not_replace_its_confirmation(live_factory):
    shadow = _shadow_response(event_time="20261226T115959Z")

    def handler(operation, request):
        if operation == "CreateCommand":
            clock.advance(2)
            return _command_response(paras=request.body.paras)
        return shadow

    client, clock, _ = live_factory(handler)
    with client:
        fleet_url = "/api/v1/fleet"
        assert client.get(fleet_url).json()["trucks"][0]["telemetry"]["MotorArmed"] is True
        stopped = client.post("/api/v1/control-proxy", json={
            "truck_id": "DEMO-01", "service_id": "SmartCockpit",
            "command_name": "CarEnable", "paras": {"armed": False},
        })
        assert stopped.status_code == 200
        # 晚于发命令时间，但早于设备确认；没有证据表明这已经反映急停。
        shadow = _shadow_response(event_time="20261226T120001Z", version=4)
        assert client.get(fleet_url).json()["trucks"][0]["telemetry"]["MotorArmed"] is False
        assert len(client.get("/api/v1/trucks/DEMO-01/telemetry").json()["samples"]) == 1


def test_live_fleet_refresh_does_not_consume_a_new_observation_without_recording_it(live_factory):
    client, clock, _ = live_factory(lambda op, req: _shadow_response())
    with client:
        assert client.get("/api/v1/fleet").status_code == 200
        clock.advance(1)
        client.app.state.service.poll_shadow()
        samples = client.get("/api/v1/trucks/DEMO-01/telemetry").json()["samples"]
        assert [sample["ts"] for sample in samples] == ["2026-12-26T12:00:00.000Z"]


def test_live_history_samples_missing_device_time_but_does_not_replay_failed_fetch(live_factory):
    fail = False

    def handler(operation, request):
        if fail:
            raise TimeoutError()
        return _shadow_response(event_time=None)

    client, clock, _ = live_factory(handler)
    with client:
        client.app.state.service.poll_shadow()
        history_url = "/api/v1/trucks/DEMO-01/telemetry"
        samples = client.get(history_url).json()["samples"]
        assert len(samples) == 1
        assert samples[0]["ts"] == "2026-12-26T12:00:00.000Z"
        assert samples[0]["reported_at"] is None
        assert samples[0]["source"] == "iotda_shadow"
        fail = True
        clock.advance(1)
        client.app.state.service.poll_shadow()
        assert client.get(history_url).json()["samples"] == samples


def test_slow_shadow_does_not_block_event_or_fleet_push_and_cannot_overwrite_hold():
    from concurrent.futures import ThreadPoolExecutor
    from threading import Event

    from twin_server.app import create_app

    entered, unblock = Event(), Event()
    block = False

    def handler(operation, request):
        if operation == "CreateCommand":
            return _command_response(paras=request.body.paras)
        if block:
            entered.set()
            assert unblock.wait(5)
        return _shadow_response()

    clock = FakeClock()
    app = create_app(clock=clock, config=_live_config(), iotda_client=_make_client(handler),
                     tick_interval=3600, broadcast_interval=0.05)
    with TestClient(app) as client, ThreadPoolExecutor() as workers:
        assert client.get("/api/v1/fleet").status_code == 200
        history_url = "/api/v1/trucks/DEMO-01/telemetry"
        original = client.get(history_url).json()["samples"]
        assert len(original) == 1
        task = client.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "HAUL"}).json()
        with client.websocket_connect("/api/v1/ws") as ws:
            assert ws.receive_json()["type"] == "hello"
            block = True
            clock.advance(1)
            pending = workers.submit(app.state.service.poll_shadow)
            try:
                assert entered.wait(2)
                event = {"event_id": "c0a71b5e-2d9f-4c36-a8e4-6b1f3d9e2c77", "truck_id": "DEMO-01",
                         "scenario": "DMS", "event_type": "DMS_DRIVER_ALERT", "severity": "CRITICAL",
                         "label": "Phone", "confidence": 0.91, "distance_m": None,
                         "bbox": [0.52, 0.40, 0.68, 0.66], "frame_source": "camera", "frame_id": "cab-000305",
                         "occurred_at": task["created_at"],
                         "debounce": {"confirm_frames": 4, "cooldown_ms": 8000, "suppressed_count": 1}}
                reported = workers.submit(client.post, "/api/v1/trucks/DEMO-01/events", json=event)
                assert reported.result(timeout=2).json()["task_status"] == "SAFETY_HOLD"
                def read_held_fleet():
                    for _ in range(30):
                        message = ws.receive_json()
                        if message["type"] == "fleet.update" and message["data"]["trucks"][0]["task"]["status"] == "SAFETY_HOLD":
                            return message["data"]["trucks"]
                    raise AssertionError("no held fleet published")

                trucks = read_held_fleet()
                assert trucks[0]["telemetry"]["SafetyHold"] is True
                assert trucks[1]["truck_id"] == "SIM-02"
            finally:
                unblock.set()
            pending.result(timeout=2)
            assert read_held_fleet()[0]["telemetry"]["SafetyHold"] is True
            assert client.get(history_url).json()["samples"] == original


def test_live_geofence_ramp_policy_sends_confirmed_edge_policy(live_factory):
    def handler(operation, request):
        if operation == "CreateCommand":
            return _command_response(result_code=0, paras=request.body.paras)
        return _shadow_response()

    client, _, fake = live_factory(handler)
    with client:
        response = client.post(
            "/api/v1/trucks/DEMO-01/geofence-events",
            json={"zone": "RAMP_ZONE", "event": "enter", "at": "2026-12-26T12:00:10.000Z"},
        )
    assert response.status_code == 200
    body = response.json()
    assert body["commands"] == [
        {
            "command_name": "EdgePolicy",
            "paras": {"auto_headlight": True, "auto_fan": True, "speed_limit_pct": 40},
            "status": "confirmed",
            "result_code": 0,
        }
    ]
    sent = [request for op, request in fake.calls if op == "CreateCommand"]
    assert sent[0].body.command_name == "EdgePolicy"
    assert sent[0].body.paras["speed_limit_pct"] == 40
