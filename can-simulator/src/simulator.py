"""Business commands shared by the CLI and local web interface."""

from contextlib import nullcontext
from threading import Lock
import time

from hardware import control_can, read_heartbeat, send_frame, stm32_console


AMBIENT_FRAME_ID = 0x1ABCDE01
BITRATE = 500_000


class Truck:
    def __init__(self, dll_path=None, verify_port=None):
        self.dll_path = dll_path
        self.verify_port = verify_port
        self.mode = "hardware" if dll_path else "virtual"
        self.ambient_light = "on" if self.mode == "virtual" else None
        self.lock = Lock()

    def status(self):
        with self.lock:
            return {"mode": self.mode, "ambient_light": self.ambient_light}

    def set_ambient(self, state):
        if state not in ("on", "off"):
            raise ValueError("Ambient state must be 'on' or 'off'.")

        data = int(state == "on")
        result = {
            "ok": True,
            "mode": self.mode,
            "command": f"ambient {state}",
            "frame": {
                "id": f"{AMBIENT_FRAME_ID:08X}", "extended": True,
                "bitrate": BITRATE, "dlc": 1, "data": f"{data:02X}",
            },
            "adapter_accepted": False,
            "firmware": None,
            "error": None,
        }

        with self.lock:
            if self.dll_path is None:
                result["status"] = "simulated"
                self.ambient_light = state
            else:
                self.ambient_light = None
                self.send_ambient(data, result)
                if result["status"] == "firmware_confirmed":
                    self.ambient_light = state
            result["ambient_light"] = self.ambient_light
        return result

    def send_ambient(self, data, result):
        try:
            console = stm32_console(self.verify_port) if self.verify_port else nullcontext()
            with control_can(self.dll_path) as driver, console as port:
                if port is not None:
                    before = read_heartbeat(port, lambda _: True)
                    if before is None:
                        raise TimeoutError("No STM32 heartbeat before sending. Check the verification port.")

                send_frame(driver, AMBIENT_FRAME_ID, data)
                result["adapter_accepted"] = True
                result["status"] = "adapter_accepted"
                if port is None:
                    # Keep the device open briefly for the queued single-shot frame.
                    time.sleep(0.05)
                    return

                expected_count = (before["ambient_cmds"] + 1) & 0xFFFFFFFF
                expected_frame = f"{AMBIENT_FRAME_ID:08X}#{data:02X}"
                report = read_heartbeat(port, lambda received: (
                    received["ambient_cmds"] == expected_count and received["last_ambient"] == expected_frame
                ))
                if report is None:
                    raise TimeoutError("No matching STM32 confirmation. Check CAN wiring and ACK.")
                result["firmware"] = report
                result["status"] = "firmware_confirmed"
        except (OSError, RuntimeError) as error:
            result["ok"] = False
            result["status"] = "confirmation_failed" if result["adapter_accepted"] else "error"
            result["error"] = str(error)
