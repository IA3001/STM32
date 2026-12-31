from datetime import datetime, timezone
from types import SimpleNamespace
from uuid import uuid4

from fastapi.testclient import TestClient

from twin_server.app import create_app
from twin_server.config import parse_config
from twin_server.errors import ApiError

PATH = "/api/v1/trucks/DEMO-01/drive-control"
TOKENS = {"local": "a" * 40, "dispatcher": "b" * 40, "safety": "c" * 40, "other": "d" * 40}


class BoardFixture:
    def __init__(self):
        self.owner = "none"
        self.lease = ""
        self.sequence = 0
        self.generation = 0
        self.armed = False
        self.calls = []
        self.wheels = 0
        self.lease_ms = None

    def create_command(self, request):
        name = request.body.command_name
        fields = request.body.paras
        self.calls.append((name, fields))
        if name == "CarEnable":
            assert fields == {"armed": False}
            self._stop()
            echo = fields
        else:
            assert name == "DriveControl"
            action = fields["action"]
            if action != "status":
                assert fields["boot_epoch"] == "42"
                assert fields["generation"] == self.generation
                assert fields["seq"] > self.sequence
                self.sequence = fields["seq"]
            if action == "revoke":
                self._stop()
            elif action == "grant":
                assert self.owner == "none" and not self.armed
                self.owner, self.lease = fields["owner"], fields["lease_id"]
            elif action == "arm":
                assert self.lease == fields["lease_id"]
                self.armed = True
            elif action == "motion":
                assert self.lease == fields["lease_id"] and self.armed
                self.wheels = fields["throttle"]
            echo = {
                "action": action, "boot_epoch": "42", "generation": self.generation, "uptime_ms": 20000,
                "last_seq": self.sequence, "owner": self.owner, "lease_id": self.lease,
                "MotorArmed": self.armed, "SafetyHold": False, "left": self.wheels, "right": self.wheels,
            }
            if self.lease_ms is not None:
                echo["lease_ms"] = self.lease_ms
        return SimpleNamespace(command_id="c1", response={"result_code": 0, "paras": echo})

    def _stop(self):
        self.owner, self.lease = "none", ""
        self.armed, self.wheels = False, 0
        self.generation += 1

    def show_device_shadow(self, request):
        assert request.device_id == "test-board"
        reported = SimpleNamespace(
            event_time=datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ"),
            properties={"DriveBootEpoch": "42", "DriveGeneration": self.generation,
                        "DriveSeq": self.sequence, "DriveOwner": self.owner, "DriveLeaseId": self.lease,
                        "MotorArmed": self.armed, "SafetyHold": False, "SpeedPct": self.wheels},
        )
        return SimpleNamespace(shadow=[SimpleNamespace(service_id="SmartCockpit", reported=reported, version=1)])


def make_client(path, board, scheme="https", *, bench=None, peer="127.0.0.1"):
    data = {
        "mode": "live",
        "iotda": {"region": "test", "device_id": "test-board", "ak": "ak", "sk": "sk",
                  "security_token": "session", "project_id": "test-project"},
        "drive": {"enabled": True, "audit_file": str(path), "operators": [
            {"name": name, "role": "dispatcher" if name == "other" else name, "token": token}
            for name, token in TOKENS.items()
        ]},
    }
    if bench is not None:
        data["drive"]["bench"] = bench
    return TestClient(create_app(config=parse_config(data), iotda_client=board),
                      base_url=f"{scheme}://localhost", client=(peer, 50000))


def send(client, role, action, **fields):
    return client.post(PATH, headers={"Authorization": f"Bearer {TOKENS[role]}"},
                       json={"action": action, **fields})


