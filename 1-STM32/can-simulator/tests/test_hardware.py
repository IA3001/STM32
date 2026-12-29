from collections import deque
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
import ctypes as ct
from pathlib import Path
from threading import Event
from types import SimpleNamespace

import pytest

import simulator
import motion_hold
from hardware import CanFrame
from simulator import Truck


class FakeBench:
    def __init__(self):
        self.lines = deque()
        self.after_send = []
        self.frames = []
        self.accepted = True
        self.now = 0

    def monotonic(self):
        self.now += 0.1
        return self.now

    def read_until(self, *, size):
        if not self.lines:
            return b""
        chunk = self.lines.popleft()
        if len(chunk) > size:
            self.lines.appendleft(chunk[size:])
        return chunk[:size]

    def reset_input_buffer(self):
        self.lines.clear()

    def VCI_Transmit(self, device_type, index, channel, frame_pointer, count):
        frame = ct.cast(frame_pointer, ct.POINTER(CanFrame)).contents
        self.frames.append((device_type, index, channel, count, frame.id, frame.extended,
                            frame.remote, frame.length, bytes(frame.data[:frame.length])))
        self.lines.extend(self.after_send)
        return int(self.accepted)


@pytest.fixture
def bench(monkeypatch, tmp_path):
    bench = FakeBench()
    monkeypatch.setattr(simulator, "HARDWARE_STATE_DIR", tmp_path / "bench-state", raising=False)

    @contextmanager
    def fake_open(_):
        yield bench

    monkeypatch.setattr(simulator, "control_can", fake_open)
    monkeypatch.setattr(simulator, "stm32_console", fake_open)
    monkeypatch.setattr(simulator.time, "monotonic", bench.monotonic)
    monkeypatch.setattr(simulator.time, "sleep", lambda _: None)
    return bench


def heartbeat(rx, *, ambient=0, motor=0, actuator=0, alarm=False, frame="none",
              armed=False, safety_hold=False, left=0, right=0, beeper=False, mode="IDLE", motion_only=None,
              buzzer=None, buzzer_enabled=False, buzzer_active=False, buzzer_alarm_active=False):
    capability = "" if motion_only is None else f" motion_only={int(motion_only)}"
    if buzzer is not None:
        capability += (f" buzzer_cmds={buzzer} buzzer_enabled={int(buzzer_enabled)}"
                       f" buzzer_active={int(buzzer_active)} buzzer_alarm_active={int(buzzer_alarm_active)}")
    return (f"heartbeat can_rx={rx} ambient_cmds={ambient} motor_cmds={motor} "
            f"actuator_cmds={actuator} alarm={int(alarm)} last_frame={frame} "
            f"motor_armed={int(armed)} safety_hold={int(safety_hold)} left={left} right={right} "
            f"beeper={int(beeper)} mode={mode}{capability}\r\n").encode()


@pytest.mark.parametrize(("command", "can_id", "payload", "report"), [
    (("set_ambient", "off"), 0x1ABCDE01, b"\x00", heartbeat(11, ambient=1, frame="1ABCDE01#00")),
    (("set_motion", True, -60, -50, 3), 0x1ABCDE02, b"\x01\xc4\xce\x03",
     heartbeat(11, motor=1, frame="1ABCDE02#01C4CE03", armed=True, left=-100, right=-10)),
    (("set_actuator", "ALARM", True, 40), 0x1ABCDE03, b"\x03\x01\x28",
     heartbeat(11, actuator=1, alarm=True, frame="1ABCDE03#030128", armed=False, safety_hold=True, mode="ALARM")),
])
def test_extended_serial_confirms_only_matching_frame_and_count(bench, command, can_id, payload, report):
    bench.lines.append(heartbeat(10))
    shorthand = f"{can_id:08X}#{payload.hex().upper()}"
    bench.after_send = [heartbeat(10), report[:40], report[40:]]
    truck = Truck(Path("fake.dll"), "fake-port")
    action, *args = command
    result = getattr(truck, action)(*args)
    assert bench.frames == [(4, 0, 0, 1, can_id, 1, 0, len(payload), payload)]
    assert result["ok"] and result["adapter_accepted"]
    assert result["status"] == "firmware_confirmed"
    assert result["firmware"]["last_frame"] == shorthand


