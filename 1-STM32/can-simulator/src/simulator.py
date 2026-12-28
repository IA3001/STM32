"""供命令行和本地网页共用的业务命令。"""

from contextlib import ExitStack
from pathlib import Path
from threading import Lock
import time

from hardware import AdapterRejected, DeviceCloseError, control_can, read_heartbeat, send_frame, stm32_console


AMBIENT_FRAME_ID = 0x1ABCDE01
MOTOR_FRAME_ID = 0x1ABCDE02
ACTUATOR_FRAME_ID = 0x1ABCDE03
ACTUATOR_MODES = ("IDLE", "LOAD", "DUMP", "ALARM")
BITRATE = 500_000
HARDWARE_STATE_DIR = Path(__file__).resolve().parents[1] / ".runtime"
RECOVERY_MESSAGE = (
    "No frame sent: the hardware bench has an unresolved transmission (or is busy). "
    "Do not retry until the adapter and STM32 are reset and the receipt baseline is re-established; see the CAN bench README."
)


def validate_int(value, name, low, high):
    if type(value) is not int or not low <= value <= high:
        raise ValueError(f"{name} must be an integer in {low}..{high}.")


class Truck:
    def __init__(self, dll_path=None, verify_port=None):
        self.dll_path = dll_path
        self.verify_port = verify_port
        self.mode = "hardware" if dll_path else "virtual"
        self.state = dict(ambient_light="on", armed=False, throttle=0, steer=0,
                          actuator_mode="IDLE", alarm=False, speed_limit_pct=100)
        self.requested_throttle = 0
        if dll_path is not None:
            self.state = dict.fromkeys(self.state)
        self.lock = Lock()

    def status(self):
        with self.lock:
            return {"mode": self.mode, **self.state}

    def set_ambient(self, state):
        if state not in ("on", "off"):
            raise ValueError("Ambient state must be 'on' or 'off'.")
        return self.run(f"ambient {state}", AMBIENT_FRAME_ID, bytes([state == "on"]),
                        {"ambient_light": state}, "ambient_cmds")

    def set_motion(self, armed, throttle, steer, ttl_100ms):
        if type(armed) is not bool:
            raise ValueError("armed must be a boolean.")
        validate_int(throttle, "throttle", -100, 100)
        validate_int(steer, "steer", -100, 100)
        validate_int(ttl_100ms, "ttl_100ms", 1, 20)
        payload = bytes([armed, throttle & 0xFF, steer & 0xFF, ttl_100ms])
        command = f"motion {'armed' if armed else 'locked'} throttle={throttle} steer={steer} ttl={ttl_100ms}"
        return self.run(command, MOTOR_FRAME_ID, payload,
                        dict(armed=armed, throttle=throttle if armed else 0, steer=steer if armed else 0),
                        "motor_cmds")

    def set_actuator(self, actuator_mode, alarm, speed_limit_pct):
        if actuator_mode not in ACTUATOR_MODES:
            raise ValueError("actuator_mode must be IDLE, LOAD, DUMP or ALARM.")
        if type(alarm) is not bool:
            raise ValueError("alarm must be a boolean.")
        validate_int(speed_limit_pct, "speed_limit_pct", 20, 100)
        payload = bytes([ACTUATOR_MODES.index(actuator_mode), alarm, speed_limit_pct])
        command = f"actuator mode={actuator_mode} alarm={'on' if alarm else 'off'} speed_limit={speed_limit_pct}"
        return self.run(command, ACTUATOR_FRAME_ID, payload,
                        dict(actuator_mode=actuator_mode, alarm=alarm, speed_limit_pct=speed_limit_pct),
                        "actuator_cmds")

    def apply_virtual(self, frame_id, changes):
        if frame_id == MOTOR_FRAME_ID and self.state["actuator_mode"] == "ALARM":
            return False
        self.state.update(changes)
        if frame_id == MOTOR_FRAME_ID:
            self.requested_throttle = changes["throttle"]
        elif frame_id == ACTUATOR_FRAME_ID and changes["actuator_mode"] == "ALARM":
            self.requested_throttle = 0
            self.state.update(armed=False, throttle=0, steer=0)
        limit = self.state["speed_limit_pct"]
        self.state["throttle"] = max(-limit, min(limit, self.requested_throttle))
        return True

    def run(self, command, frame_id, payload, changes, counter):
        frame_hex = payload.hex().upper()
        result = {
            "ok": True,
            "mode": self.mode,
            "command": command,
            "frame": {
                "id": f"{frame_id:08X}", "extended": True,
                "bitrate": BITRATE, "dlc": len(payload), "data": frame_hex,
            },
            "transmit_attempted": False,
            "adapter_accepted": False,
            "firmware": None,
            "error": None,
        }

        with self.lock:
            if self.dll_path is None:
                if self.apply_virtual(frame_id, changes):
                    result["status"] = "simulated"
                else:
                    result.update(ok=False, status="error", error="SafetyHold rejects motion; leave ALARM mode first.")
            else:
                self.send(frame_id, payload, counter, result)
                if frame_id == ACTUATOR_FRAME_ID and result["adapter_accepted"]:
                    # 限速和联锁都可能改变动力；心跳不是实时动力遥测。
                    self.state.update(armed=None, throttle=None, steer=None)
                if result["status"] == "firmware_confirmed":
                    self.state.update(changes)
                else:
                    self.state.update(dict.fromkeys(changes))
            result.update({field: self.state[field] for field in changes})
        return result

    @staticmethod
    def _validate_firmware_state(frame_id, payload, report):
        """Validate stable state fields when the firmware exposes the v0.2 heartbeat."""
        if "motor_armed" not in report and "mode" not in report:
            return

        if frame_id == MOTOR_FRAME_ID:
            armed = payload[0] == 1
            if report.get("motor_armed") is not None and report["motor_armed"] != armed:
                raise RuntimeError("STM32 motor state diverged from the requested CarEnable flag; execution is unknown.")
            if report.get("safety_hold") is True:
                raise RuntimeError("STM32 kept SafetyHold while confirming a motor frame; execution is unknown.")
            if not armed:
                for field in ("left", "right"):
                    if report.get(field) not in (None, 0):
                        raise RuntimeError("STM32 reported non-zero wheel output after motor lock; execution is unknown.")
            return

        if frame_id == ACTUATOR_FRAME_ID:
            mode = ACTUATOR_MODES[payload[0]]
            alarm = payload[1] == 1
            if report.get("mode") is not None and report["mode"] != mode:
                raise RuntimeError("STM32 actuator mode diverged from the requested mode; execution is unknown.")
            if report.get("alarm") is not None and report["alarm"] != alarm:
                raise RuntimeError("STM32 alarm state diverged from the requested state; execution is unknown.")
            if mode == "ALARM":
                if report.get("safety_hold") is not None and report["safety_hold"] is not True:
                    raise RuntimeError("STM32 did not assert SafetyHold for ALARM; execution is unknown.")
                if report.get("motor_armed") is not None and report["motor_armed"] is not False:
                    raise RuntimeError("STM32 did not lock the motor for ALARM; execution is unknown.")
                for field in ("left", "right"):
                    if report.get(field) not in (None, 0):
                        raise RuntimeError("STM32 reported non-zero wheel output during ALARM; execution is unknown.")
            elif report.get("safety_hold") is True:
                raise RuntimeError("STM32 kept SafetyHold after leaving ALARM; execution is unknown.")

    def send(self, frame_id, payload, counter, result):
        extended = frame_id != AMBIENT_FRAME_ID
        pending = HARDWARE_STATE_DIR / "can-transmission.pending"
        adapter_only = HARDWARE_STATE_DIR / "can-adapter-only.pending"
        reserved = False
        safe_to_release = True
        try:
            HARDWARE_STATE_DIR.mkdir(parents=True, exist_ok=True)
            try:
                pending.touch(exist_ok=False)
            except FileExistsError:
                raise RuntimeError(RECOVERY_MESSAGE) from None
            reserved = True
            if self.verify_port and adapter_only.exists():
                raise RuntimeError(RECOVERY_MESSAGE)

            safe_to_release = False
            operation_error = None
            with ExitStack() as devices:
                try:
                    driver = devices.enter_context(control_can(self.dll_path))
                    port = devices.enter_context(stm32_console(self.verify_port)) if self.verify_port else None
                    if port is not None:
                        before = read_heartbeat(port, lambda _: True, extended=extended, detect_version=not extended)
                        if before is None:
                            raise TimeoutError("No STM32 heartbeat before sending. Check the verification port and firmware version.")
                        extended = "last_frame" in before
                        frame_field = "last_frame" if extended else "last_ambient"

                    result["transmit_attempted"] = True
                    send_frame(driver, frame_id, payload)
                    result["adapter_accepted"] = True
                    result["status"] = "adapter_accepted"
                    if port is None:
                        # 仅为已入队的帧留出发送时间，不是执行或队列排空的证据。
                        time.sleep(0.05)
                        adapter_only.touch()
                    else:
                        expected = {
                            counter: (before[counter] + 1) & 0xFFFFFFFF,
                            "can_rx": (before["can_rx"] + 1) & 0xFFFFFFFF,
                            frame_field: f"{frame_id:08X}#{payload.hex().upper()}",
                        }

                        def matches(received):
                            if received == before:
                                return False  # 同一基线的周期心跳，不是执行回执。
                            if any(received.get(field) != value for field, value in expected.items()):
                                raise RuntimeError("STM32 receipt counters or frame diverged; execution is unknown.")
                            Truck._validate_firmware_state(frame_id, payload, received)
                            return True

                        report = read_heartbeat(port, matches, extended=extended, reject_boot=True)
                        if report is None:
                            raise TimeoutError("No matching STM32 receipt; execution is unknown. Further hardware sends are paused.")
                        result["firmware"] = report
                except (OSError, RuntimeError) as error:
                    # 先完成设备关闭，再决定发送错误是否允许解除独占。
                    operation_error = error
            if operation_error is not None:
                safe_to_release = isinstance(operation_error, AdapterRejected) or (
                    not result["transmit_attempted"] and not isinstance(operation_error, DeviceCloseError)
                )
                raise operation_error
            pending.unlink()
            if result["firmware"] is not None:
                result["status"] = "firmware_confirmed"
        except (OSError, RuntimeError) as error:
            result["ok"] = False
            result["status"] = "confirmation_failed" if result["adapter_accepted"] else "error"
            result["firmware"] = None
            result["error"] = str(error)
            if reserved and safe_to_release:
                try:
                    pending.unlink(missing_ok=True)
                except OSError as release_error:
                    result["error"] += f" Could not release the hardware bench marker: {release_error}"