def test_handoff_follows_park_then_grant_and_only_lease_holder_can_drive(tmp_path):
    audit = tmp_path / "audit.jsonl"
    board = BoardFixture()
    client = make_client(audit, board)
    assert client.post(PATH, json={"action": "claim_local"}).status_code == 401
    assert send(client, "dispatcher", "claim_local").status_code == 403
    claim = send(client, "local", "claim_local")
    assert claim.status_code == 200
    assert claim.json()["renew_after_ms"] == 250
    local = claim.json()["lease_id"]
    request = str(uuid4())
    assert send(client, "dispatcher", "request", request_id=request).status_code == 200
    local_view = client.get(PATH, headers={"Authorization": f"Bearer {TOKENS['local']}"}).json()
    assert local_view["request_id"] == request and local_view["requester"] == "dispatcher"
    other_view = client.get(PATH, headers={"Authorization": f"Bearer {TOKENS['other']}"}).json()
    assert other_view["request_id"] is None and other_view["requester"] is None
    assert send(client, "other", "request", request_id=str(uuid4())).status_code == 409
    assert send(client, "dispatcher", "approve", request_id=request).status_code == 403
    assert send(client, "local", "arm", lease_id=local).status_code == 200
    assert send(client, "local", "motion", lease_id=local, throttle=30, steer=0, duration_ms=300).status_code == 200

    approve = send(client, "local", "approve", request_id=request)
    assert approve.status_code == 200
    assert approve.json()["owner"] == "dispatcher" and approve.json()["lease_id"] is None
    actions = [fields["action"] for name, fields in board.calls if name == "DriveControl"]
    assert actions[-3:] == ["revoke", "status", "grant"]

    view = client.get(PATH, headers={"Authorization": f"Bearer {TOKENS['dispatcher']}"}).json()
    lease = view["lease_id"]
    assert view["left"] == view["right"] == 0 and view["MotorArmed"] is False
    assert send(client, "other", "arm", lease_id=lease).status_code == 403
    board.lease_ms = 5000
    armed = send(client, "dispatcher", "arm", lease_id=lease)
    assert armed.status_code == 200 and armed.json()["renew_after_ms"] == 1250
    assert send(client, "local", "motion", lease_id=local, throttle=30, steer=0, duration_ms=300).status_code == 403
    assert send(client, "dispatcher", "release", lease_id=lease).json()["owner"] == "none"
    assert send(client, "local", "claim_local").json()["owner"] == "local"
    assert send(client, "safety", "stop").json()["owner"] == "none"
    assert TOKENS["local"] not in audit.read_text(encoding="utf-8")


def test_dispatcher_can_claim_an_unowned_stopped_vehicle(tmp_path):
    board = BoardFixture()
    client = make_client(tmp_path / "audit.jsonl", board)

    claim = send(client, "dispatcher", "claim_dispatcher")
    assert claim.status_code == 200
    assert claim.json()["owner"] == "dispatcher"
    assert claim.json()["MotorArmed"] is False
    lease = claim.json()["lease_id"]
    assert lease

    assert send(client, "dispatcher", "arm", lease_id=lease).status_code == 200
    assert send(client, "dispatcher", "motion", lease_id=lease, throttle=30, steer=0,
                duration_ms=300).status_code == 200
    assert send(client, "local", "claim_local").status_code == 409


def test_programmatic_resume_reclaims_the_previous_dispatcher_after_stop(tmp_path):
    board = BoardFixture()
    client = make_client(tmp_path / "audit.jsonl", board)

    claim = send(client, "dispatcher", "claim_dispatcher")
    assert claim.status_code == 200
    lease = claim.json()["lease_id"]
    assert send(client, "dispatcher", "arm", lease_id=lease).status_code == 200

    drive = client.app.state.service.drive
    drive.execute_programmatic("stop")
    assert board.owner == "none"

    resumed = drive.resume_programmatic()
    assert resumed["owner"] == "dispatcher"
    assert resumed["MotorArmed"] is False
    drive.execute_programmatic("arm")
    assert board.armed is True


def test_dispatcher_cannot_claim_a_local_owned_vehicle(tmp_path):
    board = BoardFixture()
    client = make_client(tmp_path / "audit.jsonl", board)
    assert send(client, "local", "claim_local").status_code == 200
    assert send(client, "dispatcher", "claim_dispatcher").status_code == 409


def test_live_drive_and_legacy_motion_have_no_actuation_in_mock(tmp_path):
    board = BoardFixture()
    audit = tmp_path / "audit.jsonl"
    assert send(make_client(audit, board), "local", "claim_local").status_code == 200
    assert send(TestClient(create_app()), "local", "claim_local").status_code == 404
    client = make_client(audit, board, bench=BENCH)
    response = client.post("/api/v1/control-proxy", json={
        "truck_id": "DEMO-01", "service_id": "SmartCockpit", "command_name": "CarEnable", "paras": {"armed": True},
    })
    assert response.status_code == 403
    for endpoint in ("events", "geofence-events"):
        response = client.post(f"/api/v1/trucks/DEMO-01/{endpoint}",
                               headers={"X-SmartMine-Expected-Mode": "mock"}, json={})
        assert response.status_code == 409
    board.calls.clear()
    assert not board.calls