def test_hardware_buzzer_parses_fragmented_receipt_and_ignores_pin_changes_before_confirmation(bench):
    baseline = dict(alarm=True, buzzer=4294967295, buzzer_active=True, buzzer_alarm_active=True,
                    motion_only=True, mode="ALARM", safety_hold=True, frame="1ABCDE04#01", buzzer_enabled=True)
    compatibility = {**baseline, "buzzer": None}
    bench.lines.extend([heartbeat(4294967295, beeper=True, **compatibility),
                        heartbeat(4294967295, beeper=True, **baseline)])
    receipt = heartbeat(0, beeper=False, **(baseline | {"buzzer": 0, "frame": "1ABCDE04#00", "buzzer_enabled": False}))
    bench.after_send = [heartbeat(4294967295, beeper=False, **compatibility),
                        heartbeat(4294967295, beeper=False, **baseline), receipt[:80], receipt[80:]]
    truck = Truck(Path("fake.dll"), "fake-port")
    result = truck.set_buzzer(False)
    assert bench.frames == [(4, 0, 0, 1, 0x1ABCDE04, 1, 0, 1, b"\x00")]
    assert result["status"] == "firmware_confirmed"
    assert result["firmware"]["buzzer_cmds"] == 0
    assert result["firmware"]["beeper"] is False
    assert (result["buzzer_enabled"], result["buzzer_active"], result["buzzer_alarm_active"]) == (False, True, True)
    assert truck.status()["buzzer_active"] is True


def test_hardware_buzzer_rejection_preserves_last_confirmed_snapshot(bench):
    truck = Truck(Path("fake.dll"), "fake-port")
    baseline = heartbeat(0, buzzer=0)
    enabled = heartbeat(1, buzzer=1, frame="1ABCDE04#01", buzzer_enabled=True, buzzer_active=True)
    bench.lines.append(baseline)
    bench.after_send = [enabled]
    assert truck.set_buzzer(True)["status"] == "firmware_confirmed"
    bench.lines.append(enabled)
    bench.after_send = [heartbeat(2, buzzer=2, frame="1ABCDE04#00", buzzer_enabled=True, buzzer_active=True)]
    mismatch = truck.set_buzzer(False)
    assert mismatch["status"] == "confirmation_failed"
    assert mismatch["firmware"] is None
    assert mismatch["buzzer_enabled"] is True and truck.status()["buzzer_active"] is True
    assert truck.set_buzzer(False)["transmit_attempted"] is False
    assert len(bench.frames) == 2


def test_hardware_buzzer_requires_new_heartbeat_when_verifying(bench):
    truck = Truck(Path("fake.dll"), "fake-port")
    bench.lines.append(heartbeat(0))
    result = truck.set_buzzer(True)
    assert not result["ok"] and not result["transmit_attempted"]
    assert "更新固件" in result["error"]
    assert truck.status()["buzzer_active"] is None
    assert bench.frames == []
    bench.lines.append(heartbeat(0))
    bench.after_send = [heartbeat(1, ambient=1, frame="1ABCDE01#00")]
    assert truck.set_ambient("off")["status"] == "firmware_confirmed"


def test_extended_serial_exposes_the_execution_snapshot(bench):
    bench.lines.append(heartbeat(10))
    bench.after_send = [heartbeat(11, motor=1, frame="1ABCDE02#013C0005", armed=True,
                                  left=60, right=60)]
    result = Truck(Path("fake.dll"), "fake-port").set_motion(True, 60, 0, 5)
    assert result["status"] == "firmware_confirmed"
    assert result["firmware"]["motor_armed"] is True
    assert result["firmware"]["safety_hold"] is False
    assert result["firmware"]["left"] == 60 and result["firmware"]["right"] == 60
    assert result["firmware"]["beeper"] is False and result["firmware"]["mode"] == "IDLE"


