"""契约 10：/api/v1/ws 的 hello、fleet.update、task.update、alert、camera.link 与单调 seq。"""

import pytest
from fastapi.testclient import TestClient

from conftest import FakeClock


@pytest.fixture
def ws_twin():
    from twin_server.app import create_app

    clock = FakeClock()
    # 周期广播要够快，测试里才看得到 fleet.update
    app = create_app(clock=clock, tick_interval=3600.0, broadcast_interval=0.05)
    with TestClient(app) as client:
        yield client, clock, app


def _recv_type(ws, wanted, limit=40):
    for _ in range(limit):
        message = ws.receive_json()
        if message["type"] == wanted:
            return message
    raise AssertionError(f"did not receive {wanted}")


def test_hello_carries_mode_and_trucks_like_fleet(ws_twin):
    client, _, _ = ws_twin
    with client.websocket_connect("/api/v1/ws") as ws:
        hello = ws.receive_json()
    assert hello["type"] == "hello"
    assert hello["seq"] == 1
    assert hello["server_time"].endswith("Z")
    assert hello["data"]["mode"] == "mock"
    assert [truck["truck_id"] for truck in hello["data"]["trucks"]] == ["DEMO-01", "SIM-02"]
    assert set(hello["data"]["trucks"][0]["telemetry"]) == {
        "Temp", "Humi", "LightPct", "AmbientOn", "MotorArmed",
        "SpeedPct", "FanPct", "ActuatorMode", "SafetyHold", "LampMask",
        "BuzzerEnabled", "BuzzerActive", "BuzzerAlarmActive",
    }


def test_fleet_update_is_broadcast_periodically(ws_twin):
    client, _, _ = ws_twin
    with client.websocket_connect("/api/v1/ws") as ws:
        ws.receive_json()  # hello
        update = _recv_type(ws, "fleet.update")
    assert update["seq"] > 1
    assert "trucks" in update["data"]
    assert set(update["data"]) == {"trucks"}
    assert [truck["truck_id"] for truck in update["data"]["trucks"]] == ["DEMO-01", "SIM-02"]


def test_dispatch_and_geofence_emit_task_update_with_monotonic_seq(ws_twin):
    client, _, _ = ws_twin
    with client.websocket_connect("/api/v1/ws") as ws:
        ws.receive_json()
        created = client.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "HAUL"}).json()
        dispatched = _recv_type(ws, "task.update")
        assert dispatched["data"]["task"]["task_id"] == created["task_id"]
        assert dispatched["data"]["task"]["status"] == "TO_LOAD"

        client.post(
            "/api/v1/trucks/DEMO-01/geofence-events",
            json={"zone": "LOAD_ZONE", "event": "enter", "at": "2026-12-26T12:00:30.000Z"},
        )
        loading = _recv_type(ws, "task.update")
        assert loading["data"]["task"]["status"] == "LOADING"
        assert loading["seq"] > dispatched["seq"]


def test_task_update_carries_mock_dwell_deadline(ws_twin):
    client, _, _ = ws_twin
    with client.websocket_connect("/api/v1/ws") as ws:
        ws.receive_json()
        created = client.post(
            "/api/v1/tasks",
            json={"truck_id": "DEMO-01", "task_type": "HAUL", "mock_dwell_s": 15},
        ).json()
        dispatched = _recv_type(ws, "task.update")
        task = dispatched["data"]["task"]
        assert task["task_id"] == created["task_id"]
        assert task["dwell_s"] == 15
        assert task["dwell_until"] is None

        client.post(
            "/api/v1/trucks/DEMO-01/geofence-events",
            json={"zone": "LOAD_ZONE", "event": "enter", "at": "2026-12-26T12:00:00.000Z"},
        )
        loading = _recv_type(ws, "task.update")
        assert loading["data"]["task"]["status"] == "LOADING"
        assert loading["data"]["task"]["dwell_s"] == 15
        assert loading["data"]["task"]["dwell_until"] == "2026-12-26T12:00:15.000Z"