def test_stop_is_required_after_readback_failure(tmp_path, monkeypatch):
    board = BoardFixture()
    client = make_client(tmp_path / "audit.jsonl", board)
    from twin_server.drive import DriveController
    from twin_server.errors import ApiError

    def timeout(*_):
        raise ApiError("IOTDA_TIMEOUT")

    with monkeypatch.context() as patch:
        patch.setattr(DriveController, "wait_for_locked_readback", timeout)
        assert send(client, "local", "claim_local").status_code == 504
    assert send(client, "local", "claim_local").status_code == 409
    assert send(client, "safety", "stop").status_code == 200
    assert send(client, "local", "claim_local").status_code == 200


def test_fresh_safe_status_clears_stale_stop_gate_after_timeout(tmp_path, monkeypatch):
    board = BoardFixture()
    client = make_client(tmp_path / "audit.jsonl", board)
    from twin_server.drive import DriveController

    def timeout(*_):
        raise ApiError("IOTDA_TIMEOUT")

    original = DriveController.wait_for_locked_readback
    monkeypatch.setattr(DriveController, "wait_for_locked_readback", timeout)
    assert send(client, "local", "claim_local").status_code == 504
    assert send(client, "local", "claim_local").status_code == 409

    monkeypatch.setattr(DriveController, "wait_for_locked_readback", original)
    recovered = client.get(PATH, headers={"Authorization": f"Bearer {TOKENS['local']}"})
    assert recovered.status_code == 200
    assert recovered.json()["status"] == "none"
    assert send(client, "local", "claim_local").status_code == 200


def test_drive_receipt_allows_claim_when_shadow_lags(tmp_path, monkeypatch):
    board = BoardFixture()
    client = make_client(tmp_path / "audit.jsonl", board)
    show_shadow = board.show_device_shadow

    def lagging_shadow(request):
        response = show_shadow(request)
        response.shadow[0].reported.properties["DriveGeneration"] = max(0, board.generation - 1)
        return response

    monkeypatch.setattr(board, "show_device_shadow", lagging_shadow)
    claim = send(client, "local", "claim_local")
    assert claim.status_code == 200
    assert claim.json()["owner"] == "local"


def test_stop_after_handoff_readback_prevents_grant(tmp_path, monkeypatch):
    board = BoardFixture()
    client = make_client(tmp_path / "audit.jsonl", board)
    assert send(client, "local", "claim_local").status_code == 200
    request = str(uuid4())
    assert send(client, "dispatcher", "request", request_id=request).status_code == 200
    read_shadow = board.show_device_shadow

    def read_before_new_stop(request):
        stopped_shadow = read_shadow(request)
        board._stop()
        return stopped_shadow

    monkeypatch.setattr(board, "show_device_shadow", read_before_new_stop)
    first_approval_call = len(board.calls)
    assert send(client, "local", "approve", request_id=request).status_code == 409
    assert board.owner == "none"
    assert [fields["action"] for _, fields in board.calls[first_approval_call:]] == ["status", "revoke", "status"]


def test_renew_reuses_a_recent_vehicle_receipt_but_queries_after_it_ages(tmp_path, monkeypatch):
    from twin_server import drive

    now = 1.0
    monkeypatch.setattr(drive, "monotonic", lambda: now)
    board = BoardFixture()
    client = make_client(tmp_path / "audit.jsonl", board)
    lease = send(client, "local", "claim_local").json()["lease_id"]

    now += 0.5
    first = len(board.calls)
    assert send(client, "local", "renew", lease_id=lease).status_code == 200
    assert [fields["action"] for _, fields in board.calls[first:]] == ["renew"]
    assert board.calls[-1][1]["valid_until_ms"] == 21500

    now += 0.8
    first = len(board.calls)
    observer = client.get(PATH, headers={"Authorization": f"Bearer {TOKENS['dispatcher']}"})
    assert observer.json()["owner"] == "local"
    assert len(board.calls) == first
    assert send(client, "local", "renew", lease_id=lease).status_code == 200
    assert [fields["action"] for _, fields in board.calls[first:]] == ["status", "renew"]