def test_legacy_serial_compatible_and_counter_wraps(bench):
    bench.lines.append(b"heartbeat can_rx=4294967295 ambient_cmds=4294967295 last_ambient=1ABCDE01#01\r\n")
    bench.after_send = [b"heartbeat can_rx=0 ambient_cmds=0 last_ambient=1ABCDE01#00\r\n"]
    result = Truck(Path("fake.dll"), "fake-port").set_ambient("off")
    assert result["status"] == "firmware_confirmed"
    assert result["firmware"] == {"can_rx": 0, "ambient_cmds": 0, "last_ambient": "1ABCDE01#00"}


def test_hardware_actuator_does_not_leave_an_older_motion_snapshot(bench):
    truck = Truck(Path("fake.dll"), "fake-port")
    bench.lines.append(heartbeat(0))
    bench.after_send = [heartbeat(1, motor=1, frame="1ABCDE02#013C0005", armed=True, left=60, right=60)]
    assert truck.set_motion(True, 60, 0, 5)["status"] == "firmware_confirmed"
    assert truck.status()["armed"] is True

    bench.lines.append(heartbeat(1, motor=1, frame="1ABCDE02#013C0005"))
    bench.after_send = [heartbeat(2, motor=1, actuator=1, alarm=True, frame="1ABCDE03#030128", armed=False, safety_hold=True, mode="ALARM")]
    assert truck.set_actuator("ALARM", True, 40)["status"] == "firmware_confirmed"
    assert truck.status()["armed"] is None
    assert truck.status()["throttle"] is None
    assert truck.status()["actuator_mode"] == "ALARM"


@pytest.mark.parametrize("intervening", [
    heartbeat(11, actuator=1, frame="1ABCDE03#010064"),  # traffic from another sender
    heartbeat(0),  # reset, followed by a potentially stale report
    b"STM32F103ZET6 boot\r\n",  # observed reset even before the first heartbeat
    heartbeat(12, motor=1, frame="1ABCDE02#00000001"),  # target count alone matches
])
def test_counter_discontinuity_cannot_be_repaired_by_later_matching_heartbeat(bench, intervening):
    bench.lines.append(heartbeat(10))
    bench.after_send = [intervening, heartbeat(11, motor=1, frame="1ABCDE02#00000001")]
    result = Truck(Path("fake.dll"), "fake-port").set_motion(False, 0, 0, 1)
    assert result["status"] == "confirmation_failed" and result["adapter_accepted"]
    assert result["firmware"] is None and result["transmit_attempted"]


def test_late_receipt_cannot_confirm_retry_even_in_a_new_truck(bench):
    def new_client():
        return Truck(Path("fake.dll"), "fake-port")

    bench.lines.append(heartbeat(10))
    bench.after_send = []
    first = new_client().set_motion(False, 0, 0, 1)
    assert first["status"] == "confirmation_failed" and first["adapter_accepted"]
    assert first["firmware"] is None

    # The old frame's execution was not yet visible when the retry would sample a baseline.
    bench.lines.append(heartbeat(10))
    bench.after_send = [heartbeat(11, motor=1, frame="1ABCDE02#00000001")]
    retry = new_client().set_motion(False, 0, 0, 1)
    assert retry["status"] == "error" and not retry["adapter_accepted"]
    assert not retry["transmit_attempted"] and retry["firmware"] is None
    assert len(bench.frames) == 1


