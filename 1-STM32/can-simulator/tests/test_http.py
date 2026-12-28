import json
from threading import Thread
from functools import partial
from http import HTTPStatus
from http.client import HTTPConnection
from http.server import ThreadingHTTPServer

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
