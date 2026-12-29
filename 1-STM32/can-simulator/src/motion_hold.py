"""Short-lived permission to repeat one CAN motion command while a button is held."""

from threading import Lock
from time import monotonic
from uuid import uuid4


RENEWAL_SECONDS = 0.35
SEND_INTERVAL_SECONDS = 0.12
RECEIPT_TIMEOUT_SECONDS = 1.5
MOTION_TTL_100MS = 3
MAX_SEND_GAP_SECONDS = 0.25
MOTION_ONLY = 0x02
PARK_PAYLOAD = bytes([MOTION_ONLY, 0, 0, 1])


class MotionHold:
    def __init__(self, throttle, steer):
        self.id = uuid4().hex
        self.throttle = throttle
        self.steer = steer
        self.payload = bytes([MOTION_ONLY, throttle & 0xFF, steer & 0xFF, MOTION_TTL_100MS])
        self.lock = Lock()
        self.deadline = monotonic() + RENEWAL_SECONDS
        self.requested = False
        self.phase = "starting"
        self.transmit_attempted = False
        self.sent = 0
        self.confirmed = 0
        self.firmware = None
        self.error = None
        self.parked = False

    def alive(self):
        return self.phase in ("starting", "holding") and monotonic() < self.deadline

    def update(self, action):
        with self.lock:
            if action == "renew" and self.alive():
                self.requested = True
                self.deadline = monotonic() + RENEWAL_SECONDS
            elif action == "release" and self.phase in ("starting", "holding"):
                self.phase = "parking"
            return self.snapshot()

    def intent(self):
        with self.lock:
            if not self.alive():
                self.phase = "parking"
                return "park"
            return "move" if self.requested else "wait"

    def record_send(self):
        with self.lock:
            self.sent += 1
            if self.phase == "starting":
                self.phase = "holding"

    def record_confirmation(self, count, report):
        with self.lock:
            self.confirmed = count
            self.firmware = report

    def finish(self, error, parked):
        with self.lock:
            self.error = error
            self.parked = parked
            self.phase = "error" if error else "stopped"

    def snapshot(self):
        return dict(id=self.id, phase=self.phase, sent=self.sent, confirmed=self.confirmed,
                    firmware=self.firmware, error=self.error, parked=self.parked)


def confirmed_motion_count(baseline, report, *, sent, confirmed, motion_frame, park_frame):
    """Attribute the latest heartbeat to a prefix of the frames from this sender."""
    if report.get("motor_armed") is not True or report.get("safety_hold") is not False:
        raise RuntimeError("STM32 报告动力已锁定或安全联锁已触发，持续发送已停止。")
    received = (report["can_rx"] - baseline["can_rx"]) & 0xFFFFFFFF
    motor = (report["motor_cmds"] - baseline["motor_cmds"]) & 0xFFFFFFFF
    expected_frame = park_frame if park_frame is not None and received == sent else motion_frame
    if (not confirmed <= received <= sent or received != motor
            or any(report[field] != baseline[field] for field in ("ambient_cmds", "actuator_cmds"))
            or report["last_frame"] != (expected_frame if received else baseline["last_frame"])):
        raise RuntimeError("STM32 动力回读计数或最后一帧不一致，持续发送已停止。")
    if park_frame is not None and received == sent and (report.get("left"), report.get("right")) != (0, 0):
        raise RuntimeError("STM32 尚未确认左右轮输出归零。")
    return received