def test_explicit_recovery_establishes_fresh_baseline(bench, tmp_path):
    truck = Truck(Path("fake.dll"), "fake-port")
    bench.lines.append(heartbeat(21, ambient=3, frame="1ABCDE01#01"))
    assert truck.set_ambient("off")["status"] == "confirmation_failed"

    # Late execution followed by a zero heartbeat is not, on its own, permission to resume.
    bench.lines.extend((heartbeat(22, ambient=4, frame="1ABCDE01#00"), heartbeat(0)))
    blocked = truck.set_actuator("IDLE", False, 100)
    assert not blocked["transmit_attempted"] and len(bench.frames) == 1

    # Emulate the documented operator boundary: both devices reset, stale serial data gone.
    bench.reset_input_buffer()
    bench.lines.append(heartbeat(0))
    (tmp_path / "bench-state" / "can-transmission.pending").unlink()
    bench.after_send = [heartbeat(1, ambient=1, frame="1ABCDE01#00")]
    restored = Truck(Path("fake.dll"), "fake-port").set_ambient("off")
    assert restored["status"] == "firmware_confirmed"
    assert restored["firmware"]["can_rx"] == 1 and len(bench.frames) == 2


def test_adapter_acceptance_is_not_confirmation(bench):
    result = Truck(Path("fake.dll")).set_motion(False, 0, 0, 1)
    assert result["ok"] and result["adapter_accepted"] and result["status"] == "adapter_accepted"
    assert result["transmit_attempted"] and result["firmware"] is None and result["armed"] is None

    bench.lines.append(heartbeat(10))
    bench.after_send = [heartbeat(11, motor=1, frame="1ABCDE02#00000001")]
    result = Truck(Path("fake.dll"), "fake-port").set_motion(False, 0, 0, 1)
    assert result["status"] == "error" and not result["transmit_attempted"]
    assert len(bench.frames) == 1


def test_unchanged_motion_counter_is_not_confirmation(bench):
    bench.lines.append(heartbeat(10, motor=1, frame="1ABCDE02#00000001"))
    bench.after_send = [heartbeat(11, motor=1, frame="1ABCDE02#00000001")]
    result = Truck(Path("fake.dll"), "fake-port").set_motion(False, 0, 0, 1)
    assert not result["ok"] and result["adapter_accepted"] and result["status"] == "confirmation_failed"
    assert result["transmit_attempted"] and result["firmware"] is None and result["armed"] is None


def test_rejection_holds_exclusivity_until_both_devices_close(bench, monkeypatch):
    bench.accepted = False
    bench.lines.append(heartbeat(0))
    adapter_closing = Event()
    allow_close = Event()
    activity = []

    @contextmanager
    def open_adapter(_):
        activity.append("adapter opened")
        first = len(activity) == 1
        try:
            yield bench
        finally:
            if first:
                adapter_closing.set()
                assert allow_close.wait(timeout=5)
            activity.append("adapter closed")

    @contextmanager
    def open_serial(_):
        activity.append("serial opened")
        try:
            yield bench
        finally:
            activity.append("serial closed")

    monkeypatch.setattr(simulator, "control_can", open_adapter)
    monkeypatch.setattr(simulator, "stm32_console", open_serial)
    first = Truck(Path("fake.dll"), "fake-port")
    second = Truck(Path("fake.dll"), "fake-port")
    with ThreadPoolExecutor(max_workers=1) as executor:
        pending = executor.submit(first.set_ambient, "off")
        try:
            assert adapter_closing.wait(timeout=5)
            retry = second.set_ambient("off")
            assert retry["status"] == "error" and not retry["transmit_attempted"]
            assert activity == ["adapter opened", "serial opened", "serial closed"]
            assert len(bench.frames) == 1
        finally:
            allow_close.set()
        rejected = pending.result(timeout=5)
    assert rejected["status"] == "error" and rejected["transmit_attempted"]
    assert not rejected["adapter_accepted"] and rejected["firmware"] is None
    assert activity[-1] == "adapter closed"

    bench.accepted = True
    bench.lines.append(heartbeat(0))
    bench.after_send = [heartbeat(1, ambient=1, frame="1ABCDE01#00")]
    assert second.set_ambient("off")["status"] == "firmware_confirmed"
    assert len(bench.frames) == 2


