"""供命令行和本地网页共用的业务命令。"""

from collections import deque
from contextlib import ExitStack
from pathlib import Path
from threading import Lock, Thread
import time

from hardware import AdapterRejected, DeviceCloseError, control_can, read_heartbeat, send_frame, stm32_console
from motion_hold import (
    MAX_SEND_GAP_SECONDS, MotionHold, PARK_PAYLOAD, RECEIPT_TIMEOUT_SECONDS, SEND_INTERVAL_SECONDS,
    confirmed_motion_count,
)


AMBIENT_FRAME_ID = 0x1ABCDE01
MOTOR_FRAME_ID = 0x1ABCDE02
ACTUATOR_FRAME_ID = 0x1ABCDE03
BUZZER_FRAME_ID = 0x1ABCDE04
BUZZER_FIELDS = ("buzzer_enabled", "buzzer_active", "buzzer_alarm_active")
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


def reserve_transmission():
    HARDWARE_STATE_DIR.mkdir(parents=True, exist_ok=True)
    pending = HARDWARE_STATE_DIR / "can-transmission.pending"
    try:
        pending.touch(exist_ok=False)
    except FileExistsError:
        raise RuntimeError(RECOVERY_MESSAGE) from None
    return pending


class Truck:
    def __init__(self, dll_path=None, verify_port=None):
        self.dll_path = dll_path
        self.verify_port = verify_port
        self.mode = "hardware" if dll_path else "virtual"
        self.state = dict(ambient_light="on", armed=False, throttle=0, steer=0,
                          actuator_mode="IDLE", alarm=False, speed_limit_pct=100,
                          buzzer_enabled=False, buzzer_active=False, buzzer_alarm_active=False)
        self.requested_throttle = 0
        self._alarm_muted = False
        if dll_path is not None:
            self.state = dict.fromkeys(self.state)
        self.lock = Lock()
        self.motion_hold = None

    def status(self):
        with self.lock:
            return {"mode": self.mode, "hold_available": self.dll_path is None or bool(self.verify_port), **self.state}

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

    def set_buzzer(self, enabled):
        if type(enabled) is not bool:
            raise ValueError("enabled must be a boolean.")
        command = f"buzzer {'on' if enabled else 'off'}"
        if not enabled and self.state.get("alarm") and self.state.get("actuator_mode") == "ALARM":
            self._alarm_muted = True
        return self.run(command, BUZZER_FRAME_ID, bytes([enabled]),
                        {"buzzer_enabled": enabled}, "buzzer_cmds")

    def start_hold(self, throttle, steer):
        validate_int(throttle, "throttle", -100, 100)
        validate_int(steer, "steer", -100, 100)
        if throttle == 0:
            raise ValueError("长按前进或后退时，速度设定必须大于 0%。")
        if self.dll_path is not None and not self.verify_port:
            raise RuntimeError("真实设备的长按控制需要 STM32 串口回读。")
        with self.lock:
            if self.hold_active():
                raise RuntimeError("已有长按操作，请先停车并等待回读。")
            if self.dll_path is None and not self.state["armed"]:
                raise RuntimeError("动力未解锁，请先解锁动力。")
            hold = self.motion_hold = MotionHold(throttle, steer)
            started = hold.snapshot()
            try:
                Thread(target=self.run_hold, args=(hold,), daemon=True).start()
            except RuntimeError:
                self.motion_hold = None
                raise
            return started

    def update_hold(self, action, hold_id):
        hold = self.motion_hold
        if hold is None or hold.id != hold_id:
            raise ValueError("这次长按操作已结束。")
        return hold.update(action)

    def hold_active(self):
        return self.motion_hold is not None and self.motion_hold.update("status")["phase"] not in ("stopped", "error")

    def run_hold(self, hold):
        parked = False
        error = "长按操作异常中断。"
        try:
            if self.dll_path is None:
                parked = self.run_virtual_hold(hold)
            else:
                parked = self.run_hardware_hold(hold)
            error = None
        except (OSError, RuntimeError) as cause:
            error = str(cause)
        finally:
            with self.lock:
                if self.dll_path is not None:
                    if parked:
                        self.state.update(armed=hold.firmware["motor_armed"], throttle=0, steer=0)
                    elif error:
                        self.state.update(armed=None, throttle=None, steer=None)
                hold.finish(error, parked)

    def run_virtual_hold(self, hold):
        applied = False
        while True:
            with self.lock:
                intent = hold.intent()
                if intent == "park":
                    if applied:
                        self.apply_virtual(MOTOR_FRAME_ID, dict(throttle=0, steer=0))
                    return applied
                if intent == "move" and not self.state["armed"]:
                    raise RuntimeError("动力已锁定，长按已停止。")
                if intent == "move" and not applied:
                    applied = self.apply_virtual(MOTOR_FRAME_ID, dict(throttle=hold.throttle, steer=hold.steer))
                    hold.record_send()
            time.sleep(0.025)

    def run_hardware_hold(self, hold):
        pending = reserve_transmission()
        safe_to_release = True
        try:
            if (HARDWARE_STATE_DIR / "can-adapter-only.pending").exists():
                raise RuntimeError(RECOVERY_MESSAGE)
            safe_to_release = False
            operation_error = None
            parked = False
            with ExitStack() as devices:
                try:
                    port = devices.enter_context(stm32_console(self.verify_port))
                    port.timeout = 0.025
                    baseline = read_heartbeat(port, lambda _: True, extended=True, reject_boot=True,
                                              on_poll=lambda: hold.intent() != "park")
                    if hold.intent() != "park":
                        if baseline is None:
                            raise RuntimeError("长按控制需要可用的 STM32 扩展心跳。")
                        if baseline.get("motion_only") is not True:
                            raise RuntimeError("当前 STM32 固件不支持保留动力锁的长按控制，请先更新固件。")
                        if baseline.get("safety_hold") is not False:
                            raise RuntimeError("STM32 安全联锁已触发，请先解除联锁。")
                        if baseline.get("motor_armed") is not True:
                            raise RuntimeError("STM32 动力未解锁，请先解锁动力。")
                        driver = devices.enter_context(control_can(self.dll_path))
                        parked = self.transmit_hold(hold, driver, port, baseline)
                except (OSError, RuntimeError) as error:
                    operation_error = error
            safe_to_release = operation_error is None or not hold.transmit_attempted
            if operation_error is not None:
                raise operation_error
            return parked
        finally:
            if safe_to_release:
                pending.unlink(missing_ok=True)

    @staticmethod
    def transmit_hold(hold, driver, port, baseline):
        sent = confirmed = 0
        outstanding = deque()
        last_send = None
        park_frame = None
        motion_frame = f"{MOTOR_FRAME_ID:08X}#{hold.payload.hex().upper()}"

        def poll():
            nonlocal sent, last_send, park_frame
            now = time.monotonic()
            if outstanding and now - outstanding[0] >= RECEIPT_TIMEOUT_SECONDS:
                raise TimeoutError("STM32 长按回读超时，持续发送已停止。")
            if park_frame is not None:
                return True
            if last_send is not None and now - last_send >= MAX_SEND_GAP_SECONDS:
                hold.update("release")
            intent = hold.intent()
            if intent == "wait" or (intent == "move" and last_send is not None
                                    and now - last_send < SEND_INTERVAL_SECONDS):
                return True
            if intent == "park" and not sent:
                return False
            payload = PARK_PAYLOAD if intent == "park" else hold.payload
            hold.transmit_attempted = True
            try:
                send_frame(driver, MOTOR_FRAME_ID, payload)
            except AdapterRejected:
                hold.transmit_attempted = sent > 0
                raise
            sent += 1
            outstanding.append(now)
            last_send = now
            if intent == "park":
                park_frame = f"{MOTOR_FRAME_ID:08X}#{payload.hex().upper()}"
            else:
                hold.record_send()
            return True

        def accept(report):
            nonlocal confirmed
            count = confirmed_motion_count(baseline, report, sent=sent, confirmed=confirmed,
                                           motion_frame=motion_frame, park_frame=park_frame)
            for _ in range(count - confirmed):
                outstanding.popleft()
            if count > confirmed:
                confirmed = count
                hold.record_confirmation(count - int(park_frame is not None and count == sent), report)
            return park_frame is not None and count == sent

        report = read_heartbeat(port, accept, extended=True, reject_boot=True,
                                timeout_seconds=float("inf"), on_poll=poll)
        return report is not None

    def apply_virtual(self, frame_id, changes):
        if frame_id == MOTOR_FRAME_ID and self.state["actuator_mode"] == "ALARM":
            return False
        self.state.update(changes)
        if frame_id == ACTUATOR_FRAME_ID and changes.get("alarm"):
            self._alarm_muted = False
        self.state["buzzer_alarm_active"] = self.state["alarm"]
        self.state["buzzer_active"] = self.state["buzzer_enabled"] or (
            self.state["buzzer_alarm_active"] and not self._alarm_muted
        )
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
            if self.hold_active():
                result.update(ok=False, status="error", error="长按操作正在进行，请先停车。")
                if frame_id == BUZZER_FRAME_ID:
                    result.update({field: self.state[field] for field in BUZZER_FIELDS})
                return result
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
                    report = result["firmware"]
                    if "buzzer_cmds" in report:
                        self.state.update({field: report[field] for field in BUZZER_FIELDS})
                elif frame_id != BUZZER_FRAME_ID:
                    self.state.update(dict.fromkeys(changes))
            fields = BUZZER_FIELDS if frame_id == BUZZER_FRAME_ID else changes
            result.update({field: self.state[field] for field in fields})
        return result

    @staticmethod
    def _validate_firmware_state(frame_id, payload, report):
        """Validate the requested state from a matching firmware receipt."""
        if frame_id == BUZZER_FRAME_ID:
            enabled = payload[0] == 1
            alarm_active = report.get("buzzer_alarm_active")
            if (report.get("buzzer_enabled") is not enabled or alarm_active is None
                    or report.get("buzzer_active") is not (enabled or alarm_active)):
                raise RuntimeError("STM32 蜂鸣器状态回读与命令不一致，执行结果待确认。")
            return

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
        adapter_only = HARDWARE_STATE_DIR / "can-adapter-only.pending"
        reserved = False
        safe_to_release = True
        try:
            pending = reserve_transmission()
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
                        firmware_detected = False

                        def has_required_counter(report):
                            nonlocal firmware_detected
                            firmware_detected = True
                            return counter in report

                        before = read_heartbeat(port, has_required_counter,
                                                extended=extended, detect_version=not extended)
                        if before is None:
                            if firmware_detected and frame_id == BUZZER_FRAME_ID:
                                raise RuntimeError("当前 STM32 固件不支持独立蜂鸣器控制，请更新固件。")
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
                            if counter not in received:
                                return False  # 兼容心跳不含新命令的计数。
                            if all(received.get(field) == before[field] for field in expected):
                                return False  # PB8 等状态可能变化。CAN 证据未更新时继续等待回执。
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
