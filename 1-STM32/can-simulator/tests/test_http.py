import json
from threading import Thread
from functools import partial
from http import HTTPStatus
from http.client import HTTPConnection
from http.server import ThreadingHTTPServer
from time import monotonic, sleep

import pytest

from can_tool import TruckPage
from simulator import Truck


@pytest.fixture
def request_can():
    handler = partial(TruckPage, trucks={"virtual": Truck()})
    with ThreadingHTTPServer(("127.0.0.1", 0), handler) as server:
        thread = Thread(target=server.serve_forever, kwargs={"poll_interval": 0.01})
        thread.start()
        try:
            def request(endpoint, body=None, *, origin=None):
                host = f"127.0.0.1:{server.server_port}"
                connection = HTTPConnection(host, timeout=3)
                try:
                    connection.request("GET" if body is None else "POST", f"/api/can/{endpoint}",
                                       None if body is None else json.dumps(body), {
                                           "Origin": origin or f"http://{host}",
                                           "Content-Type": "application/json",
                                       })
                    reply = connection.getresponse()
                    return reply.status, json.load(reply)
                finally:
                    connection.close()
            yield request
        finally:
            server.shutdown()
            thread.join()


def test_same_origin_required_for_all_commands_and_status(request_can):
    foreign = "http://localhost:9000"
    for endpoint, body in (
        ("ambient", {"state": "off"}),
        ("motion", {"armed": True, "throttle": 60, "steer": 0, "ttl_100ms": 5}),
        ("actuator", {"actuator_mode": "ALARM", "alarm": True, "speed_limit_pct": 40}),
        ("buzzer", {"enabled": True}),
        ("hold/start", {"throttle": 40, "steer": 0}),
        ("hold/renew", {"id": "old-hold"}),
        ("hold/release", {"id": "old-hold"}),
        ("status", None),
    ):
        assert request_can(endpoint, body, origin=foreign)[0] == HTTPStatus.FORBIDDEN
    assert request_can("ambient", {"state": "invalid"})[0] == HTTPStatus.BAD_REQUEST
    assert request_can("ambient", {"mode": "hardware", "state": "off"})[0] == HTTPStatus.SERVICE_UNAVAILABLE
    assert request_can("ambient", {"state": "off"})[1]["frame"]["data"] == "00"
    assert request_can("status")[1]["virtual"]["ambient_light"] == "off"
    assert request_can("ambient", {"state": "on"})[1]["frame"]["data"] == "01"


def test_virtual_motion_encodes_signed_commands_and_can_lock(request_can):
    assert request_can("status")[1]["virtual"]["armed"] is False
    command = {"armed": True, "throttle": -60, "steer": -50, "ttl_100ms": 3}
    status, result = request_can("motion", command)
    assert status == HTTPStatus.OK
    assert result["frame"] == {"id": "1ABCDE02", "extended": True, "bitrate": 500000,
                               "dlc": 4, "data": "01C4CE03"}
    assert result["status"] == "simulated"
    assert result["adapter_accepted"] is False and result["firmware"] is None
    assert request_can("status")[1]["virtual"]["throttle"] == -60

    for invalid in ({"armed": 1}, {"steer": False}, {"throttle": -101}, {"ttl_100ms": 0},
                    {"ttl_100ms": 21}, {"ttl_100ms": 3.0}):
        assert request_can("motion", command | invalid)[0] == HTTPStatus.BAD_REQUEST
    assert request_can("status")[1]["virtual"]["throttle"] == -60

    status, result = request_can("motion", command | {"armed": False})
    assert status == HTTPStatus.OK
    assert result["frame"]["data"] == "00C4CE03"
    assert (result["armed"], result["throttle"], result["steer"]) == (False, 0, 0)


def test_virtual_stop_zeroes_output_without_locking_motor(request_can):
    assert request_can("motion", {"armed": True, "throttle": 55, "steer": 10, "ttl_100ms": 5})[0] == HTTPStatus.OK
    status, result = request_can("motion", {"armed": True, "throttle": 0, "steer": 0, "ttl_100ms": 1})
    assert status == HTTPStatus.OK
    assert result["frame"]["data"] == "01000001"
    assert (result["armed"], result["throttle"], result["steer"]) == (True, 0, 0)
    assert request_can("status")[1]["virtual"]["armed"] is True


