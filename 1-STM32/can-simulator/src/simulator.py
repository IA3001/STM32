"""供命令行和本地网页共用的业务命令。"""

from contextlib import nullcontext
from threading import Lock
import time

from hardware import control_can, read_heartbeat, send_frame, stm32_console


AMBIENT_FRAME_ID = 0x1ABCDE01
MOTOR_FRAME_ID = 0x1ABCDE02
BITRATE = 500_000


def validate_int(value, name, low, high):
    if type(value) is not int or not low <= value <= high:
        raise ValueError(f"{name} must be an integer in {low}..{high}.")


class Truck:
    def __init__(self, dll_path=None, verify_port=None):
        self.dll_path = dll_path
        self.verify_port = verify_port
        self.mode = "hardware" if dll_path else "virtual"
        self.state = dict(ambient_light="on", armed=False, throttle=0, steer=0)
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
            "adapter_accepted": False,
            "firmware": None,
            "error": None,
        }

        with self.lock:
            if self.dll_path is None:
                result["status"] = "simulated"
                self.state.update(changes)
            else:
                self.send(frame_id, payload, counter, result)
                if result["status"] == "firmware_confirmed":
                    self.state.update(changes)
                else:
                    self.state.update(dict.fromkeys(changes))
            result.update({field: self.state[field] for field in changes})
        return result

    def send(self, frame_id, payload, counter, result):
        extended = frame_id != AMBIENT_FRAME_ID
        frame_field = "last_frame" if extended else "last_ambient"
        try:
            console = stm32_console(self.verify_port) if self.verify_port else nullcontext()
            with control_can(self.dll_path) as driver, console as port:
                if port is not None:
                    before = read_heartbeat(port, lambda _: True, extended=extended)
                    if before is None:
                        raise TimeoutError("No STM32 heartbeat before sending. Check the verification port and firmware version.")

                send_frame(driver, frame_id, payload)
                result["adapter_accepted"] = True
                result["status"] = "adapter_accepted"
                if port is None:
                    # 暂缓关闭设备，为已入队的单次发送帧留出发送时间。
                    time.sleep(0.05)
                    return

                expected_count = (before[counter] + 1) & 0xFFFFFFFF
                expected_frame = f"{frame_id:08X}#{payload.hex().upper()}"
                report = read_heartbeat(port, lambda received: (
                    received[counter] == expected_count and received[frame_field] == expected_frame
                ), extended=extended)
                if report is None:
                    raise TimeoutError("No matching STM32 confirmation. Check the device state, CAN wiring and ACK.")
                result["firmware"] = report
                result["status"] = "firmware_confirmed"
        except (OSError, RuntimeError) as error:
            result["ok"] = False
            result["status"] = "confirmation_failed" if result["adapter_accepted"] else "error"
            result["error"] = str(error)