def test_release_confirms_parking_if_the_lease_expires_during_revoke(tmp_path, monkeypatch):
    board = BoardFixture()
    client = make_client(tmp_path / "audit.jsonl", board)
    lease = send(client, "local", "claim_local").json()["lease_id"]
    create_command = board.create_command

    def expire_before_revoke(request):
        if request.body.paras["action"] == "revoke":
            board._stop()
            return SimpleNamespace(command_id="revoke", response={"result_code": 2})
        return create_command(request)

    monkeypatch.setattr(board, "create_command", expire_before_revoke)
    assert send(client, "other", "release", lease_id=lease).status_code == 403
    released = send(client, "local", "release", lease_id=lease)
    assert released.status_code == 200
    assert released.json()["owner"] == "none"
    assert released.json()["MotorArmed"] is False


def test_browser_login_survives_refresh_but_drive_authority_stays_in_one_panel(tmp_path, monkeypatch):
    from twin_server import drive_sessions

    board = BoardFixture()
    client = make_client(tmp_path / "audit.jsonl", board)
    session = PATH.replace("drive-control", "drive-session")
    code = {"Authorization": f"Bearer {TOKENS['dispatcher']}"}
    screen = {"X-Drive-Panel": str(uuid4())}
    refreshed = {"X-Drive-Panel": str(uuid4())}
    assert client.post(session, headers={"Authorization": f"Bearer {TOKENS['local']}"}).status_code == 403
    login = client.post(session, headers=code)
    assert login.json() == {"operator": "dispatcher", "role": "dispatcher"}
    cookie = login.headers["set-cookie"].lower()
    assert all(flag in cookie for flag in ("secure", "httponly", "samesite=strict"))
    assert TOKENS["dispatcher"] not in cookie
    assert client.get(PATH).status_code == 400
    assert not board.calls
    assert client.get(PATH, headers=screen).json()["owner"] == "none"
    assert send(client, "local", "claim_local").status_code == 200
    request = str(uuid4())
    assert client.post(PATH, headers=screen, json={"action": "request", "request_id": request}).status_code == 200
    assert client.get(PATH, headers=refreshed).json()["request_id"] is None
    assert send(client, "local", "approve", request_id=request).status_code == 200
    lease = client.get(PATH, headers=screen).json()["lease_id"]
    assert lease and client.get(PATH, headers=refreshed).json()["lease_id"] is None
    assert client.post(PATH, headers=refreshed, json={"action": "arm", "lease_id": lease}).status_code == 403
    assert client.post(PATH, headers=screen, json={"action": "release", "lease_id": lease}).status_code == 200
    assert client.delete(session, headers=screen).status_code == 200
    assert client.get(PATH, headers=screen).status_code == 401
    assert client.post(session, headers=code).status_code == 200
    future = drive_sessions.monotonic() + drive_sessions.SESSION_SECONDS + 1
    monkeypatch.setattr(drive_sessions, "monotonic", lambda: future)
    assert client.get(PATH, headers=screen).status_code == 401


def test_android_panel_recreation_does_not_restore_lease(tmp_path):
    client = make_client(tmp_path / "audit.jsonl", BoardFixture())
    original = {"Authorization": f"Bearer {TOKENS['local']}", "X-Drive-Panel": str(uuid4())}
    claim = client.post(PATH, headers=original, json={"action": "claim_local"}).json()
    assert claim["lease_id"]
    reopened = {**original, "X-Drive-Panel": str(uuid4())}
    view = client.get(PATH, headers=reopened).json()
    assert view["owner"] == "local" and view["lease_id"] is None
    assert client.post(PATH, headers=reopened, json={"action": "stop"}).json()["owner"] == "none"


def test_withdrawal_is_bound_to_the_request_and_does_not_stop_the_local_driver(tmp_path):
    board = BoardFixture()
    client = make_client(tmp_path / "audit.jsonl", board)
    local = send(client, "local", "claim_local").json()["lease_id"]
    assert send(client, "local", "arm", lease_id=local).is_success
    request = str(uuid4())
    assert send(client, "dispatcher", "request", request_id=request).is_success
    assert send(client, "other", "cancel_request", request_id=request).status_code == 409
    assert send(client, "dispatcher", "cancel_request", request_id=request).json()["request_id"] is None
    assert send(client, "local", "approve", request_id=request).status_code == 409
    assert board.armed and board.lease == local


