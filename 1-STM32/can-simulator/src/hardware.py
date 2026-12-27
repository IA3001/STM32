"""通过 ControlCAN 收发报文，可选用 STM32 串口回执确认。"""

from contextlib import contextmanager
import ctypes as ct
import os
import re
import time


DEVICE_TYPE = 4
DEVICE_INDEX = 0
CAN_CHANNEL = 0
HEARTBEAT = re.compile(rb"heartbeat can_rx=(\d+) ambient_cmds=(\d+) last_ambient=(none|[0-9A-F]{8}#[0-9A-F]{2})\r?\n")
EXTENDED_HEARTBEAT = re.compile(
    rb"heartbeat can_rx=(\d+) ambient_cmds=(\d+) motor_cmds=(\d+) actuator_cmds=(\d+) "
    rb"last_frame=(none|[0-9A-F]{8}#(?:[0-9A-F]{2}|[0-9A-F]{6}|[0-9A-F]{8}))\r?\n"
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
            driver.VCI_CloseDevice(DEVICE_TYPE, DEVICE_INDEX)


def send_frame(driver, frame_id, payload):
    frame = CanFrame()
    frame.id = frame_id
    frame.send_type = 1  # 单次发送。
    frame.extended = 1
    frame.length = len(payload)
    frame.data[:frame.length] = payload
    if driver.VCI_Transmit(DEVICE_TYPE, DEVICE_INDEX, CAN_CHANNEL, ct.byref(frame), 1) != 1:
        raise RuntimeError("ControlCAN did not accept the frame.")


@contextmanager
def stm32_console(port_name):
    try:
        from serial import Serial
    except ImportError as error:
        raise RuntimeError("请通过 uv 启动 CAN 台架，以加载串口回读依赖 pyserial。") from error

    port = Serial(baudrate=115200, timeout=0.15)
    port.port = port_name
    port.dtr = False
    port.rts = False
    with port:
        port.reset_input_buffer()
        yield port


def read_heartbeat(port, accept, *, extended=False):
    pattern = EXTENDED_HEARTBEAT if extended else HEARTBEAT
    deadline = time.monotonic() + 3
    pending = b""
    while time.monotonic() < deadline:
        pending += port.read_until(size=128)
        if not pending.endswith(b"\n") and len(pending) < 128:
            continue
        match = pattern.fullmatch(pending)
        pending = b""
        if match:
            report = {"can_rx": int(match[1]), "ambient_cmds": int(match[2])}
            if extended:
                report.update(motor_cmds=int(match[3]), actuator_cmds=int(match[4]),
                              last_frame=match[5].decode("ascii"))
            else:
                report["last_ambient"] = match[3].decode("ascii")
            if accept(report):
                return report
    return None
