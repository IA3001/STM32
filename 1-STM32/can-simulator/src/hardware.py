"""通过 ControlCAN 收发报文，可选用 STM32 串口回执确认。"""

from contextlib import contextmanager
import ctypes as ct
import os
import re
import time


DEVICE_TYPE = 4
DEVICE_INDEX = 0
CAN_CHANNEL = 0
MAX_HEARTBEAT_LINE_BYTES = 320
HEARTBEAT = re.compile(rb"heartbeat can_rx=(\d+) ambient_cmds=(\d+) last_ambient=(none|[0-9A-F]{8}#[0-9A-F]{2})\r?\n")
EXTENDED_HEARTBEAT = re.compile(
    rb"heartbeat can_rx=(\d+) ambient_cmds=(\d+) motor_cmds=(\d+) actuator_cmds=(\d+) "
    rb"(?:alarm=(?P<alarm>0|1) )?last_frame=(?P<last_frame>none|[0-9A-F]{8}#(?:[0-9A-F]{2}|[0-9A-F]{6}|[0-9A-F]{8}))"
    rb"(?: motor_armed=(?P<motor_armed>0|1) safety_hold=(?P<safety_hold>0|1)"
    rb" left=(?P<left>-?\d+) right=(?P<right>-?\d+) beeper=(?P<beeper>0|1)"
    rb" mode=(?P<mode>IDLE|LOAD|DUMP|ALARM)(?: motion_only=(?P<motion_only>0|1))?)?"
    rb"(?: buzzer_cmds=(?P<buzzer_cmds>\d+) buzzer_enabled=(?P<buzzer_enabled>0|1)"
    rb" buzzer_active=(?P<buzzer_active>0|1) buzzer_alarm_active=(?P<buzzer_alarm_active>0|1))?\r?\n"
)


class CanConfig(ct.Structure):
    _fields_ = [
        ("acceptance_code", ct.c_uint32), ("acceptance_mask", ct.c_uint32),
        ("reserved", ct.c_uint32), ("filter_mode", ct.c_uint8),
        ("timing0", ct.c_uint8), ("timing1", ct.c_uint8), ("mode", ct.c_uint8),
    ]


class CanFrame(ct.Structure):
    _fields_ = [
        ("id", ct.c_uint32), ("timestamp", ct.c_uint32),
        ("time_flag", ct.c_uint8), ("send_type", ct.c_uint8),
        ("remote", ct.c_uint8), ("extended", ct.c_uint8), ("length", ct.c_uint8),
        ("data", ct.c_uint8 * 8), ("reserved", ct.c_uint8 * 3),
    ]


class DeviceCloseError(RuntimeError):
    """Closing a device failed, possibly while unwinding a failed open."""


@contextmanager
def control_can(dll_path):
    if os.name != "nt" or ct.sizeof(ct.c_void_p) != 8:
        raise RuntimeError("ControlCAN requires 64-bit Python on Windows.")

    dll_path = dll_path.resolve(strict=True)
    with os.add_dll_directory(str(dll_path.parent)):
        driver = ct.WinDLL(str(dll_path))
        number = ct.c_uint32
        signatures = {
            "VCI_OpenDevice": (number, number, number),
            "VCI_CloseDevice": (number, number),
            "VCI_InitCAN": (number, number, number, ct.POINTER(CanConfig)),
            "VCI_StartCAN": (number, number, number),
            "VCI_Transmit": (number, number, number, ct.POINTER(CanFrame), number),
        }
        for name, parameters in signatures.items():
            try:
                function = getattr(driver, name)
            except AttributeError as error:
                raise RuntimeError(f"ControlCAN DLL has no {name} export.") from error
            function.argtypes = parameters
            function.restype = number

        if driver.VCI_OpenDevice(DEVICE_TYPE, DEVICE_INDEX, 0) != 1:
            raise RuntimeError("ControlCAN could not open device type 4, index 0.")
        try:
            # 本次验证的适配器在 500 kbit/s 下使用的 Timing0 和 Timing1。
            config = CanConfig(0, 0xFFFFFFFF, 0, 1, 0x00, 0x1C, 0)
            channel = (DEVICE_TYPE, DEVICE_INDEX, CAN_CHANNEL)
            if driver.VCI_InitCAN(*channel, ct.byref(config)) != 1:
                raise RuntimeError("ControlCAN could not configure channel 0 at 500 kbit/s.")
            if driver.VCI_StartCAN(*channel) != 1:
                raise RuntimeError("ControlCAN could not start channel 0.")
            yield driver
        finally:
            try:
                closed = driver.VCI_CloseDevice(DEVICE_TYPE, DEVICE_INDEX)
            except (OSError, RuntimeError) as error:
                raise DeviceCloseError(f"ControlCAN close failed: {error}") from error
            if closed != 1:
                raise DeviceCloseError("ControlCAN could not close device type 4, index 0.")


