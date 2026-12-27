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
