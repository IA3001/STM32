"""Live HAUL tasks follow the twin road graph through the dispatcher lease."""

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
    assert drive.calls[1][1] == {"throttle": 0, "steer": 45}

    for _ in range(300):
        clock.advance(0.5)
        service.tick()
        if service.get_task(task["task_id"])["status"] == "COMPLETED":
            break
    completed = service.get_task(task["task_id"])
    assert completed["status"] == "COMPLETED"
    assert drive.calls[-1][0] == "stop"
    assert drive.motor_armed is False
    assert drive.left == drive.right == 0
    motions = [fields for action, fields in drive.calls if action == "motion"]
    assert 45 in {fields["steer"] for fields in motions}
    assert any(fields["steer"] < 0 for fields in motions)
    assert 0 in {fields["steer"] for fields in motions}
    assert all("duration_ms" not in fields for fields in motions)
    assert [entry["event"] for entry in completed["history"]] == [
        "dispatch",
        "programmatic enter LOAD_ZONE",
        "programmatic loading done",
        "programmatic enter DARK_ZONE",
        "programmatic action done",
        "programmatic enter RAMP_ZONE",
        "programmatic action done",
        "programmatic enter DUMP_ZONE",
        "programmatic dumping done",
    ]


def test_default_live_haul_declares_the_complete_mine_loop():
    clock = FakeClock()
    backend = MockBackend()
    backend.mode = "live"
    service = Service(backend, clock, drive=FakeDrive())

    task = service.dispatch("DEMO-01", "HAUL", None)

    assert [stop["zone"] for stop in task["objective"]["stops"]] == [
        "LOAD_ZONE",
        "DARK_ZONE",
        "RAMP_ZONE",
        "DUMP_ZONE",
    ]
    assert [stop["zone"] for stop in service._programs[task["task_id"]].stops] == [
        "LOAD_ZONE",
        "DARK_ZONE",
        "RAMP_ZONE",
        "DUMP_ZONE",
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
    for _ in range(40):
        clock.advance(0.25)
        service.tick()

    motions = [fields for action, fields in drive.calls if action == "motion"]
    renewals = [action for action, _ in drive.calls if action == "renew"]
    assert motions[0] == {"throttle": 0, "steer": 45}
    assert any(fields == {"throttle": 30, "steer": 0} for fields in motions)
    assert len(renewals) >= 4
    assert all("duration_ms" not in fields for fields in motions)
    assert service.get_task(task["task_id"])["status"] == "TO_LOAD"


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


def test_live_haul_retries_a_transient_motion_conflict_without_safety_hold():
    class ConflictOnceDrive(FakeDrive):
        def __init__(self):
            super().__init__()
            self.motion_attempts = 0

        def execute_programmatic(self, action: str, **fields):
            if action == "motion":
                self.motion_attempts += 1
                if self.motion_attempts == 2:
                    raise ApiError("CONFLICT", "该车的控制操作正在处理")
            return super().execute_programmatic(action, **fields)

    clock = FakeClock()
    backend = MockBackend()
    backend.mode = "live"
    drive = ConflictOnceDrive()
    service = Service(backend, clock, drive=drive)

    task = service.dispatch("DEMO-01", "HAUL", None)
    service._programs[task["task_id"]].target = (99, 99)
    before_pose = service._programs[task["task_id"]].pose
    clock.advance(0.5)
    service.tick()

    assert service.get_task(task["task_id"])["status"] == "TO_LOAD"
    assert task["task_id"] in service._programs
    assert service.get_task(task["task_id"])["history"][-1]["event"] == "dispatch"
    assert service._programs[task["task_id"]].pose == before_pose

    clock.advance(0.5)
    service.tick()
    assert service.get_task(task["task_id"])["status"] == "TO_LOAD"
    assert any(action == "motion" for action, _ in drive.calls[2:])


def test_release_resumes_held_live_program_from_saved_route_state():
    class HeldDrive(FakeDrive):
        def __init__(self):
            super().__init__()
            self.resume_calls = 0

        def resume_programmatic(self):
            self.resume_calls += 1
            self.owner = "dispatcher"
            self.lease_id = "lease-1"
            self.motor_armed = True
            return self.programmatic_status()

    class FailingMotionDrive(HeldDrive):
        def execute_programmatic(self, action: str, **fields):
            if action == "motion" and self.resume_calls == 0 and getattr(self, "fail_next", False):
                self.fail_next = False
                raise ApiError("IOTDA_ERROR", "temporary command failure")
            return super().execute_programmatic(action, **fields)

    clock = FakeClock()
    backend = MockBackend()
    backend.mode = "live"
    drive = FailingMotionDrive()
    service = Service(backend, clock, drive=drive)

    task = service.dispatch("DEMO-01", "HAUL", None)
    drive.fail_next = True
    service._programs[task["task_id"]].target = (99, 99)
    clock.advance(0.5)
    service.tick()
    assert service.get_task(task["task_id"])["status"] == "SAFETY_HOLD"
    assert task["task_id"] in service._programs
    held_pose = service._programs[task["task_id"]].pose

    released = service.release(task["task_id"])

    assert released["status"] == "TO_LOAD"
    assert drive.resume_calls == 1
    assert drive.motor_armed is True
    assert service._programs[task["task_id"]].pose == held_pose

    clock.advance(0.5)
    service.tick()
    assert service.get_task(task["task_id"])["status"] == "TO_LOAD"


def test_live_program_uses_a_declared_map_objective_instead_of_a_fixed_route():
    clock = FakeClock()
    backend = MockBackend()
    backend.mode = "live"
    drive = FakeDrive()
    service = Service(backend, clock, drive=drive)

    task = service.dispatch(
        "DEMO-01",
        "HAUL",
        None,
        objective={"stops": [{"zone": "DUMP_ZONE", "action": "DUMP", "dwell_s": 0}]},
    )
    route = service._program_motion_locked("DEMO-01")["route"]
    assert task["status"] == "HAULING"
    assert route["goal"] == "DUMP_ZONE"
    assert route["waypoint_count"] >= 3