@pytest.mark.parametrize("phase", ["before_send", "rejected", "confirmed"])
@pytest.mark.parametrize("device", ["adapter", "serial"])
def test_close_failure_keeps_hardware_paused(bench, monkeypatch, phase, device):
    activity = []

    def open_device(name):
        @contextmanager
        def open_context(_):
            activity.append(f"{name} opened")
            try:
                yield bench
            finally:
                activity.append(f"{name} close attempted")
                if name == device:
                    raise OSError(f"{name} could not close")
        return open_context

    monkeypatch.setattr(simulator, "control_can", open_device("adapter"))
    monkeypatch.setattr(simulator, "stm32_console", open_device("serial"))
    bench.accepted = phase != "rejected"
    if phase != "before_send":
        bench.lines.append(heartbeat(0))
    if phase == "confirmed":
        bench.after_send = [heartbeat(1, ambient=1, frame="1ABCDE01#00")]

    result = Truck(Path("fake.dll"), "fake-port").set_ambient("off")
    assert result["status"] == ("confirmation_failed" if phase == "confirmed" else "error")
    assert result["transmit_attempted"] == (phase != "before_send")
    assert result["adapter_accepted"] == (phase == "confirmed")
    assert result["firmware"] is None and f"{device} could not close" in result["error"]
    retry = Truck(Path("fake.dll"), "fake-port").set_ambient("off")
    assert not retry["transmit_attempted"]
    assert activity == ["adapter opened", "serial opened", "serial close attempted", "adapter close attempted"]


@pytest.mark.parametrize("device", ["adapter", "serial"])
def test_open_failure_without_transmission_allows_retry(bench, monkeypatch, device):
    target = "control_can" if device == "adapter" else "stm32_console"

    @contextmanager
    def fail_open(_):
        raise OSError(f"{device} could not open")
        yield

    truck = Truck(Path("fake.dll"), "fake-port")
    with monkeypatch.context() as patch:
        patch.setattr(simulator, target, fail_open)
        result = truck.set_ambient("off")
    assert result["status"] == "error" and not result["transmit_attempted"]
    assert result["firmware"] is None and not bench.frames

    bench.lines.append(heartbeat(0))
    bench.after_send = [heartbeat(1, ambient=1, frame="1ABCDE01#00")]
    assert truck.set_ambient("off")["status"] == "firmware_confirmed"


@pytest.mark.parametrize("failure", [KeyboardInterrupt, OSError])
def test_interrupted_or_unknown_transmission_keeps_hardware_paused(bench, monkeypatch, failure):
    opens = []

    @contextmanager
    def open_adapter(_):
        opens.append("opened")
        try:
            yield bench
        finally:
            opens.append("closed")

    def fail_transmit(*args):
        raise failure("no driver result")

    monkeypatch.setattr(simulator, "control_can", open_adapter)
    monkeypatch.setattr(bench, "VCI_Transmit", fail_transmit)
    truck = Truck(Path("fake.dll"))
    if failure is KeyboardInterrupt:
        with pytest.raises(KeyboardInterrupt):
            truck.set_ambient("off")
    else:
        result = truck.set_ambient("off")
        assert result["status"] == "error" and result["transmit_attempted"]
        assert not result["adapter_accepted"] and result["firmware"] is None
    retry = Truck(Path("fake.dll")).set_ambient("off")
    assert not retry["transmit_attempted"] and opens == ["opened", "closed"]


def test_adapter_rejection_is_not_acceptance(bench):
    bench.accepted = False
    result = Truck(Path("fake.dll")).set_ambient("off")
    assert not result["ok"] and not result["adapter_accepted"] and result["status"] == "error"
    assert result["transmit_attempted"]