class AdapterRejected(RuntimeError):
    """The driver explicitly reported that it did not accept the frame."""


def send_frame(driver, frame_id, payload):
    frame = CanFrame()
    frame.id = frame_id
    frame.send_type = 1  # 单次发送。
    frame.extended = 1
    frame.length = len(payload)
    frame.data[:frame.length] = payload
    if driver.VCI_Transmit(DEVICE_TYPE, DEVICE_INDEX, CAN_CHANNEL, ct.byref(frame), 1) != 1:
        raise AdapterRejected("ControlCAN did not accept the frame.")


@contextmanager
def stm32_console(port_name):
    try:
        from serial import Serial
    except ImportError as error:
        raise RuntimeError("请通过 uv 启动 CAN 测试工具，以加载串口回读依赖 pyserial。") from error

    port = Serial(baudrate=115200, timeout=0.15)
    port.port = port_name
    port.dtr = False
    port.rts = False
    try:
        port.open()
        port.reset_input_buffer()
        yield port
    finally:
        if port.is_open:
            try:
                port.close()
            except (OSError, RuntimeError) as error:
                raise DeviceCloseError(f"STM32 serial close failed: {error}") from error


def read_heartbeat(
    port,
    accept,
    *,
    extended=False,
    detect_version=False,
    reject_boot=False,
    timeout_seconds=3,
    on_poll=None,
):
    deadline = time.monotonic() + timeout_seconds
    pending = bytearray()
    discard_line = False
    legacy = None
    while time.monotonic() < deadline:
        if on_poll is not None and not on_poll():
            return None
        chunk = port.read_until(size=MAX_HEARTBEAT_LINE_BYTES)
        if not chunk:
            if legacy is not None:
                return legacy
            continue
        if not discard_line:
            pending.extend(chunk)
            if len(pending) > MAX_HEARTBEAT_LINE_BYTES:
                pending.clear()
                discard_line = True
        if not chunk.endswith(b"\n"):
            continue
        if discard_line:
            discard_line = False
            continue
        line = bytes(pending)
        pending.clear()
        if reject_boot and line.rstrip(b"\r\n") == b"STM32F103ZET6 boot":
            raise RuntimeError("STM32 rebooted during verification; execution is unknown.")
        if extended or detect_version:
            match = EXTENDED_HEARTBEAT.fullmatch(line)
            if match:
                report = {"can_rx": int(match[1]), "ambient_cmds": int(match[2]),
                          "motor_cmds": int(match[3]), "actuator_cmds": int(match[4]),
                          "last_frame": match.group("last_frame").decode("ascii")}
                for name in ("alarm", "motor_armed", "safety_hold", "beeper", "motion_only",
                             "buzzer_enabled", "buzzer_active", "buzzer_alarm_active"):
                    value = match.group(name)
                    if value is not None:
                        report[name] = bool(int(value))
                for name in ("left", "right", "buzzer_cmds"):
                    value = match.group(name)
                    if value is not None:
                        report[name] = int(value)
                mode = match.group("mode")
                if mode is not None:
                    report["mode"] = mode.decode("ascii")
                if accept(report):
                    return report
        if not extended:
            match = HEARTBEAT.fullmatch(line)
            if match:
                report = {"can_rx": int(match[1]), "ambient_cmds": int(match[2]),
                          "last_ambient": match[3].decode("ascii")}
                if accept(report):
                    if not detect_version:
                        return report
                    # v0.2 紧接旧兼容行输出扩展行；等一轮串口空读再判定为旧版。
                    legacy = report
    return legacy


def find_stm32_port(timeout_seconds=1):
    """Return the first serial port that emits a recognized STM32 heartbeat."""
    try:
        from serial import Serial
        from serial.tools.list_ports import comports
    except ImportError as error:
        raise RuntimeError("请通过 uv 启动 CAN 测试工具，以加载串口回读依赖 pyserial。") from error

    for info in sorted(comports(), key=lambda item: item.device):
        port = None
        try:
            port = Serial(baudrate=115200, timeout=0.15)
            port.port = info.device
            port.dtr = False
            port.rts = False
            port.open()
            port.reset_input_buffer()
            report = read_heartbeat(
                port,
                lambda _: True,
                detect_version=True,
                timeout_seconds=timeout_seconds,
            )
            if report is not None:
                return info.device
        except (OSError, RuntimeError, ValueError):
            pass
        finally:
            if port is not None and port.is_open:
                port.close()
    return None