def test_poll_and_renewal_allow_handoff_but_never_queue_motion(tmp_path, monkeypatch):
    from concurrent.futures import ThreadPoolExecutor
    from threading import Event
    from twin_server import drive

    board = BoardFixture()
    client = make_client(tmp_path / "audit.jsonl", board)
    lease = send(client, "local", "claim_local").json()["lease_id"]
    assert send(client, "local", "arm", lease_id=lease).is_success
    polling, resume = Event(), Event()
    renewing, finish = Event(), Event()
    create = board.create_command

    def hold_status(command):
        if command.body.paras.get("action") == "status":
            polling.set()
            assert resume.wait(5)
        if command.body.paras.get("action") == "renew":
            renewing.set()
            assert finish.wait(5)
        return create(command)

    monkeypatch.setattr(drive, "RECENT_RECEIPT_SECONDS", 0)
    monkeypatch.setattr(drive, "OBSERVER_RECEIPT_SECONDS", 0)
    monkeypatch.setattr(board, "create_command", hold_status)
    with ThreadPoolExecutor(max_workers=2) as pool:
        poll = pool.submit(client.get, PATH, headers={"Authorization": f"Bearer {TOKENS['dispatcher']}"})
        try:
            assert polling.wait(5)
            motion = send(client, "local", "motion", lease_id=lease, throttle=30, steer=0, duration_ms=300)
            assert motion.status_code == 409
            renewal = pool.submit(send, client, "local", "renew", lease_id=lease)
            assert not renewing.wait(0.1)
            assert not renewal.done()
        finally:
            resume.set()
        assert poll.result().is_success
        try:
            assert renewing.wait(5)
            request = pool.submit(send, client, "dispatcher", "request", request_id=str(uuid4()))
            assert not request.done()
            assert send(client, "local", "motion", lease_id=lease, throttle=30, steer=0, duration_ms=300).status_code == 409
        finally:
            finish.set()
        assert renewal.result().is_success
        assert request.result().json()["status"] == "requested"
    assert board.wheels == 0


def test_withdrawal_during_approval_releases_only_that_grant(tmp_path, monkeypatch):
    from concurrent.futures import ThreadPoolExecutor
    from threading import Event

    board = BoardFixture()
    client = make_client(tmp_path / "audit.jsonl", board)
    assert send(client, "local", "claim_local").is_success
    request = str(uuid4())
    assert send(client, "dispatcher", "request", request_id=request).is_success
    granting, resume = Event(), Event()
    create = board.create_command

    def wait_for_cancel(command):
        if command.body.paras.get("action") == "grant":
            granting.set()
            assert resume.wait(5)
        return create(command)

    monkeypatch.setattr(board, "create_command", wait_for_cancel)
    with ThreadPoolExecutor(max_workers=2) as pool:
        approval = pool.submit(send, client, "local", "approve", request_id=request)
        assert granting.wait(5)
        cancellation = pool.submit(send, client, "dispatcher", "cancel_request", request_id=request)
        resume.set()
        assert approval.result().is_success
        assert cancellation.result().json()["owner"] == "none"
    assert not board.armed and board.wheels == 0
    assert send(client, "local", "claim_local").is_success
    new_request = str(uuid4())
    assert send(client, "dispatcher", "request", request_id=new_request).is_success
    assert send(client, "local", "approve", request_id=new_request).is_success
    assert send(client, "dispatcher", "cancel_request", request_id=request).status_code == 409
    assert board.owner == "dispatcher"


BENCH = {"dispatcher": "dispatcher", "local": "local", "pin": "0123"}
SESSION = PATH.replace("drive-control", "drive-session")
PIN = PATH.replace("drive-control", "drive-pin")
PAIR = PATH.replace("drive-control", "drive-pair")


