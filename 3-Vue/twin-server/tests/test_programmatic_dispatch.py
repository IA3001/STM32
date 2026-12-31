"""Live HAUL tasks drive the existing dispatcher lease through a timed route."""

from twin_server.backend import MockBackend
from twin_server.errors import ApiError
from twin_server.service import Service

from conftest import FakeClock


class FakeDrive:
    def __init__(self, *, owner: str = "dispatcher") -> None:
        self.owner = owner
        self.lease_id = "lease-1"
        self.motor_armed = False
        self.left = 0
        self.right = 0
        self.calls: list[tuple[str, dict]] = []

    def programmatic_status(self):
        return {
            "owner": self.owner,
            "lease_id": self.lease_id if self.owner == "dispatcher" else None,
            "SafetyHold": False,
            "MotorArmed": self.motor_armed,
            "left": self.left,
            "right": self.right,
        }

    def execute_programmatic(self, action: str, **fields):
        self.calls.append((action, dict(fields)))
        if action == "arm":
            self.motor_armed = True
        elif action == "motion":
            self.left = self.right = fields["throttle"]
        elif action == "stop":
            self.owner = "none"
            self.lease_id = ""
            self.motor_armed = False
            self.left = self.right = 0
        return self.programmatic_status()


def test_live_haul_runs_motion_load_motion_dump_and_safe_stop():
    clock = FakeClock()
    backend = MockBackend()
    backend.mode = "live"
    drive = FakeDrive()
    service = Service(backend, clock, drive=drive)

    task = service.dispatch("DEMO-01", "HAUL", None)
    assert task["status"] == "TO_LOAD"
    assert [action for action, _ in drive.calls[:2]] == ["arm", "motion"]
    assert drive.left == 30 and drive.right == 30

    clock.advance(5)
    service.tick()
    assert service.get_task(task["task_id"])["status"] == "LOADING"
    assert backend.vehicles["DEMO-01"].actuator_mode == "LOAD"

    clock.advance(3)
    service.tick()
    assert service.get_task(task["task_id"])["status"] == "HAULING"
    assert backend.vehicles["DEMO-01"].actuator_mode == "IDLE"

    clock.advance(7)
    service.tick()
    assert service.get_task(task["task_id"])["status"] == "DUMPING"
    assert backend.vehicles["DEMO-01"].actuator_mode == "DUMP"

    clock.advance(3)
    service.tick()
    completed = service.get_task(task["task_id"])
    assert completed["status"] == "COMPLETED"
    assert drive.calls[-1][0] == "stop"
    assert drive.motor_armed is False
    assert drive.left == drive.right == 0
    assert [entry["event"] for entry in completed["history"]] == [
        "dispatch",
        "programmatic enter LOAD_ZONE",
        "programmatic loading done",
        "programmatic enter DUMP_ZONE",
        "programmatic dumping done",
    ]


def test_live_haul_requires_the_dispatcher_lease():
    clock = FakeClock()
    backend = MockBackend()
    backend.mode = "live"
    service = Service(backend, clock, drive=FakeDrive(owner="none"))

    try:
        service.dispatch("DEMO-01", "HAUL", None)
    except ApiError as error:
        assert error.code == "CONFLICT"
        assert "远程控制权" in error.message
    else:
        raise AssertionError("dispatch must require an active dispatcher lease")


def test_live_haul_latches_speed_and_renews_without_replaying_motion():
    clock = FakeClock()
    backend = MockBackend()
    backend.mode = "live"
    drive = FakeDrive()
    service = Service(backend, clock, drive=drive)

    task = service.dispatch("DEMO-01", "HAUL", None)
    for _ in range(20):
        clock.advance(0.25)
        service.tick()

    motions = [fields for action, fields in drive.calls if action == "motion"]
    renewals = [action for action, _ in drive.calls if action == "renew"]
    assert motions == [{"throttle": 30, "steer": 0}, {"throttle": 0, "steer": 0}]
    assert len(renewals) >= 4
    assert all("duration_ms" not in fields for fields in motions)
    assert service.get_task(task["task_id"])["status"] == "LOADING"


def test_live_haul_retries_a_transient_renew_conflict_without_safety_hold():
    class ConflictOnceDrive(FakeDrive):
        def __init__(self):
            super().__init__()
            self.failed_once = False

        def execute_programmatic(self, action: str, **fields):
            if action == "renew" and not self.failed_once:
                self.failed_once = True
                raise ApiError("CONFLICT", "该车的控制操作正在处理")
            return super().execute_programmatic(action, **fields)

    clock = FakeClock()
    backend = MockBackend()
    backend.mode = "live"
    drive = ConflictOnceDrive()
    service = Service(backend, clock, drive=drive)

    task = service.dispatch("DEMO-01", "HAUL", None)
    clock.advance(1.1)
    service.tick()
    assert service.get_task(task["task_id"])["status"] == "TO_LOAD"
    assert service.get_task(task["task_id"])["history"][-1]["event"] == "dispatch"

    clock.advance(1.1)
    service.tick()
    assert service.get_task(task["task_id"])["status"] == "TO_LOAD"
    assert [action for action, _ in drive.calls].count("renew") == 1