def test_virtual_actuator_applies_limit_and_latches_alarm(request_can):
    motion = {"armed": True, "throttle": 60, "steer": 20, "ttl_100ms": 5}
    load = {"actuator_mode": "LOAD", "alarm": False, "speed_limit_pct": 40}
    assert request_can("status")[1]["virtual"]["speed_limit_pct"] == 100
    assert request_can("motion", motion)[0] == HTTPStatus.OK
    for invalid in ({"actuator_mode": "load"}, {"alarm": 1}, {"speed_limit_pct": 19},
                    {"speed_limit_pct": 101}, {"speed_limit_pct": "40"}):
        assert request_can("actuator", load | invalid)[0] == HTTPStatus.BAD_REQUEST
    assert request_can("status")[1]["virtual"]["throttle"] == 60
    assert request_can("actuator", load)[1]["frame"]["data"] == "010028"
    state = request_can("status")[1]["virtual"]
    assert (state["actuator_mode"], state["throttle"], state["steer"]) == ("LOAD", 40, 20)

    status, result = request_can("actuator", load | {"actuator_mode": "ALARM", "alarm": True})
    assert status == HTTPStatus.OK
    assert result["frame"] == {"id": "1ABCDE03", "extended": True, "bitrate": 500000,
                               "dlc": 3, "data": "030128"}
    assert (result["actuator_mode"], result["alarm"], result["speed_limit_pct"]) == ("ALARM", True, 40)
    for armed in (True, False):
        status, rejected = request_can("motion", motion | {"armed": armed})
        assert status == HTTPStatus.SERVICE_UNAVAILABLE
        assert rejected["status"] == "error" and rejected["armed"] is False
    assert request_can("actuator", load | {"actuator_mode": "DUMP"})[0] == HTTPStatus.OK
    state = request_can("status")[1]["virtual"]
    assert (state["armed"], state["throttle"], state["steer"]) == (False, 0, 0)
    assert request_can("motion", motion)[1]["throttle"] == 40


def test_virtual_buzzer_preserves_motion_and_actuator_state(request_can):
    assert request_can("actuator", {"actuator_mode": "LOAD", "alarm": False, "speed_limit_pct": 40})[0] == HTTPStatus.OK
    assert request_can("motion", {"armed": True, "throttle": 60, "steer": 20, "ttl_100ms": 5})[0] == HTTPStatus.OK

    for invalid in (1, 0, "on", None):
        assert request_can("buzzer", {"enabled": invalid})[0] == HTTPStatus.BAD_REQUEST
    assert request_can("status")[1]["virtual"]["buzzer_active"] is False

    for enabled in (True, True, False, False):
        status, result = request_can("buzzer", {"enabled": enabled})
        assert status == HTTPStatus.OK
        assert result["status"] == "simulated"
        assert result["frame"] == {"id": "1ABCDE04", "extended": True, "bitrate": 500000,
                                   "dlc": 1, "data": "01" if enabled else "00"}
        assert result["buzzer_enabled"] is enabled
        assert result["buzzer_active"] is enabled
        assert result["buzzer_alarm_active"] is False
        current = request_can("status")[1]["virtual"]
        assert current["buzzer_active"] is enabled
        assert (current["armed"], current["throttle"], current["steer"]) == (True, 40, 20)
        assert (current["actuator_mode"], current["speed_limit_pct"]) == ("LOAD", 40)


def test_virtual_manual_off_leaves_alarm_sounding_until_cleared(request_can):
    assert request_can("buzzer", {"enabled": True})[0] == HTTPStatus.OK
    alarm = {"actuator_mode": "ALARM", "alarm": True, "speed_limit_pct": 40}
    assert request_can("actuator", alarm)[0] == HTTPStatus.OK
    status, result = request_can("buzzer", {"enabled": False})
    assert status == HTTPStatus.OK
    assert (result["buzzer_enabled"], result["buzzer_active"], result["buzzer_alarm_active"]) == (False, True, True)
    current = request_can("status")[1]["virtual"]
    assert (current["actuator_mode"], current["armed"]) == ("ALARM", False)
    assert request_can("actuator", alarm | {"actuator_mode": "IDLE", "alarm": False})[0] == HTTPStatus.OK
    current = request_can("status")[1]["virtual"]
    assert (current["buzzer_enabled"], current["buzzer_active"], current["buzzer_alarm_active"]) == (False, False, False)
    assert current["armed"] is False