def test_bench_pin_is_for_one_truck_and_one_browser_identity(tmp_path, monkeypatch):
    from twin_server import drive_sessions

    board = BoardFixture()
    client = make_client(tmp_path / "audit", board, bench=BENCH)
    panel = {"X-Drive-Panel": str(uuid4())}
    assert client.get("/api/v1/health").json()["drive_pairing_enabled"]
    assert client.get(PIN, headers=panel).json() == {"pin": "0123"}
    for role in ("safety", "other"):
        assert client.get(PIN, headers={
            "Authorization": f"Bearer {TOKENS[role]}",
            **panel,
        }).status_code == 403
    assert client.get(PIN.replace("DEMO-01", "SIM-02"), headers=panel).status_code == 404
    result = client.get(PIN, headers=panel)
    assert result.json() == {"pin": "0123"} and result.headers["cache-control"] == "no-store"
    code = {"Authorization": "Bearer 0123"}
    assert client.get(PATH, headers=code).status_code == 401
    assert client.post(PAIR.replace("DEMO-01", "SIM-02"), headers=code).status_code == 404
    pair = client.post(PAIR, headers=code)
    assert pair.headers["cache-control"] == "no-store" and pair.json()["expires_in"] == 28800
    assert board.calls == []
    token = pair.json()["token"]
    assert token != TOKENS["local"] and len(token) == 64
    tablet = {**panel, "Authorization": f"Bearer {token}"}
    assert client.get(PATH, headers=tablet).json()["role"] == "local"
    assert client.get(PIN, headers=tablet).status_code == 403
    future = drive_sessions.monotonic() + pair.json()["expires_in"] + 1
    monkeypatch.setattr(drive_sessions, "monotonic", lambda: future)
    assert client.get(PATH, headers=tablet).status_code == 401
    assert client.get(PATH, headers={"Authorization": f"Bearer {TOKENS['local']}"}).is_success


def test_bench_pairing_is_local_and_rate_limited(tmp_path, monkeypatch):
    from twin_server import drive_sessions

    board = BoardFixture()
    path = tmp_path / "audit"
    code = {"Authorization": "Bearer 0123"}
    assert make_client(path, board).get(PIN).status_code == 404
    assert make_client(path, board).post(PAIR, headers=code).status_code == 404
    remote = make_client(path, board, bench=BENCH, peer="192.0.2.1")
    assert remote.get(PIN).status_code == 403
    assert remote.post(PAIR, headers=code).status_code == 403
    client = make_client(path, board, bench=BENCH)
    for _ in range(5):
        assert client.post(PAIR, headers={"Authorization": "Bearer 123"}).status_code == 401
    assert client.post(PAIR, headers=code).status_code == 429
    future = drive_sessions.monotonic() + 61
    monkeypatch.setattr(drive_sessions, "monotonic", lambda: future)
    assert client.post(PAIR, headers=code).is_success
    assert board.calls == []


def test_paired_tablet_exits_with_original_panel_and_stops_simulated_board(tmp_path):
    board = BoardFixture()
    client = make_client(tmp_path / "audit", board, bench=BENCH)
    pair = client.post(PAIR, headers={"Authorization": "Bearer 0123"})
    tablet = {"Authorization": "Bearer " + pair.json()["token"], "X-Drive-Panel": str(uuid4())}
    assert client.post(PATH, headers=tablet, json={"action": "claim_local"}).json()["lease_id"]
    reopened = {**tablet, "X-Drive-Panel": str(uuid4())}
    assert client.get(PATH, headers=reopened).json()["lease_id"] is None
    assert client.post(PATH, headers=tablet, json={"action": "stop"}).json()["owner"] == "none"
    assert board.armed is False and board.wheels == 0


def armed_client(tmp_path):
    board = BoardFixture()
    board.lease_ms = 5000
    client = make_client(tmp_path / "audit", board)
    lease = send(client, "local", "claim_local").json()["lease_id"]
    assert send(client, "local", "arm", lease_id=lease).is_success
    return board, client, lease


def move(client, lease):
    return send(client, "local", "motion", lease_id=lease, throttle=30, steer=0, duration_ms=300)


def test_motion_skips_cloud_preflight_and_expires_without_replay(tmp_path, monkeypatch):
    from twin_server import drive

    now = 1.0
    monkeypatch.setattr(drive, "monotonic", lambda: now)
    board, client, lease = armed_client(tmp_path)
    first = len(board.calls)
    now += 1.25
    assert move(client, lease).is_success
    assert [fields["action"] for _, fields in board.calls[first:]] == ["motion"]
    assert board.calls[-1][1]["valid_until_ms"] == 22750
    now += 3.1
    assert move(client, lease).status_code == 409
    assert len(board.calls) == first + 1