@pytest.mark.parametrize(("baseline", "message"), [
    (heartbeat(10, armed=True), "请先更新固件"),
    (heartbeat(10, motion_only=True), "动力未解锁"),
    (heartbeat(10, motion_only=True, safety_hold=True, mode="ALARM"), "安全联锁已触发"),
])
def test_hardware_hold_requires_capability_and_live_unlock_before_any_transmit(bench, baseline, message):
    bench.lines.append(baseline)
    truck = Truck(Path("fake.dll"), "fake-port")
    hold = motion_hold.MotionHold(40, 0)
    hold.update("renew")
    truck.run_hold(hold)
    result = hold.update("status")
    assert result["phase"] == "error" and message in result["error"]
    assert not bench.frames
    assert not (simulator.HARDWARE_STATE_DIR / "can-transmission.pending").exists()


@pytest.mark.parametrize("failure", [None, "unexpected-frame", "missing-heartbeat", "locked"])
def test_hardware_hold_reuses_transport_checks_batches_and_stops(bench, monkeypatch, tmp_path, failure):
    def clock():
        return bench.now

    monkeypatch.setattr(simulator, "time", SimpleNamespace(monotonic=clock))
    monkeypatch.setattr(motion_hold, "monotonic", clock)
    hold = motion_hold.MotionHold(40, 0)
    marker = tmp_path / "bench-state" / "can-transmission.pending"

    def report(count, payload=None, *, left=40, armed=True):
        return dict(can_rx=(0xFFFFFFFF + count) & 0xFFFFFFFF, motor_cmds=count,
                    ambient_cmds=0, actuator_cmds=0, safety_hold=False, motor_armed=armed, motion_only=True,
                    last_frame="none" if payload is None else f"1ABCDE02#{payload.hex().upper()}",
                    left=left, right=left)

    def read_heartbeat(_port, accept, *, on_poll, **_):
        assert marker.is_file()
        if not bench.frames:
            baseline = report(0, left=0)
            if accept(baseline):
                return baseline
        for _ in range(9):
            hold.update("renew")
            assert on_poll()
            bench.now += 0.125
        assert len(bench.frames) == 9
        if failure == "missing-heartbeat":
            bench.now = 1.6
            on_poll()
            pytest.fail("expected stale firmware evidence to end the hold")
        if failure == "unexpected-frame":
            accept(report(9, b"\x01\x1E\x00\x03"))
            pytest.fail("expected the wrong frame to end the hold")
        if failure == "locked":
            accept(report(9, hold.payload, left=0, armed=False))
            pytest.fail("expected lock readback to end the hold")
        assert not accept(report(8, hold.payload))
        assert hold.update("status")["confirmed"] == 8
        hold.update("release")
        assert on_poll()
        hold.update("renew")
        assert on_poll()
        assert not accept(report(9, hold.payload))
        assert len(bench.frames) == 10
        parked = report(10, motion_hold.PARK_PAYLOAD, left=0)
        assert accept(parked)
        return parked

    monkeypatch.setattr(simulator, "read_heartbeat", read_heartbeat)
    truck = Truck(Path("fake.dll"), "fake-port")
    truck.run_hold(hold)
    result = hold.update("status")
    assert [frame[-1] for frame in bench.frames[:9]] == [b"\x02\x28\x00\x03"] * 9
    if failure:
        assert result["phase"] == "error" and not result["parked"]
        assert len(bench.frames) == 9 and marker.is_file()
        assert not truck.set_motion(False, 0, 0, 1)["transmit_attempted"]
    else:
        assert result["phase"] == "stopped" and result["parked"]
        assert result["sent"] == result["confirmed"] == 9
        assert not marker.exists()
        assert bench.frames[-1][-1] == b"\x02\x00\x00\x01"
        assert truck.status()["throttle"] == 0