def wait_for_hold(request, operation, phase):
    deadline = monotonic() + 2
    while monotonic() < deadline:
        status, hold = request("hold/status", operation)
        assert status == HTTPStatus.OK
        if hold["phase"] == phase:
            return hold
        sleep(0.025)
    pytest.fail(f"Expected hold phase {phase}; last state was {hold}")


@pytest.mark.parametrize("speed", [40, -40])
def test_hold_renews_motion_and_release_revokes_further_requests(request_can, speed):
    assert request_can("motion", {"armed": True, "throttle": 0, "steer": 0, "ttl_100ms": 1})[0] == HTTPStatus.OK
    status, started = request_can("hold/start", {"throttle": speed, "steer": 10})
    assert status == HTTPStatus.OK and started["phase"] == "starting"
    assert request_can("status")[1]["virtual"]["throttle"] == 0
    operation = {"id": started["id"]}
    assert request_can("hold/renew", operation)[0] == HTTPStatus.OK
    wait_for_hold(request_can, operation, "holding")

    deadline = monotonic() + 0.65
    while monotonic() < deadline:
        assert request_can("hold/renew", operation)[1]["phase"] == "holding"
        output = request_can("status")[1]["virtual"]
        assert (output["throttle"], output["steer"]) == (speed, 10)
        sleep(0.07)

    assert request_can("hold/release", operation)[1]["phase"] == "parking"
    assert wait_for_hold(request_can, operation, "stopped")["parked"]
    assert request_can("hold/renew", operation)[1]["phase"] == "stopped"
    output = request_can("status")[1]["virtual"]
    assert (output["armed"], output["throttle"], output["steer"]) == (True, 0, 0)


def test_hold_parks_when_renewals_stop_and_cannot_be_revived(request_can):
    assert request_can("motion", {"armed": True, "throttle": 0, "steer": 0, "ttl_100ms": 1})[0] == HTTPStatus.OK
    started = request_can("hold/start", {"throttle": 35, "steer": 0})[1]
    operation = {"id": started["id"]}
    assert request_can("hold/renew", operation)[0] == HTTPStatus.OK
    wait_for_hold(request_can, operation, "holding")
    assert wait_for_hold(request_can, operation, "stopped")["parked"]
    assert request_can("hold/renew", operation)[1]["phase"] == "stopped"
    assert request_can("status")[1]["virtual"]["throttle"] == 0

    new_hold = request_can("hold/start", {"throttle": 55, "steer": 0})[1]
    assert request_can("hold/renew", operation)[0] == HTTPStatus.BAD_REQUEST
    assert request_can("hold/release", {"id": new_hold["id"]})[0] == HTTPStatus.OK
    assert not wait_for_hold(request_can, {"id": new_hold["id"]}, "stopped")["parked"]


def test_hold_cannot_unlock_or_revive_after_parking_and_locking(request_can):
    start = {"throttle": 40, "steer": 0}
    stationary = {"throttle": 0, "steer": 0, "ttl_100ms": 1}
    assert request_can("hold/start", start)[0] == HTTPStatus.CONFLICT
    assert request_can("motion", {**stationary, "armed": True})[0] == HTTPStatus.OK
    operation = {"id": request_can("hold/start", start)[1]["id"]}
    assert request_can("hold/renew", operation)[0] == HTTPStatus.OK
    wait_for_hold(request_can, operation, "holding")
    assert request_can("hold/release", operation)[0] == HTTPStatus.OK
    assert wait_for_hold(request_can, operation, "stopped")["parked"]
    assert request_can("motion", {**stationary, "armed": False})[0] == HTTPStatus.OK
    assert request_can("hold/start", start)[0] == HTTPStatus.CONFLICT
    assert request_can("hold/renew", operation)[1]["phase"] == "stopped"
    assert request_can("hold/release", operation)[1]["phase"] == "stopped"
    status = request_can("status")[1]["virtual"]
    assert (status["armed"], status["throttle"], status["steer"]) == (False, 0, 0)