def test_detection_event_emits_alert_and_task_update(ws_twin):
    client, _, _ = ws_twin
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
        "occurred_at": "2026-12-26T12:03:10.123Z",
        "debounce": {"confirm_frames": 3, "cooldown_ms": 3000, "suppressed_count": 2},
    }
    seen = {}
    with client.websocket_connect("/api/v1/ws") as ws:
        ws.receive_json()
        client.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "HAUL"})
        _recv_type(ws, "task.update")
        client.post("/api/v1/trucks/DEMO-01/events", json=event)
        for _ in range(40):
            message = ws.receive_json()
            if message["type"] in ("alert", "task.update") and message["type"] not in seen:
                seen[message["type"]] = message
            if {"alert", "task.update"} <= set(seen):
                break

    alert = seen["alert"]
    task_update = seen["task.update"]
    assert alert["data"]["truck_id"] == "DEMO-01"
    assert alert["data"]["event"]["event_id"] == event["event_id"]
    assert alert["data"]["received_at"].endswith("Z")
    assert alert["data"]["task_status"] == "SAFETY_HOLD"
    assert [c["command_name"] for c in alert["data"]["commands"]] == ["CarEnable", "ActuatorAction"]
    assert task_update["data"]["task"]["status"] == "SAFETY_HOLD"
    assert alert["seq"] != task_update["seq"]


def test_camera_link_is_echoed_and_broadcast(ws_twin):
    client, _, _ = ws_twin
    payload = {
        "cab_frame_id": "cab-000173",
        "road_frame_id": "road-000173",
        "captured_at": "2026-12-26T12:03:10.000Z",
    }
    with client.websocket_connect("/api/v1/ws") as ws:
        ws.receive_json()
        response = client.post("/api/v1/trucks/DEMO-01/camera-links", json=payload)
        assert response.status_code == 200
        assert response.json() == {
            "status": "ACCEPTED",
            "truck_id": "DEMO-01",
            "cab_frame_id": "cab-000173",
            "road_frame_id": "road-000173",
            "captured_at": "2026-12-26T12:03:10.000Z",
        }
        link = _recv_type(ws, "camera.link")
    assert link["data"] == {
        "truck_id": "DEMO-01",
        "cab_frame_id": "cab-000173",
        "road_frame_id": "road-000173",
        "captured_at": "2026-12-26T12:03:10.000Z",
    }


def test_hub_enqueues_broadcasts_in_sequence_order_across_publishers():
    from concurrent.futures import ThreadPoolExecutor
    from threading import Event

    from twin_server.service import Hub

    entered, unblock, second_started, second_enqueued = (Event() for _ in range(4))

    class ControlledScheduler:
        def call_soon_threadsafe(self, callback, message):
            if message["type"] == "fleet.update":
                entered.set()
                assert unblock.wait(3)
            callback(message)
            if message["type"] == "task.update":
                second_enqueued.set()

    hub = Hub()
    hub.bind_loop(ControlledScheduler())
    now = FakeClock().now()
    queue, hello = hub.subscribe({"mode": "mock", "trucks": []}, now)

    def publish_task():
        second_started.set()
        hub.publish("task.update", {"task": {}}, now)

    with ThreadPoolExecutor(max_workers=2) as pool:
        fleet = pool.submit(hub.publish, "fleet.update", {"trucks": []}, now)
        try:
            assert entered.wait(2)
            task = pool.submit(publish_task)
            assert second_started.wait(2)
            second_enqueued.wait(0.2)  # 错序实现会在第一条投递放行前送出第二条。
        finally:
            unblock.set()
        fleet.result(timeout=2)
        task.result(timeout=2)
    assert [(m["seq"], m["type"]) for m in (queue.get_nowait(), queue.get_nowait())] == [
        (hello["seq"] + 1, "fleet.update"), (hello["seq"] + 2, "task.update"),
    ]


def test_joining_subscriber_does_not_create_a_gap_in_existing_stream():
    from twin_server.app import create_app

    app = create_app(clock=FakeClock(), tick_interval=3600, broadcast_interval=3600)
    with TestClient(app) as client, client.websocket_connect("/api/v1/ws") as original:
        first = original.receive_json()
        with client.websocket_connect("/api/v1/ws") as newcomer:
            joined = newcomer.receive_json()
            assert client.post("/api/v1/tasks", json={
                "truck_id": "DEMO-01", "task_type": "HAUL",
            }).status_code == 200
            assert original.receive_json()["seq"] == first["seq"] + 1
            assert newcomer.receive_json()["seq"] == joined["seq"] + 1


def test_second_connection_hello_carries_current_broadcast_seq(ws_twin):
    client, _, _ = ws_twin
    with client.websocket_connect("/api/v1/ws") as ws:
        first = ws.receive_json()
    with client.websocket_connect("/api/v1/ws") as second_ws:
        second = second_ws.receive_json()
    assert first["seq"] == 1
    assert second["seq"] >= first["seq"]
