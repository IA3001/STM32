from collections import deque
from contextlib import contextmanager
import ctypes as ct
from pathlib import Path

import pytest

import simulator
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
        return self.lines.popleft() if self.lines else b""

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


def heartbeat(rx, *, ambient=0, motor=0, actuator=0, frame="none"):
    return (f"heartbeat can_rx={rx} ambient_cmds={ambient} motor_cmds={motor} "
            f"actuator_cmds={actuator} last_frame={frame}\r\n").encode()


@pytest.mark.parametrize(("command", "can_id", "payload", "report"), [
    (("set_ambient", "off"), 0x1ABCDE01, b"\x00", heartbeat(11, ambient=1, frame="1ABCDE01#00")),
    (("set_motion", True, -60, -50, 3), 0x1ABCDE02, b"\x01\xc4\xce\x03",
     heartbeat(11, motor=1, frame="1ABCDE02#01C4CE03")),
    (("set_actuator", "ALARM", True, 40), 0x1ABCDE03, b"\x03\x01\x28",
     heartbeat(11, actuator=1, frame="1ABCDE03#030128")),
])
def test_extended_serial_confirms_only_matching_frame_and_count(bench, command, can_id, payload, report):
    bench.lines.append(heartbeat(10))
    shorthand = f"{can_id:08X}#{payload.hex().upper()}"
    bench.after_send = [heartbeat(10, frame=shorthand), heartbeat(11, ambient=1, motor=1, actuator=1,
                                                             frame="1ABCDE03#010064"), report[:40], report[40:]]
    truck = Truck(Path("fake.dll"), "fake-port")
    action, *args = command
    result = getattr(truck, action)(*args)
    assert bench.frames == [(4, 0, 0, 1, can_id, 1, 0, len(payload), payload)]
    assert result["ok"] and result["adapter_accepted"]
    assert result["status"] == "firmware_confirmed"
    assert result["firmware"]["last_frame"] == shorthand


def test_legacy_serial_compatible_and_counter_wraps(bench):
    bench.lines.append(b"heartbeat can_rx=4294967295 ambient_cmds=4294967295 last_ambient=1ABCDE01#01\r\n")
    bench.after_send = [b"heartbeat can_rx=0 ambient_cmds=0 last_ambient=1ABCDE01#00\r\n"]
    result = Truck(Path("fake.dll"), "fake-port").set_ambient("off")
    assert result["status"] == "firmware_confirmed"
    assert result["firmware"] == {"can_rx": 0, "ambient_cmds": 0, "last_ambient": "1ABCDE01#00"}


def test_hardware_actuator_does_not_leave_an_older_motion_snapshot(bench):
    truck = Truck(Path("fake.dll"), "fake-port")
    bench.lines.append(heartbeat(0))
    bench.after_send = [heartbeat(1, motor=1, frame="1ABCDE02#013C0005")]
    assert truck.set_motion(True, 60, 0, 5)["status"] == "firmware_confirmed"
    assert truck.status()["armed"] is True

    bench.lines.append(heartbeat(1, motor=1, frame="1ABCDE02#013C0005"))
    bench.after_send = [heartbeat(2, motor=1, actuator=1, frame="1ABCDE03#030128")]
    assert truck.set_actuator("ALARM", True, 40)["status"] == "firmware_confirmed"
    assert truck.status()["armed"] is None
    assert truck.status()["throttle"] is None
    assert truck.status()["actuator_mode"] == "ALARM"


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


def test_adapter_rejection_is_not_acceptance(bench):
    bench.accepted = False
    result = Truck(Path("fake.dll")).set_ambient("off")
    assert not result["ok"] and not result["adapter_accepted"] and result["status"] == "error"
    assert result["transmit_attempted"]