def test_motion_overtakes_observer_and_renewal_without_replaying(tmp_path, monkeypatch):
    from concurrent.futures import ThreadPoolExecutor
    from threading import Event
    from twin_server import drive

    board, client, lease = armed_client(tmp_path)
    monkeypatch.setattr(drive, "OBSERVER_RECEIPT_SECONDS", 0)
    create = board.create_command

    with ThreadPoolExecutor(max_workers=1) as pool:
        for action in ("status", "renew"):
            entered, finish = Event(), Event()

            def pause_reply(command):
                response = create(command)
                if command.body.paras["action"] == action:
                    entered.set()
                    assert finish.wait(5)
                return response

            monkeypatch.setattr(board, "create_command", pause_reply)
            if action == "status":
                background = pool.submit(client.get, PATH, headers={"Authorization": f"Bearer {TOKENS['dispatcher']}"})
            else:
                background = pool.submit(send, client, "local", "renew", lease_id=lease)
            try:
                assert entered.wait(5)
                before = board.sequence
                assert move(client, lease).is_success
                assert board.sequence == before + 1
            finally:
                finish.set()
            assert background.result().status_code == 409
    assert move(client, lease).is_success
    assert sum(fields.get("action") == "motion" for _, fields in board.calls) == 3


def test_double_tap_and_stop_during_motion_discard_late_reply(tmp_path, monkeypatch):
    from concurrent.futures import ThreadPoolExecutor
    from threading import Event

    board, client, lease = armed_client(tmp_path)
    entered, finish = Event(), Event()
    create = board.create_command

    def pause_motion(command):
        response = create(command)
        if command.body.paras.get("action") == "motion":
            entered.set()
            assert finish.wait(5)
        return response

    monkeypatch.setattr(board, "create_command", pause_motion)
    with ThreadPoolExecutor(max_workers=1) as pool:
        motion = pool.submit(move, client, lease)
        try:
            assert entered.wait(5)
            assert move(client, lease).status_code == 409
            assert send(client, "local", "stop").is_success
        finally:
            finish.set()
        assert motion.result().status_code == 409
    assert board.wheels == 0 and not board.armed
    assert move(client, lease).status_code == 403
    assert sum(fields.get("action") == "motion" for _, fields in board.calls) == 1


def test_late_renew_timeout_does_not_override_motion_but_motion_timeout_blocks_drive(tmp_path, monkeypatch):
    from concurrent.futures import ThreadPoolExecutor
    from threading import Event

    board, client, lease = armed_client(tmp_path)
    entered, finish = Event(), Event()
    create = board.create_command
    timed_out = []

    def timeout(command):
        action = command.body.paras.get("action")
        if action == "renew":
            entered.set()
            assert finish.wait(5)
        if action == "renew" or (action == "motion" and finish.is_set()):
            timed_out.append(command.body.paras["seq"])
            raise TimeoutError()
        return create(command)

    monkeypatch.setattr(board, "create_command", timeout)
    with ThreadPoolExecutor(max_workers=1) as pool:
        renewal = pool.submit(send, client, "local", "renew", lease_id=lease)
        try:
            assert entered.wait(5)
            assert move(client, lease).is_success
        finally:
            finish.set()
        assert renewal.result().status_code == 409
    assert timed_out == [board.sequence - 1]
    assert move(client, lease).status_code == 504
    assert move(client, lease).status_code == 409
    assert timed_out == [board.sequence - 1, board.sequence + 1]
    assert send(client, "local", "stop").is_success


def test_fast_motion_requires_armed_current_holder_and_same_lease(tmp_path):
    board, client, lease = armed_client(tmp_path)
    assert move(client, str(uuid4())).status_code == 403
    assert send(client, "other", "motion", lease_id=lease, throttle=30, steer=0, duration_ms=300).status_code == 403
    assert send(client, "local", "stop").is_success
    new_lease = send(client, "local", "claim_local").json()["lease_id"]
    assert move(client, new_lease).status_code == 409
    assert send(client, "local", "arm", lease_id=new_lease).is_success
    assert move(client, lease).status_code == 403
    assert all(fields.get("action") != "motion" for _, fields in board.calls)
