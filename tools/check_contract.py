#!/usr/bin/env python3
"""跨端协议契约校验。

核对 docs/smartmine-contract.md（Issue #2 的单一事实来源）是否与下列来源一致：
  * Spec #1 规定的属性、命令、CAN 帧、任务状态、事件枚举；
  * v0.1 已实现的 AmbientStrip 接口（docs/ambient-strip.md 与 1-STM32 固件源码）；
  * 仓库既有的硬件接线资料（引脚分配表、GPIO 功能表、接线示例、固件里驱动过的引脚）；
  * 根 README 与三端入口的链接。

另外要求样例自身说得通，不能只是能解析：全部 JSON 可解析且字段类型、范围与 Issue #1 一致；
CAN 样例按参考编码逐字节核对；6.6 的围栏上报按服务端规则逐条回放；任务的 history 只追加、
状态衔接合法；同一个 event_id 在全文各处字段一致。

运行（仓库根目录，仅用标准库；用到 str.removeprefix，需要 Python 3.9 以上，实测 3.11 与 uv 0.11）：
    python tools/check_contract.py
    uv run tools/check_contract.py
    python tools/check_contract.py --only ac2 --verbose     # 只跑某条验收标准，ac1..ac4 可重复

退出码：0 全部通过，1 有失败。期望值写在本脚本里，取自 Issue #1、
数据手册和接线资料，不从被测文档反推。
"""

from __future__ import annotations

import argparse
import json
import re
import sys
import zipfile
from datetime import datetime, timezone
from pathlib import Path
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
CONTRACT = Path("docs") / "smartmine-contract.md"

# ---- Spec #1 的独立事实 ----
SERVICE_ID = "SmartCockpit"
ACTUATOR_MODES = ("IDLE", "LOAD", "DUMP", "ALARM")
# 属性: 名称 -> (物模型 data_type, JSON 类型, 最小值, 最大值, 枚举)
SPEC_PROPERTIES = {
    "Temp": ("decimal", "float", None, None, None),
    "Humi": ("int", "int", 0, 100, None),
    "LightPct": ("int", "int", 0, 100, None),
    "AmbientOn": ("boolean", "bool", None, None, None),
    "MotorArmed": ("boolean", "bool", None, None, None),
    "SpeedPct": ("int", "int", -100, 100, None),
    "FanPct": ("int", "int", 0, 100, None),
    "ActuatorMode": ("enum", "str", None, None, ACTUATOR_MODES),
    "SafetyHold": ("boolean", "bool", None, None, None),
    "LampMask": ("int", "int", 0, 31, None),  # 5 路灯位掩码
    "BuzzerEnabled": ("boolean", "bool", None, None, None),
    "BuzzerActive": ("boolean", "bool", None, None, None),
    "BuzzerAlarmActive": ("boolean", "bool", None, None, None),
}
# 命令: 名称 -> {参数: (JSON 类型, 最小值, 最大值, 枚举)}，全部必填
SPEC_COMMANDS = {
    "AmbientStrip": {"on": ("bool", None, None, None)},
    "CarEnable": {"armed": ("bool", None, None, None)},
    "BuzzerControl": {"enabled": ("bool", None, None, None)},
    "VehicleMotion": {
        "throttle": ("int", -100, 100, None),
        "steer": ("int", -100, 100, None),
        "duration_ms": ("int", 100, 2000, None),
    },
    "ActuatorAction": {
        "mode": ("str", None, None, ACTUATOR_MODES),
        "alarm": ("bool", None, None, None),
    },
    "EdgePolicy": {
        "auto_headlight": ("bool", None, None, None),
        "auto_fan": ("bool", None, None, None),
        "speed_limit_pct": ("int", 20, 100, None),
    },
}
TOPIC_REPORT = "$oc/devices/{device_id}/sys/properties/report"
TOPIC_COMMAND = "$oc/devices/{device_id}/sys/commands/request_id={request_id}"
TOPIC_RESPONSE = "$oc/devices/{device_id}/sys/commands/response/request_id={request_id}"

CAN_BITRATE = 500_000
CAN_FRAMES = {  # 帧 ID -> (DLC, Spec 规定的字节名)
    0x1ABCDE01: (1, ("on",)),
    0x1ABCDE02: (4, ("motor_action", "throttle_int8", "steer_int8", "ttl_100ms")),
    0x1ABCDE03: (3, ("actuator_mode_enum", "alarm_flag", "speed_limit_pct")),
    0x1ABCDE04: (1, ("enabled",)),
}
FRAME_KEYS = {"id", "extended", "bitrate", "dlc", "data"}  # 与 can-simulator 的 frame 对象同形
MODE_CODES = {"IDLE": 0, "LOAD": 1, "DUMP": 2, "ALARM": 3}
CODE_MODES = {code: name for name, code in MODE_CODES.items()}
RAMP_ZONE_SPEED_LIMIT = 40
GEOFENCE_DWELL_S = 3  # 在装卸位停留满 3 s 才算完成
# 每辆车的基础 EdgePolicy（见契约 4.2 的默认参数）
BASE_POLICY = {"auto_headlight": True, "auto_fan": True, "speed_limit_pct": 100}

TASK_STATES = ("IDLE", "TO_LOAD", "LOADING", "HAULING", "DUMPING", "COMPLETED", "SAFETY_HOLD")
RUNNING_STATES = ("TO_LOAD", "LOADING", "HAULING", "DUMPING")
# Spec #1 状态图：(当前, 触发事件关键字, 下一状态)
SPEC_TRANSITIONS = (
    ("IDLE", "dispatch", "TO_LOAD"),
    ("TO_LOAD", "LOAD_ZONE", "LOADING"),
    ("LOADING", "完成", "HAULING"),
    ("HAULING", "DUMP_ZONE", "DUMPING"),
    ("DUMPING", "完成", "COMPLETED"),
    ("COMPLETED", "reset", "IDLE"),
    ("SAFETY_HOLD", "release", "IDLE"),
)
# 任务 history 里相邻两项允许的状态衔接（见契约 7.2）
ALLOWED_TASK_STEPS = {
    "TO_LOAD": {"LOADING", "SAFETY_HOLD", "IDLE"},
    "LOADING": {"HAULING", "TO_LOAD", "SAFETY_HOLD", "IDLE"},
    "HAULING": {"DUMPING", "COMPLETED", "SAFETY_HOLD", "IDLE"},
    "DUMPING": {"COMPLETED", "HAULING", "SAFETY_HOLD", "IDLE"},
    "SAFETY_HOLD": {"TO_LOAD", "LOADING", "HAULING", "DUMPING", "IDLE"},  # release 回到 held_from 或前一步
    "COMPLETED": {"IDLE"},  # reset
}
EVENT_FIELDS = ("event_id", "truck_id", "scenario", "event_type", "severity", "occurred_at", "debounce")
DEBOUNCE_FIELDS = ("confirm_frames", "cooldown_ms", "suppressed_count")
EVENT_SCENARIOS = ("ADAS", "DMS", "HELMET")
EVENT_SEVERITIES = ("HIGH", "CRITICAL")
EVENT_TYPES = {  # 场景 -> 事件类型
    "ADAS": "ADAS_COLLISION_RISK",
    "DMS": "DMS_DRIVER_ALERT",
    "HELMET": "NO_HELMET",
}
GEOFENCES = ("DARK_ZONE", "LOAD_ZONE", "DUMP_ZONE", "RAMP_ZONE")
GEOFENCE_ACTIONS = ("enter", "exit")
TRUCKS = {"DEMO-01": "real", "SIM-02": "sim"}
TASK_TYPES = ("HAUL", "INSPECT")
WS_TYPES = ("hello", "fleet.update", "task.update", "alert", "camera.link")
API_PREFIX = "/api/v1"
# (方法, 路径, 该小节至少应有的 JSON 样例数)
ENDPOINTS = (
    ("GET", f"{API_PREFIX}/health", 1),
    ("POST", f"{API_PREFIX}/trucks/{{truck_id}}/heartbeat", 2),
    ("POST", f"{API_PREFIX}/trucks/{{truck_id}}/events", 2),
    ("POST", f"{API_PREFIX}/trucks/{{truck_id}}/geofence-events", 2),
    ("POST", f"{API_PREFIX}/trucks/{{truck_id}}/camera-links", 2),
    ("GET", f"{API_PREFIX}/trucks/{{truck_id}}/events", 1),
    ("GET", f"{API_PREFIX}/trucks/{{truck_id}}/telemetry", 1),
    ("GET", f"{API_PREFIX}/fleet", 1),
    ("POST", f"{API_PREFIX}/tasks", 2),
    ("GET", f"{API_PREFIX}/tasks", 1),
    ("GET", f"{API_PREFIX}/tasks/{{task_id}}", 1),
    ("POST", f"{API_PREFIX}/tasks/{{task_id}}/reset", 2),
    ("POST", f"{API_PREFIX}/tasks/{{task_id}}/release", 2),
    ("POST", f"{API_PREFIX}/control-proxy", 2),
    ("WS", f"{API_PREFIX}/ws", 1),
)
BENCH_ENDPOINTS = (  # CAN 台架本地 HTTP（#9 扩展）
    ("GET", "/api/can/status", 1),
    ("POST", "/api/can/ambient", 2),
    ("POST", "/api/can/motion", 2),
    ("POST", "/api/can/actuator", 2),
    ("POST", "/api/can/buzzer", 2),
)
# 错误码 -> HTTP 状态
ERROR_CODES = {
    "VALIDATION_ERROR": 400,
    "UNAUTHORIZED": 401,
    "FORBIDDEN": 403,
    "NOT_FOUND": 404,
    "CONFLICT": 409,
    "VEHICLE_REJECTED": 409,
    "VEHICLE_OFFLINE": 503,
    "IOTDA_TIMEOUT": 504,
    "IOTDA_ERROR": 502,
    "INTERNAL_ERROR": 500,
}
IOTDA_ERROR_CODES = ("IOTDA.014111", "IOTDA.014016", "IOTDA.014112")
FORBIDDEN_MARKERS = ("TBD", "TODO", "FIXME", "待定", "待补充", "待填", "暂定")

# ---- 接线资料与数据手册事实（STM32F103xC/D/E 数据手册 V5 表 5）----
# (功能单元格应包含的文字, 引脚, 该行其他单元格应含的关键字或 None)
EXPECTED_PINS = (
    ("TB6612 PWMA", "PB6", "TIM4_CH1"),
    ("TB6612 PWMB", "PB7", "TIM4_CH2"),
    ("TB6612 AIN1", "PC0", None),
    ("TB6612 AIN2", "PC1", None),
    ("TB6612 BIN1", "PC3", None),
    ("TB6612 BIN2", "PC4", None),
    ("TB6612 STBY", "PE2", None),
    ("风扇 PWM", "PA0", "TIM2_CH1"),
    ("风扇方向 1", "PA6", "TIM3_CH1"),
    ("风扇方向 2", "PA7", "TIM3_CH2"),
    ("前照灯", "PA5", None),
    ("锁定灯", "PC5", None),
    ("装卸灯", "PB1", None),
    ("风冷灯", "PB2", None),
    ("云联动灯", "PF11", None),
    ("DHT11", "PG11", None),
    ("光敏", "PF8", "ADC3_IN6"),
    ("蜂鸣器", "PB8", "TIM4_CH3"),
    ("USART2 TX", "PA2", "USART2_TX"),
    ("USART2 RX", "PA3", "USART2_RX"),
    ("CAN1 RX", "PA11", "CAN_RX"),
    ("CAN1 TX", "PA12", "CAN_TX"),
    ("ESP8266 复位", "PA4", None),
    ("USART3 TX", "PB10", "USART3_TX"),
    ("USART3 RX", "PB11", "USART3_RX"),
    ("USART1 TX", "PA9", "USART1_TX"),
)
# 5.1“来源”列里的名称 -> 接线资料
PIN_LABELS = {
    "引脚分配表": "docs/STM32F103ZE_引脚分配与PWM资源规划表.xlsx",
    "GPIO 功能表": "docs/嵌入端STM32_GPIO引脚功能定义表_按功能分类.docx",
    "接线示例": "docs/仿真资产/项目接线示例.json",
}
ALL_PIN_DOCS = "三份资料"  # 上面三份的合称
FIRMWARE_SOURCE = "固件源码"
FIRMWARE_DIR = "1-STM32/src"
UNUSED_MARKERS = ("未使用", "空闲", "未接线")  # 资料里表示该脚没有接的写法
PIN_NAME = re.compile(r"(?<![A-Za-z0-9_])P([A-G])(\d{1,2})(?!\d)")
PIN_RANGE = re.compile(r"P([A-G])(\d{1,2})\s*(?:~|至|-)\s*(?:P[A-G])?(\d{1,2})(?!\d)")
PIN_LIST = re.compile(r"P([A-G])(\d{1,2})(?:/\s*(?:P[A-G])?\d{1,2})+")
# 各接线资料里必须能佐证的 (引脚, 关键字)；来源改了或契约漂了都会在这里报出来
PIN_SOURCES = {
    PIN_LABELS["引脚分配表"]: {
        "PA0": "TIM2_CH1", "PA6": "风扇方向", "PA7": "风扇方向", "PA5": "车灯", "PC5": "车灯",
        "PB1": "前除雾", "PB2": "AC", "PF11": "吹面", "PF8": "ADC3_IN6", "PB8": "蜂鸣器",
        "PA2": "USART2_TX", "PA3": "USART2_RX", "PA11": "CAN_RX", "PA12": "CAN_TX", "PC0": "TB6612", "PE2": "STBY",
    },
    PIN_LABELS["GPIO 功能表"]: {
        "PB6": "TIM4_CH1", "PB7": "TIM4_CH2", "PA0": "TIM2_CH1", "PA6": "FAN_DIR1", "PA7": "FAN_DIR2",
        "PA5": "车灯", "PC5": "引擎指示灯", "PB1": "前除雾", "PB2": "AC", "PF11": "吹面", "PG11": "DHT11_DATA",
        "PF8": "ADC3_IN6", "PB8": "BEEP", "PA2": "USART2_TX", "PA3": "USART2_RX", "PA11": "CAN_RX",
        "PA12": "CAN_TX", "PA4": "WiFi", "PB10": "USART3_TX", "PB11": "USART3_RX",
        "PC0": "AIN1", "PC4": "BIN2", "PE2": "STBY",
    },
    PIN_LABELS["接线示例"]: {
        "PB6": "TIM4_CH1", "PB7": "TIM4_CH2", "PC0": "AIN1", "PC1": "AIN2", "PC3": "BIN1", "PC4": "BIN2",
        "PG11": "DQ", "PA5": "车灯", "PC5": "发动机指示灯", "PB1": "前除雾", "PB2": "空调", "PF11": "吹面",
    },
}
DATASHEET_TIM2 = {"PA0", "PA1", "PA2", "PA3"}  # TIM2 默认通道脚；PA6/PA7 属于 TIM3
MODULE_ENTRIES = (  # (入口文档, 指向契约的链接目标)
    ("README.md", "docs/smartmine-contract.md"),
    ("1-STM32/README.md", "../docs/smartmine-contract.md"),
    ("2-HMI/README.md", "../docs/smartmine-contract.md"),
    ("3-Vue/README.md", "../docs/smartmine-contract.md"),
)
TICKETS = range(3, 10)
# v0.1 氛围灯固件的验收步骤：断开电机动力。这些行要标明只适用于 v0.1 并指向契约
MOTOR_POWER_STEPS = (
    "1-STM32/README.md",
    "1-STM32/can-simulator/README.md",
)
# 描述"当前状态"的文档：不得出现未标注的"电机不可用"类说法
CURRENT_STATE_DOCS = ("README.md", "TODO.md", "notes", "docs/ambient-strip.md", "docs/iotda-console-guide.md",
                      "1-STM32/README.md", "1-STM32/can-simulator", "2-HMI", "3-Vue")
MOTOR_UNAVAILABLE = re.compile(
    r"电机[^。；\n]{0,14}(不可用|不能用|用不了|坏了|没有|不转|罢工|失灵|没反应)"
    r"|(不可用|不能用|用不了|坏了|拆除|拔掉|没接|未接)[^，。；\n]{0,14}电机|没有电机|不带电机")
ANNOTATION = ("v0.1", "历史", "smartmine-contract")


class Env:
    """收集检查结果。"""

    def __init__(self, root: Path):
        self.root = root
        self.failures = []  # (AC, 检查名, 说明)
        self.passed = []  # (AC, 检查名)
        self.ac = "AC0"

    def check(self, name, condition, message=""):
        if condition:
            self.passed.append((self.ac, name))
        else:
            self.failures.append((self.ac, name, message))
        return bool(condition)


# ---- 通用读取与 Markdown 解析 ----
def read_text(path: Path) -> str:
    """读 UTF-8 文本。文件不存在时返回空串，由各项检查报告原因，不让脚本崩溃。"""
    return path.read_text(encoding="utf-8") if path.is_file() else ""


def fences(md: str, lang: str):
    """返回 [(起始行号, 内容)]，只取指定语言的围栏代码块。"""
    result, current, start = [], None, 0
    for number, line in enumerate(md.splitlines(), 1):
        if current is None and line.strip() == f"```{lang}":
            current, start = [], number
        elif current is not None and line.strip() == "```":
            result.append((start, "\n".join(current)))
            current = None
        elif current is not None:
            current.append(line)
    return result


def headings(md: str):
    """返回 [(级别, 标题, 起始行号)]。"""
    found = []
    for number, line in enumerate(md.splitlines(), 1):
        match = re.match(r"^(#{1,6})\s+(.*?)\s*$", line)
        if match:
            found.append((len(match.group(1)), match.group(2), number))
    return found


def section(md: str, title_pattern: str):
    """取第一个标题匹配的正文的标题及其正文（到下一个同级或更高级标题为止）。"""
    marks = headings(md)
    for index, (level, title, line) in enumerate(marks):
        if re.search(title_pattern, title):
            end = len(md.splitlines()) + 1
            for inner in marks[index + 1:]:
                if inner[0] <= level:
                    end = inner[2]
                    break
            body = "\n".join(md.splitlines()[line:end - 1])
            return title, body
    return None, ""


def table_rows(text: str):
    """返回 Markdown 表格的数据行 [[单元格...]]，去掉表头分隔行。"""
    rows = []
    for line in text.splitlines():
        line = line.strip()
        if not line.startswith("|"):
            continue
        cells = [cell.strip() for cell in line.strip("|").split("|")]
        if all(re.fullmatch(r":?-+:?", cell) for cell in cells):
            continue
        rows.append(cells)
    return rows


def json_kind(value) -> str:
    if isinstance(value, bool):
        return "bool"
    if isinstance(value, int):
        return "int"
    if isinstance(value, float):
        return "float"
    if isinstance(value, str):
        return "str"
    if isinstance(value, list):
        return "array"
    if isinstance(value, dict):
        return "object"
    return "null"


def string_values(value):
    """递归产出 JSON 里所有字符串值。"""
    if isinstance(value, str):
        yield value
    elif isinstance(value, list):
        for item in value:
            yield from string_values(item)
    elif isinstance(value, dict):
        for item in value.values():
            yield from string_values(item)


def matches(value, kind, low, high, choices) -> bool:
    if json_kind(value) != kind:
        return False
    if choices is not None and value not in choices:
        return False
    return low is None or (low <= value <= high)


def parse_range(text: str):
    """把 '-100..100' 解析成 (-100, 100)，无法解析返回 None。"""
    found = re.search(r"(-?\d+)\.\.(-?\d+)", text)
    return (int(found.group(1)), int(found.group(2))) if found else None


# ---- AC1 ----
def ac1_contract(env: Env, md: str, blocks):
    env.ac = "AC1"
    if md is None:  # 契约不存在时由 run() 统一报告
        return
    env.check("json.parse", not env.parse_errors,
              "JSON 样例无法解析: " + "; ".join(f"第 {n} 行: {m}" for n, m in env.parse_errors[:5]))
    env.check("no.open_markers", not any(marker in md for marker in FORBIDDEN_MARKERS),
              "契约里不得留未决标记: " + ", ".join(m for m in FORBIDDEN_MARKERS if m in md))


def dicts_with(value, *keys):
    """递归找出同时含指定键的所有对象。"""
    if isinstance(value, dict):
        if all(key in value for key in keys):
            yield value
        for item in value.values():
            yield from dicts_with(item, *keys)
    elif isinstance(value, list):
        for item in value:
            yield from dicts_with(item, *keys)


def shadow_properties(value):
    """从设备影子响应里取 SmartCockpit 的 reported 节点。"""
    for shadow in dicts_with(value, "service_id", "reported"):
        if shadow["service_id"] == SERVICE_ID:
            return shadow["reported"]
    return None


def ac1_iotda(env: Env, md: str, blocks):
    env.ac = "AC1"
    if md is None:
        return
    flat = [value for _, value in blocks]
    reports = [b for b in flat if isinstance(b, dict) and isinstance(b.get("services"), list)]
    env.check("iotda.report", bool(reports), "缺少属性上报载荷样例（顶层 services 数组）")
    for report in reports:
        first = report["services"][0] if report["services"] else {}
        env.check("iotda.report.service", first.get("service_id") == SERVICE_ID, "services[0].service_id 必须是 SmartCockpit")
        props = first.get("properties", {})
        env.check("iotda.report.keys", set(props) == set(SPEC_PROPERTIES),
                  f"上报属性集合不符: 多 {sorted(set(props) - set(SPEC_PROPERTIES))} 少 {sorted(set(SPEC_PROPERTIES) - set(props))}")
        bad = [name for name, value in props.items()
               if name in SPEC_PROPERTIES and not matches(value, *SPEC_PROPERTIES[name][1:])]
        env.check("iotda.report.types", not bad, f"上报样例的类型或范围与 Spec 不符: {bad}")
        event_time = first.get("event_time")
        env.check("iotda.report.event_time", event_time is None or re.fullmatch(r"\d{8}T\d{6}Z", str(event_time)),
                  f"event_time 必须是 yyyyMMddTHHmmssZ: {event_time!r}")
    if reports:
        shadow = next((shadow_properties(b) for b in flat if shadow_properties(b)), None)
        env.check("iotda.shadow", shadow is not None, "缺少设备影子响应样例（SmartCockpit.reported）")
        if shadow is not None:
            env.check("iotda.shadow.keys", set(shadow.get("properties", {})) == set(SPEC_PROPERTIES),
                      "影子 reported.properties 属性集合不符")
            env.check("iotda.shadow.event_time", re.fullmatch(r"\d{8}T\d{6}Z", str(shadow.get("event_time"))),
                      "影子 reported.event_time 必须是 yyyyMMddTHHmmssZ")

    _, table = section(md, r"上报属性")
    for name, (data_type, _, low, high, choices) in SPEC_PROPERTIES.items():
        row = next((cells for cells in table_rows(table) if cells and cells[0].strip("`") == name), None)
        env.check(f"iotda.property_table.{name}", row is not None, f"属性表缺少 {name}")
        if row is None:
            continue
        text = " ".join(row)
        env.check(f"iotda.property_table.{name}", data_type in text, f"{name} 的物模型类型应为 {data_type}: {text}")
        env.check(f"iotda.property_table.{name}", len(row) > 1 and row[1] == data_type,
                  f"{name} 的“类型”列应为 {data_type}: {text}")
        # Spec 给了范围的必须照写；boolean 与 Temp 的范围由契约自行约定，这里不比对
        if choices:
            env.check(f"iotda.property_table.{name}", all(mode in text for mode in choices), f"{name} 缺少枚举值: {text}")
        elif low is not None:
            env.check(f"iotda.property_table.{name}", parse_range(text) == (low, high), f"{name} 范围应为 {low}..{high}: {text}")

    model = next((b for b in flat if isinstance(b, dict) and isinstance(b.get("properties"), list)
                  and isinstance(b.get("commands"), list) and b.get("service_id") == SERVICE_ID), None)
    env.check("iotda.product_model", model is not None, "缺少 SmartCockpit 的物模型定义 JSON")
    if model is not None:
        model_types = {p.get("property_name"): p.get("data_type") for p in model["properties"]}
        env.check("iotda.product_model.properties", model_types == {n: spec[0] for n, spec in SPEC_PROPERTIES.items()},
                  f"物模型属性类型不符: {model_types}")
        commands = {c.get("command_name"): c for c in model["commands"]}
        env.check("iotda.product_model.commands", set(commands) == set(SPEC_COMMANDS), f"物模型命令集合不符: {sorted(commands)}")
        para_types = {"bool": "boolean", "int": "int", "str": "enum"}
        for name, command in commands.items():
            spec = SPEC_COMMANDS.get(name)
            if spec is None:
                continue
            paras = {p.get("para_name"): p for p in command.get("paras", [])}
            env.check(f"iotda.product_model.{name}.paras", set(paras) == set(spec), f"{name} 下发参数不符: {sorted(paras)}")
            env.check(f"iotda.product_model.{name}.required", all(p.get("required") is True for p in paras.values()),
                      f"{name} 的参数应全部必填")
            env.check(f"iotda.product_model.{name}.types",
                      all(paras.get(p) and paras[p].get("data_type") == para_types[spec[p][0]] for p in spec if p in paras),
                      f"{name} 参数类型不符")
            env.check(f"iotda.product_model.{name}.minmax",
                      all(str(spec[p][1]) == paras[p].get("min") and str(spec[p][2]) == paras[p].get("max")
                          for p in spec if p in paras and spec[p][1] is not None),
                      f"{name} 参数范围不符")
            responses = command.get("responses", [])
            env.check(f"iotda.product_model.{name}.response",
                      any(r.get("response_name") == "cmdResponses"
                          and {p.get("para_name") for p in r.get("paras", [])} == set(spec) for r in responses),
                      f"{name} 缺少 cmdResponses 响应或响应参数不符")

    firmware = read_text(env.root / "1-STM32" / "src" / "iotda_link.cpp")
    for literal in ("/sys/commands/#", "/sys/commands/request_id=", "/sys/commands/response/request_id="):
        env.check("iotda.topics.firmware", literal in firmware, f"固件源码中找不到主题 {literal}")
        env.check("iotda.topics", literal.rstrip("=") in md, f"契约缺少主题片段 {literal}")
    env.check("iotda.topics.firmware", "/sys/properties/report" in firmware, "固件源码中找不到属性上报主题")
    env.check("iotda.topics", all(t in md for t in (TOPIC_REPORT, TOPIC_COMMAND, TOPIC_RESPONSE)), "契约缺少完整的上报/命令/回执主题")
    limit = re.search(r"kRequestIdLimit = (\d+)", firmware)
    env.check("iotda.request_id", limit and f"1..{limit.group(1)}" in md and "A-Za-z0-9_-" in md,
              "request_id 规则应与固件一致（长度与字符集）")

    legacy = read_text(env.root / "docs" / "ambient-strip.md")
    legacy_blocks = [value for _, body in fences(legacy, "json") for value in [try_json(body)] if value is not None]
    commands_cpp = read_text(env.root / "1-STM32" / "core" / "commands.cpp")
    firmware_failure = re.search(
        r'case ResultCode::Invalid:\s*length = std::snprintf\(out, capacity, "(\{.*?\})"\);', commands_cpp
    )
    failure = try_json(firmware_failure.group(1).replace(chr(92) + '"', '"')) if firmware_failure else None
    v01_failure = {"result_code": 1}
    for name, spec in SPEC_COMMANDS.items():
        _, body = section(md, rf"^(\d+(\.\d+)*\s*)?{name}$")
        env.check(f"iotda.{name}.section", bool(body), f"缺少 {name} 的命令小节")
        if not body:
            continue
        section_blocks = [value for _, text in fences(body, "json") for value in [try_json(text)] if value is not None]
        valid, invalid, rejected = [], [], []
        for block in section_blocks:
            receipts = list(dicts_with(block, "result_code"))
            for send in dicts_with(block, "command_name", "paras"):
                if send["service_id"] != SERVICE_ID or send["command_name"] != name:
                    continue
                ok = set(send["paras"]) == set(spec) and all(
                    matches(send["paras"][p], *spec[p]) for p in spec if p in send["paras"])
                paired = receipts[0] if receipts else None
                if not ok:
                    invalid.append(send)
                    env.check(f"iotda.{name}.invalid", paired is not None and paired == {"result_code": 1},
                              f"{name} 的非法下发样例应配 result_code=1 且无 paras: {json.dumps(send, ensure_ascii=False)}")
                    continue
                if paired is not None and paired.get("result_code") == 2:
                    rejected.append(send)  # 入参合法但被当前状态拒绝
                    continue
                valid.append(send)
                env.check(f"iotda.{name}.receipt", paired is not None and paired.get("result_code") == 0
                          and paired.get("paras") == send["paras"],
                          f"{name} 的合法下发样例应配 result_code=0 且 paras 回显入参: {json.dumps(send, ensure_ascii=False)}")
        env.check(f"iotda.{name}.samples", bool(valid) and bool(invalid), f"{name} 至少各有一条合法与非法下发样例")
        rejected = any(r.get("result_code") == 1 for b in section_blocks for r in dicts_with(b, "result_code"))
        env.check(f"iotda.{name}.result_codes", rejected,
                  f"{name} 小节缺少 {{\"result_code\":1}} 样例")
        if name in ("CarEnable", "VehicleMotion"):
            env.check(f"iotda.{name}.result_codes", bool(rejected), f"{name} 小节缺少 result_code=2（状态拒绝）样例")
        if name == "AmbientStrip":
            env.check("iotda.AmbientStrip.legacy", any(send in legacy_blocks for send in valid),
                      "AmbientStrip 下发样例必须与 docs/ambient-strip.md 完全一致")
            env.check("iotda.AmbientStrip.legacy", failure == v01_failure and v01_failure in section_blocks,
                      "AmbientStrip 失败回执必须与 v0.1 固件一致: {\"result_code\":1}")
    created = next((b for b in flat if isinstance(b, dict) and "command_id" in b and "response" in b), None)
    env.check("iotda.create_command.response", created is not None and created["response"].get("result_code") == 0,
              "缺少 CreateCommand 200 响应样例（command_id + response）")
    env.check("iotda.iotda_errors", all(code in md for code in IOTDA_ERROR_CODES) and "20 秒" in md,
              "缺少 IoTDA 命令错误码（IOTDA.014111/014016/014112）或 20 秒超时说明")


# ---- CAN 参考编解码（独立于文档，用来核对样例字节）----
def encode_motion(action, throttle, steer, ttl_100ms):
    return bytes([action, throttle & 0xFF, steer & 0xFF, ttl_100ms])


def encode_actuator(mode, alarm, speed_limit_pct):
    return bytes([MODE_CODES[mode], int(alarm), speed_limit_pct])


def decode_frame(frame_id, data):
    """按契约的合法范围解码；非法帧返回 None。"""
    def signed(byte):
        return byte - 256 if byte > 127 else byte
    if frame_id == 0x1ABCDE01 and len(data) == 1 and data[0] in (0, 1):
        return {"on": bool(data[0])}
    if (frame_id == 0x1ABCDE02 and len(data) == 4 and data[0] in (0, 1, 2)
            and -100 <= signed(data[1]) <= 100 and -100 <= signed(data[2]) <= 100 and 1 <= data[3] <= 20):
        action = {"motion_only": True} if data[0] == 2 else {"armed": bool(data[0])}
        return {**action, "throttle": signed(data[1]), "steer": signed(data[2]), "ttl_100ms": data[3]}
    if (frame_id == 0x1ABCDE03 and len(data) == 3 and data[0] in CODE_MODES
            and data[1] in (0, 1) and 20 <= data[2] <= 100):
        return {"mode": CODE_MODES[data[0]], "alarm": bool(data[1]), "speed_limit_pct": data[2]}
    if frame_id == 0x1ABCDE04 and len(data) == 1 and data[0] in (0, 1):
        return {"enabled": bool(data[0])}
    return None


def endpoint_section(md: str, method: str, path: str) -> str:
    """取标题里带 `METHOD /path` 的小节正文。"""
    for level, title, _ in headings(md):
        if f"{method} {path}" in title:
            _, body = section(md, r"^" + re.escape(title) + r"$")
            return body
    return ""


def check_endpoints(env: Env, md: str, group: str, endpoints, prefix=""):
    for method, path, minimum in endpoints:
        body = endpoint_section(md, method, path)
        env.check(f"{group}.endpoint {method} {path}", bool(body), f"缺少 `{method} {path}` 小节")
        if body:
            count = len(fences(body, "json"))
            env.check(f"{group}.endpoint {method} {path}", count >= minimum,
                      f"`{method} {path}` 至少需要 {minimum} 个 JSON 样例，现有 {count}")


def check_bit_timing(env: Env, can: str):
    """3.1 里每一处位时序都要算得出 500 kbit/s，段长在 bxCAN 的范围内（BS1 最多 16、BS2 最多 8 个时间量子），
    写出的采样点和算出来的一致。"""
    _, bus = section(can, r"总线参数与帧格式")
    found = 0
    for sentence in re.split(r"[。\n]", bus):
        clocks = re.search(r"PCLK1[^。]*?(\d+)\s*MHz", sentence)
        timings = re.findall(r"BRP\s*=\s*(\d+)\s*[、，,]\s*(?:每位\s*)?(\d+)\s*\+\s*(\d+)\s*\+\s*(\d+)", sentence)
        if not timings:
            continue
        found += 1
        env.check("can.bit_timing segments", len(re.findall(r"BRP\s*=\s*\d+", sentence)) == len(timings),
                  f"每一处 BRP 都要连同段长一起写成 BRP=n、1+a+b，否则算不出速率: {sentence.strip()}")
        if not clocks:
            env.check("can.bit_timing clock", False, f"写了位时序的句子要写明 PCLK1 是多少 MHz: {sentence}")
            continue
        points = []
        for brp, sync, seg1, seg2 in timings:
            brp, sync, seg1, seg2 = map(int, (brp, sync, seg1, seg2))
            quanta = sync + seg1 + seg2
            rate = int(clocks.group(1)) * 1_000_000 // (brp * quanta)
            env.check(f"can.bit_timing BRP={brp} 1+{seg1}+{seg2}",
                      rate == 500_000 and sync == 1 and 1 <= seg1 <= 16 and 1 <= seg2 <= 8,
                      f"PCLK1={clocks.group(1)} MHz、BRP={brp}、1+{seg1}+{seg2} 算出来是 {rate} bit/s，"
                      "不是 500 kbit/s，或段长超出 bxCAN 范围")
            points.append(100 * (sync + seg1) / quanta)
        for claim in (float(value) for value in re.findall(r"采样点(?:约)?\s*(\d+(?:\.\d+)?)\s*%", sentence)):
            env.check(f"can.bit_timing 采样点{claim}%", any(abs(claim - point) <= 1 for point in points),
                      f"采样点写成 {claim}%，按这句的位时序算应是 {points}")
    env.check("can.bit_timing", found >= 2, "3.1 应分别写明 v0.1（PCLK1 8 MHz）和 72 MHz（PCLK1 36 MHz）下的位时序")


def ac1_can(env: Env, md: str, blocks):
    env.ac = "AC1"
    if md is None:
        return
    _, can = section(md, r"CAN 扩展帧协议")
    check_bit_timing(env, can)
    for frame_id, (dlc, names) in CAN_FRAMES.items():
        row = next((cells for cells in table_rows(can) if f"0x{frame_id:08X}" in " ".join(cells)), None)
        env.check(f"can.table 0x{frame_id:08X}", row is not None, f"CAN 帧定义表缺少 0x{frame_id:08X}")
        if row:
            text = " ".join(row)
            env.check(f"can.table 0x{frame_id:08X}", re.search(rf"\b{dlc}\b", text) is not None,
                      f"0x{frame_id:08X} 的 DLC 应为 {dlc}: {text}")
            positions = [text.find(name) for name in names]
            env.check(f"can.table 0x{frame_id:08X}", all(p >= 0 for p in positions) and positions == sorted(positions),
                      f"0x{frame_id:08X} 的字节顺序应为 {names}: {text}")
    for keyword, low, high in (("throttle_int8", -100, 100), ("steer_int8", -100, 100), ("ttl_100ms", 1, 20),
                               ("speed_limit_pct", 20, 100)):
        line = next((cells for cells in table_rows(can) if keyword in [cell.strip("`") for cell in cells]), None)
        env.check(f"can.range {keyword}", line is not None and parse_range(" ".join(line)) == (low, high),
                  f"{keyword} 的范围应为 {low}..{high}")

    simulator = read_text(env.root / "1-STM32" / "can-simulator" / "src" / "simulator.py")
    can_codec_header = read_text(env.root / "1-STM32" / "core" / "can_protocol.hpp")
    can_codec = read_text(env.root / "1-STM32" / "core" / "can_protocol.cpp")
    can_cpp = read_text(env.root / "1-STM32" / "src" / "can_bus.cpp")
    bench_id = re.search(r"AMBIENT_FRAME_ID = (0x[0-9A-Fa-f]+)", simulator)
    bench_bitrate = re.search(r"BITRATE = ([\d_]+)", simulator)
    env.check("can.legacy.bench", bench_id and int(bench_id.group(1), 16) == 0x1ABCDE01 and bench_bitrate
              and int(bench_bitrate.group(1).replace("_", "")) == CAN_BITRATE, "can-simulator 的氛围灯帧 ID 或速率与契约不符")
    firmware_id = re.search(r"kAmbientCanId = (0x[0-9A-Fa-f]+)", can_codec_header)
    env.check("can.legacy.firmware", firmware_id and int(firmware_id.group(1), 16) == 0x1ABCDE01
              and "!matches(frame, kAmbientCanId, 1) || frame.data[0] > 1" in can_codec
              and "frame.extended && !frame.remote && frame.id == id && frame.size == size" in can_codec,
              "固件对扩展数据帧 0x1ABCDE01 的 ID、帧型、DLC 或数据校验与 v0.1 不符")
    prescaler = re.search(r"can\.Init\.Prescaler = (\d+)", can_cpp)
    seg1 = re.search(r"can\.Init\.TimeSeg1 = CAN_BS1_(\d+)TQ", can_cpp)
    seg2 = re.search(r"can\.Init\.TimeSeg2 = CAN_BS2_(\d+)TQ", can_cpp)
    if prescaler and seg1 and seg2:
        quanta = 1 + int(seg1.group(1)) + int(seg2.group(1))
        rate = 8_000_000 // (int(prescaler.group(1)) * quanta)
        timing = f"1+{seg1.group(1)}+{seg2.group(1)}"
        env.check("can.bit_timing", rate == CAN_BITRATE and timing in can,
                  f"契约应写明 v0.1 固件在 PCLK1 8 MHz 下的位时序 {timing}（{rate} bit/s）")

    seen_valid, seen_invalid = set(), set()
    for number, block in blocks:
        if not isinstance(block, dict):
            continue
        # 台架返回里帧包在 frame 键下；文档 3.1 也有独立的帧对象
        frame = block["frame"] if isinstance(block.get("frame"), dict) else block if FRAME_KEYS <= set(block) else None
        if frame is None:
            continue
        label = f"第 {number} 行的帧样例"
        env.check("can.frame.keys", set(frame) == FRAME_KEYS, f"{label}字段应为 {sorted(FRAME_KEYS)}")
        raw = str(frame.get("id", "")).upper().removeprefix("0X")
        data = str(frame.get("data", ""))
        frame_id = int(raw, 16) if re.fullmatch(r"[0-9A-F]{8}", raw) else None
        env.check("can.frame.id", frame_id in CAN_FRAMES, f"{label}使用了未定义的 ID: {raw}")
        env.check("can.frame.extended", frame.get("extended") is True and frame.get("bitrate") == CAN_BITRATE,
                  f"{label}应为 500 kbit/s 扩展帧")
        if frame_id not in CAN_FRAMES:
            continue
        dlc = CAN_FRAMES[frame_id][0]
        env.check("can.frame.dlc", frame.get("dlc") == dlc and re.fullmatch(r"[0-9A-F]{%d}" % (2 * dlc), data) is not None,
                  f"{label}的 DLC 应为 {dlc}，data 应为 {2 * dlc} 位大写十六进制: {data}")
        payload = bytes.fromhex(data) if re.fullmatch(r"[0-9A-F]+", data) else b""
        decoded = decode_frame(frame_id, payload)
        if block.get("valid") is True:
            seen_valid.add(frame_id)
            env.check("can.frame.valid", decoded is not None, f"{label}标为合法，但参考解码器判为非法: {frame}")
            semantics = {key: block[key] for key in decoded or () if key in block}
            env.check("can.frame.semantics", not semantics or semantics == decoded,
                      f"{label}的语义值与字节不符: {semantics} 对 {decoded}")
            if decoded and semantics == decoded and {"throttle", "steer"} & set(semantics):
                action = 2 if decoded.get("motion_only") else int(decoded["armed"])
                reference = encode_motion(action, decoded["throttle"], decoded["steer"], decoded["ttl_100ms"])
                env.check("can.frame.encode", reference == payload,
                          f"{label}的字节与语义值不符，参考编码为 {reference.hex().upper()}")
            if decoded and semantics == decoded and "speed_limit_pct" in decoded:
                reference = encode_actuator(decoded["mode"], decoded["alarm"], decoded["speed_limit_pct"])
                env.check("can.frame.encode", reference == payload,
                          f"{label}的字节与语义值不符，参考编码为 {reference.hex().upper()}")
        elif block.get("valid") is False:
            seen_invalid.add(frame_id)
            env.check("can.frame.invalid", decoded is None, f"{label}标为非法，但参考解码器接受了它: {frame}")
            env.check("can.frame.invalid", bool(block.get("reason")), f"{label}应写明非法原因")
    for frame_id in CAN_FRAMES:
        env.check(f"can.examples 0x{frame_id:08X}", frame_id in seen_valid and frame_id in seen_invalid,
                  f"0x{frame_id:08X} 至少各有一条合法与非法样例")
    legacy = any(isinstance(b, dict) and isinstance(b.get("frame"), dict)
                 and b["frame"].get("data") in ("00", "01") and b.get("valid") is True for _, b in blocks)
    env.check("can.examples.legacy", legacy, "0x1ABCDE01 需要 00 与 01 两条合法样例")
    env.check("can.shorthand", all(f"{frame_id:08X}#" in md for frame_id in CAN_FRAMES), "缺少 `ID#数据` 的帧简写样例")
    heartbeat = re.search(
        r"heartbeat can_rx=\d+ ambient_cmds=\d+ motor_cmds=\d+ actuator_cmds=\d+"
        r"(?: alarm=[01])? last_frame=(none|[0-9A-F]{8}#[0-9A-F]+)"
        r"(?: motor_armed=[01] safety_hold=[01] left=-?\d+ right=-?\d+"
        r" beeper=[01] mode=(?:IDLE|LOAD|DUMP|ALARM)(?: motion_only=[01])?)?"
        r" buzzer_cmds=\d+ buzzer_enabled=[01] buzzer_active=[01] buzzer_alarm_active=[01]",
        md,
    )
    env.check("can.heartbeat", heartbeat is not None, "缺少 v0.2 串口心跳行样例")
    check_endpoints(env, md, "can.bench", BENCH_ENDPOINTS)
    # 两条路径要说到一处：ttl_100ms 乘 100 就是 duration_ms 的范围，生效时长都受运动看门狗约束
    ttl_row = next((r for r in table_rows(can) if "ttl_100ms" in [cell.strip("`") for cell in r]), None)
    low, high = parse_range(" ".join(ttl_row)) if ttl_row else (0, 0)
    duration = SPEC_COMMANDS["VehicleMotion"]["duration_ms"]
    env.check("can.ttl_matches_duration", (low * 100, high * 100) == duration[1:3],
              f"ttl_100ms 的范围 {low}..{high} 乘 100 应等于 duration_ms 的 {duration[1]}..{duration[2]}")
    _, motion_frame = section(md, r"0x1ABCDE02 动力")
    env.check("can.ttl_watchdog", "min(ttl_100ms × 100, 500)" in motion_frame,
              "3.3 应写明 CAN 路径的生效时长同样受 min(ttl_100ms × 100, 500) 约束")
    _, mixing = section(md, r"油门与转向的符号")
    mixing_tokens = ("`SpeedPct + steer`", "`SpeedPct − steer`", "绝对值再裁剪到 `speed_limit_pct`")
    env.check("motion.mixing", all(token in mixing for token in mixing_tokens),
              "4.4 应写明三步处理：油门先按限速裁剪得到 SpeedPct，再混控，轮子输出再按限速裁剪")


def try_json(text: str):
    """解析 JSON 样例；失败返回 None。无法解析的样例已由 json.parse 检查报告。"""
    try:
        return json.loads(text)
    except ValueError:
        return None


def in_json(values, literal):
    """某个枚举字面量是否作为 JSON 字符串值出现在样例里。"""
    return any(literal in set(string_values(value)) for value in values)


def command_sends(values, name=None):
    """JSON 里所有命令下发对象（paras 为对象，排除物模型定义里的参数数组）。"""
    return [s for value in values for s in dicts_with(value, "service_id", "command_name", "paras")
            if isinstance(s["paras"], dict) and (name is None or s["command_name"] == name)]


def parse_time(text: str) -> float:
    """把 `2026-12-26T12:00:00.000Z` 解析成 Unix 秒。格式不对时抛 ValueError，由调用方报告。"""
    return datetime.strptime(text, "%Y-%m-%dT%H:%M:%S.%fZ").replace(tzinfo=timezone.utc).timestamp()


def zone_policy(zone, event, state):
    """契约第 8 节：进入围栏时记下该参数进入前的值并改写成策略值，离开时恢复。返回算出的新策略。"""
    policy = dict(state["policy"])
    if zone == "DARK_ZONE":
        key, value = "auto_headlight", True
    elif zone == "RAMP_ZONE":
        key, value = "speed_limit_pct", RAMP_ZONE_SPEED_LIMIT
    else:
        return policy
    if event == "enter":
        state["before"][zone] = policy[key]
        policy[key] = value if key == "auto_headlight" else min(policy[key], value)  # 限速只降不升
    else:
        policy[key] = state["before"].pop(zone, BASE_POLICY[key])
    return policy


def geofence_reply(request, state):
    """按契约 6.6、7.2、8 的规则，由一条围栏上报和车辆当前状态推出响应，并就地更新 state。
    返回 (响应, 这次上报触发的效果集合)。"""
    at, zone, event = parse_time(request["at"]), request["zone"], request["event"]
    commands, effects = [], set()
    # 先结算计时器：在装卸位停留满 3 s 且还没离开，任务已经推进（那一条 IDLE 命令不随围栏响应下发）
    for place, loading, done in (("LOAD_ZONE", "LOADING", "HAULING"), ("DUMP_ZONE", "DUMPING", "COMPLETED")):
        if state["status"] == loading and place in state["zones"] and at - state["entered"][place] >= GEOFENCE_DWELL_S:
            state["status"] = done
            effects.add("dwell_done")
    zones = list(state["zones"])
    if (event == "enter") == (zone in zones):  # 重复的 enter 或没有对应 enter 的 exit
        effects.add("ignored")
    else:
        if event == "enter":
            zones.append(zone)
            state["entered"][zone] = at
        else:
            zones.remove(zone)
        state["zones"] = zones
        if state["status"] != "SAFETY_HOLD":
            policy = zone_policy(zone, event, state)
            if policy != state["policy"]:
                state["policy"] = policy
                commands.append(("EdgePolicy", policy))
                effects.update(("policy", "headlight_on" if policy["auto_headlight"] else "headlight_off",
                                "limit_40" if policy["speed_limit_pct"] == RAMP_ZONE_SPEED_LIMIT else "limit_100"))
            moving = (("LOAD_ZONE", "enter", "TO_LOAD", "LOADING", "LOAD"),
                      ("LOAD_ZONE", "exit", "LOADING", "TO_LOAD", "IDLE"),
                      ("DUMP_ZONE", "enter", "HAULING", "DUMPING", "DUMP"),
                      ("DUMP_ZONE", "exit", "DUMPING", "HAULING", "IDLE"))
            if state["task_type"] == "HAUL":
                for place, action, current, following, mode in moving:
                    if (zone, event, state["status"]) == (place, action, current):
                        state["status"] = following
                        commands.append(("ActuatorAction", {"mode": mode, "alarm": False}))
                        effects.update(("actuator", mode))
                        if action == "exit":
                            effects.add("early_exit")
                        break
    return {"accepted": True, "truck_id": state["truck_id"], "zones": zones, "task_status": state["status"],
            "commands": [{"command_name": name, "paras": paras, "status": "applied", "result_code": 0}
                         for name, paras in commands]}, effects


def replay_geofence(env: Env, md: str):
    """6.6 的围栏样例必须是一条自洽的时间线：用服务端规则逐条回放，响应要和推算结果全等。"""
    body = endpoint_section(md, "POST", f"{API_PREFIX}/trucks/{{truck_id}}/geofence-events")
    samples = [try_json(text) for _, text in fences(body, "json")]
    setup, samples = (samples[0], samples[1:]) if samples else (None, [])
    # 第一段是时间线的起点：调度员事先经控制代理下发的 EdgePolicy，关掉了自动前照灯
    ready = isinstance(setup, dict) and setup.get("command_name") == "EdgePolicy" and isinstance(setup.get("paras"), dict) \
        and set(setup["paras"]) == set(BASE_POLICY) and setup["paras"]["auto_headlight"] is False
    env.check("twin.geofence.start_policy", ready,
              "6.6 的第一段样例应是起点策略：经控制代理下发的一条关掉自动前照灯的 EdgePolicy，否则看不出矿洞暗区进出时的恢复")
    paired = ready and len(samples) >= 2 and len(samples) % 2 == 0 and all(sample is not None for sample in samples)
    env.check("twin.geofence.pairs", paired, "6.6 起点之后的 JSON 样例应成对出现（请求、响应），且都能解析")
    if not paired:
        return
    state = {"truck_id": setup.get("truck_id"), "task_type": "HAUL", "status": "TO_LOAD", "zones": [], "entered": {},
             "before": {}, "policy": dict(setup["paras"])}  # 时间线起点：运石任务刚派发，不在任何围栏里
    env.check("twin.geofence.truck", state["truck_id"] in TRUCKS, f"围栏样例的 truck_id 应是 {tuple(TRUCKS)} 之一")
    covered = set()
    for request, reply in zip(samples[::2], samples[1::2]):
        zone, action, at = (request.get(key) for key in ("zone", "event", "at")) if isinstance(request, dict) else ("?",) * 3
        label = f"twin.geofence.replay {zone} {action} {at}"
        shaped = isinstance(request, dict) and {"zone", "event", "at"} <= set(request)
        if not shaped or request.get("zone") not in GEOFENCES or request.get("event") not in GEOFENCE_ACTIONS:
            env.check(label, False, f"围栏上报请求字段不合法: {request}")
            continue
        try:
            expected, effects = geofence_reply(request, state)
        except (ValueError, KeyError, TypeError) as error:
            env.check(label, False, f"围栏上报无法回放: {error!r}")
            continue
        env.check(label, reply == expected, "按 6.6、7.2、8 的规则回放，响应应为 "
                  f"{json.dumps(expected, ensure_ascii=False)}，文档写的是 {json.dumps(reply, ensure_ascii=False)}")
        covered |= effects
    for effect, why in (("headlight_on", "进入矿洞暗区打开自动前照灯"), ("headlight_off", "离开矿洞暗区恢复"),
                        ("limit_40", "进入坡道限速"), ("limit_100", "离开坡道恢复限速"), ("LOAD", "进入装料位开始装料"),
                        ("DUMP", "进入卸料位开始卸料"), ("early_exit", "未满 3 s 离开装卸位退回"),
                        ("ignored", "重复 enter 或多余 exit 被忽略"), ("dwell_done", "停留满 3 s 任务推进")):
        env.check(f"twin.geofence.covers {effect}", effect in covered, f"6.6 的时间线应覆盖“{why}”")
    held = section(md, r"状态转移")[1]
    hold_replies = [value for _, text in fences(held, "json") for value in [try_json(text)]
                    if isinstance(value, dict) and value.get("task_status") == "SAFETY_HOLD"]
    env.check("twin.geofence.hold", any(r.get("commands") == [] and r.get("zones") for r in hold_replies),
              "7.2 应有 SAFETY_HOLD 期间的围栏响应样例：zones 照常更新，commands 为空数组")


EVENT_DETAIL_FIELDS = ("label", "confidence", "distance_m", "bbox", "frame_source", "frame_id")


def check_story(env: Env, flat):
    """全文的样例必须是同一个故事：任务 history 只追加、状态衔接合法、时间递增；同一个 event_id 的字段处处相同，
    受理时间不早于发生时间；事件受理响应里的命令结果结构一致。"""
    tasks = {}
    for task in dicts_with(flat, "task_id", "status", "history"):
        task_id, history = task["task_id"], task["history"]
        label = f"任务 {task_id}"
        shaped = bool(history) and all(isinstance(h, dict) and {"status", "at", "event"} <= set(h) for h in history)
        env.check(f"twin.story.task_shape {task_id}", shaped, f"{label} 的 history 为空或缺少 status / at / event")
        if not shaped:
            continue
        tasks.setdefault(task_id, []).append(task)
        try:
            marks = [parse_time(h["at"]) for h in history]
            created, updated = parse_time(task["created_at"]), parse_time(task["updated_at"])
        except (ValueError, KeyError, TypeError) as error:
            env.check(f"twin.story.task_time {task_id}", False, f"{label} 的时间无法解析: {error!r}")
            continue
        env.check(f"twin.story.task_time {task_id}", created == marks[0] and updated == marks[-1] and marks == sorted(marks),
                  f"{label} 的 created_at / updated_at 应等于 history 首尾的时间，且 history 时间不减: {history}")
        env.check(f"twin.story.task_head {task_id}", history[0]["status"] in ("TO_LOAD", "HAULING")
                  and "dispatch" in history[0]["event"], f"{label} 的 history 应从派发开始: {history[0]}")
        env.check(f"twin.story.task_tail {task_id}", history[-1]["status"] == task["status"],
                  f"{label} 的 status 应等于 history 最后一项: {history[-1]}")
        steps = [(a["status"], b["status"]) for a, b in zip(history, history[1:])]
        illegal = [f"{a}->{b}" for a, b in steps if b not in ALLOWED_TASK_STEPS.get(a, set())]
        env.check(f"twin.story.task_steps {task_id}", not illegal, f"{label} 的 history 里有状态机不允许的衔接: {illegal}")
        held = task.get("held_from")
        env.check(f"twin.story.task_held_from {task_id}",
                  (task["status"] == "SAFETY_HOLD" and held == history[-2]["status"] and len(history) >= 2)
                  or (task["status"] != "SAFETY_HOLD" and held is None),
                  f"{label} 的 held_from 应是进入 SAFETY_HOLD 之前的阶段，不处于 SAFETY_HOLD 时应为 null")
    for task_id, seen in tasks.items():
        ordered = sorted(seen, key=lambda t: len(t["history"]))
        for shorter, longer in zip(ordered, ordered[1:]):
            size = len(shorter["history"])
            env.check(f"twin.story.task_append_only {task_id}", longer["history"][:size] == shorter["history"],
                      f"任务 {task_id} 在不同样例里的 history 应只追加不改写: {shorter['history']} 不是 {longer['history']} 的前缀")

    events = {}
    for event in dicts_with(flat, *EVENT_FIELDS):
        fingerprint = json.dumps({key: event.get(key) for key in EVENT_FIELDS + EVENT_DETAIL_FIELDS}, sort_keys=True,
                                 ensure_ascii=False)
        events.setdefault(event["event_id"], set()).add(fingerprint)
        if "received_at" in event:
            try:
                received, occurred = parse_time(event["received_at"]), parse_time(event["occurred_at"])
                env.check(f"twin.story.event_time {event['event_id']}", received >= occurred,
                          f"事件 {event['event_id']} 的 received_at 不应早于 occurred_at")
            except ValueError as error:
                env.check(f"twin.story.event_time {event['event_id']}", False, f"事件时间无法解析: {error!r}")
    for event_id, fingerprints in events.items():
        env.check(f"twin.story.event_identity {event_id}", len(fingerprints) == 1,
                  f"同一个 event_id 在全文各处的字段应一致，实际出现了 {len(fingerprints)} 种写法: {sorted(fingerprints)}")
    outcomes = {"applied", "confirmed", "rejected", "failed"}
    accepted = (b for b in flat if isinstance(b, dict) and "accepted" in b and "event_id" in b
                and isinstance(b.get("commands"), list))
    for reply in accepted:
        for command in reply["commands"]:
            name = f"twin.story.event_command {reply['event_id']} {command.get('command_name')}"
            status = command.get("status")
            env.check(name, status in outcomes, f"事件受理响应里的命令 status 非法: {command}")
            env.check(name + " result",
                      (status == "failed" and command.get("error_code") in ERROR_CODES
                       and "result_code" not in command)
                      or (status in outcomes - {"failed"} and isinstance(command.get("result_code"), int)
                          and "error_code" not in command),
                      f"事件受理响应里 failed 应带 error_code，其余带整数 result_code: {command}")


def ac1_twin(env: Env, md: str, blocks):
    env.ac = "AC1"
    if md is None:
        return
    flat = [value for _, value in blocks]
    check_endpoints(env, md, "twin", ENDPOINTS)

    # --- 车队快照：属性名原样透传，不让大屏和车机再改名 ---
    fleet = next((b for b in flat if isinstance(b, dict) and isinstance(b.get("trucks"), list)), None)
    env.check("twin.fleet", fleet is not None and fleet.get("mode") in ("mock", "live"), "缺少车队快照样例（mode + trucks）")
    kinds = {}
    for truck in dicts_with(fleet, "truck_id", "kind", "telemetry"):
        name, kind = truck["truck_id"], truck["kind"]
        kinds[name] = kind
        env.check(f"twin.fleet.{name}.telemetry", set(truck["telemetry"]) == set(SPEC_PROPERTIES),
                  f"{name} 的 telemetry 属性集合不符")
        env.check(f"twin.fleet.{name}.kind", kind in ("real", "sim"), f"{name} 的 kind 应为 real 或 sim")
        env.check(f"twin.fleet.{name}.zones", set(truck.get("zones", [])) <= set(GEOFENCES), f"{name} 的 zones 含未知围栏")
        source = set(truck.get("telemetry_source", {}))
        env.check(f"twin.fleet.{name}.source", {"kind", "observed_at", "reported_at", "age_ms"} <= source,
                  f"{name} 缺少数据来源时间戳 telemetry_source")
        task = truck.get("task")
        if task is not None:
            env.check(f"twin.fleet.{name}.task", task.get("status") in TASK_STATES, f"{name} 的任务状态非法: {task.get('status')}")
    env.check("twin.trucks", kinds == TRUCKS, f"车队样例的车号与类型应为 {TRUCKS}，实际 {kinds}")
    env.check("twin.trucks", in_json(flat, "DEMO-01") and in_json(flat, "SIM-02"), "样例里缺少 DEMO-01 或 SIM-02")

    # --- 任务对象与状态机 ---
    statuses = {t.get("status") for t in dicts_with(flat, "task_id", "truck_id", "task_type", "status")}
    env.check("twin.task.states_in_json", set(TASK_STATES) <= statuses,
              f"JSON 样例里缺少任务状态: {sorted(set(TASK_STATES) - statuses)}")
    for task in dicts_with(flat, "task_id", "status", "history"):
        env.check("twin.task.history", all(h.get("status") in TASK_STATES and "at" in h for h in task["history"]),
                  f"任务 {task['task_id']} 的 history 非法")
    _, machine = section(md, r"调度任务与安全状态机")
    rows = table_rows(machine)
    for current, event, nxt in SPEC_TRANSITIONS:
        hit = any(current in row[0] and nxt in row[2] and event in " ".join(row) for row in rows if len(row) >= 3)
        env.check(f"twin.machine {current}->{nxt}", hit, f"状态表缺少 {current} --{event}--> {nxt}")
    for state in RUNNING_STATES:
        env.check(f"twin.machine {state}->SAFETY_HOLD",
                  any(state in row[0] and "SAFETY_HOLD" in row[2] for row in rows if len(row) >= 3),
                  f"状态表缺少 {state} -> SAFETY_HOLD")
    for task_type in TASK_TYPES:
        env.check(f"twin.task_type {task_type}", in_json(flat, task_type), f"样例里缺少任务类型 {task_type}")

    # --- 围栏 ---
    env.check("twin.geofence.zones", all(in_json(flat, z) for z in GEOFENCES), "样例里缺少围栏枚举")
    env.check("twin.geofence.actions", all(in_json(flat, a) for a in GEOFENCE_ACTIONS), "样例里缺少 enter / exit")
    _, fence = section(md, r"电子围栏与命中策略")
    fence_rows = table_rows(fence)
    header = fence_rows[0] if fence_rows else []
    env.check("twin.geofence.table", "进入时" in header, f"围栏策略表需要“进入时”一列: {header}")
    column = header.index("进入时") if "进入时" in header else None
    for zone, keyword in (("DARK_ZONE", "auto_headlight"), ("LOAD_ZONE", "LOADING"), ("DUMP_ZONE", "DUMPING"),
                          ("RAMP_ZONE", "speed_limit_pct")):
        row = next((r for r in fence_rows[1:] if r and zone in r[0]), None)
        action = row[column] if row is not None and column is not None and column < len(row) else ""
        env.check(f"twin.geofence.policy {zone}", keyword in action,
                  f"围栏策略表缺少 {zone} 进入时的动作（{keyword}）")
    ramp = command_sends(flat, "EdgePolicy")
    env.check("twin.geofence.ramp_limit", any(s["paras"].get("speed_limit_pct") == RAMP_ZONE_SPEED_LIMIT for s in ramp),
              f"缺少坡道限速 {RAMP_ZONE_SPEED_LIMIT}% 的 EdgePolicy 下发样例")
    replay_geofence(env, md)

    # --- 2×2 画面源可选字段（#13 向后兼容扩展） ---
    for heartbeat in (b for b in flat if isinstance(b, dict) and "ts" in b and "app_version" in b and "frame_source" in b):
        env.check("twin.heartbeat.frame_source", heartbeat.get("frame_source") in (None, "camera", "sample", "twin"),
                  f"心跳 frame_source 非法: {heartbeat.get('frame_source')}")
        env.check("twin.heartbeat.scene_mode", heartbeat.get("scene_mode") in (None, "reality", "twin"),
                  f"心跳 scene_mode 非法: {heartbeat.get('scene_mode')}")
        env.check("twin.heartbeat.camera_facing", heartbeat.get("camera_facing") in (None, "front", "rear"),
                  f"心跳 camera_facing 非法: {heartbeat.get('camera_facing')}")
    env.check("twin.heartbeat.combo",
              any(isinstance(b, dict) and b.get("scene_mode") and b.get("camera_facing")
                  and b.get("frame_source") in ("camera", "twin")
                  for b in flat),
              "缺少同时携带 scene_mode 与 camera_facing 的心跳样例")
    # --- DetectionEvent ---
    events = [e for e in dicts_with(flat, *EVENT_FIELDS)]
    env.check("twin.event.sample", bool(events), "缺少 DetectionEvent 样例")
    for event in events:
        label = f"DetectionEvent {event.get('event_id')}"
        env.check("twin.event.scenario",
                  event["scenario"] in EVENT_SCENARIOS and event["event_type"] == EVENT_TYPES.get(event["scenario"]),
                  f"{label} 的场景与事件类型不配对")
        env.check("twin.event.severity", event["severity"] in EVENT_SEVERITIES, f"{label} 的 severity 非法")
        env.check("twin.event.debounce", set(DEBOUNCE_FIELDS) <= set(event["debounce"]), f"{label} 缺少防抖字段 {DEBOUNCE_FIELDS}")
        env.check("twin.event.truck", event["truck_id"] in TRUCKS, f"{label} 的 truck_id 非法")
        env.check("twin.event.frame_source", event.get("frame_source") in (None, "camera", "sample", "twin"),
                  f"{label} 的 frame_source 非法")
        env.check("twin.event.scene_mode", event.get("scene_mode") in (None, "reality", "twin"),
                  f"{label} 的 scene_mode 非法")
        env.check("twin.event.camera_facing", event.get("camera_facing") in (None, "front", "rear"),
                  f"{label} 的 camera_facing 非法")
        if event.get("frame_source") == "twin":
            env.check("twin.event.twin_mode", event.get("scene_mode") == "twin",
                      f"{label} 的 frame_source=twin 时应带 scene_mode=twin")
    env.check("twin.event.twin_sample", any(e.get("frame_source") == "twin" for e in events),
              "缺少 frame_source=twin 的 DetectionEvent 样例")
    for scenario, event_type in EVENT_TYPES.items():
        paired = any(e["scenario"] == scenario and e["event_type"] == event_type for e in events)
        env.check(f"twin.event.pair {scenario}", paired,
                  f"缺少 {scenario} / {event_type} 样例")
    env.check("twin.event.severities", all(any(e["severity"] == s for e in events) for s in EVENT_SEVERITIES),
              "样例里 HIGH 与 CRITICAL 各至少一条")
    received = any(isinstance(b, dict) and b.get("accepted") is True and isinstance(b.get("commands"), list)
                   for b in flat)
    env.check("twin.event.response", received, "缺少检测事件受理响应（accepted + commands）")
    check_story(env, flat)
    sends = command_sends(flat)
    locked = any(s["command_name"] == "CarEnable" and s["paras"].get("armed") is False for s in sends)
    alarmed = any(s["command_name"] == "ActuatorAction" and s["paras"].get("mode") == "ALARM"
                  and s["paras"].get("alarm") is True for s in sends)
    env.check("twin.event.hold_commands", locked and alarmed,
              "缺少安全事件触发的车端命令（CarEnable 锁死 + ActuatorAction ALARM）")

    # --- 控制代理 ---
    proxies = [p for p in dicts_with(flat, "truck_id", "service_id", "command_name", "paras")
               if isinstance(p["paras"], dict)]
    env.check("twin.proxy.request", bool(proxies) and all(
        p["service_id"] == SERVICE_ID and p["command_name"] in SPEC_COMMANDS
        and set(p["paras"]) == set(SPEC_COMMANDS[p["command_name"]])
        and all(matches(p["paras"][k], *SPEC_COMMANDS[p["command_name"]][k]) for k in p["paras"]) for p in proxies),
        "控制代理请求样例必须符合 2.4–2.8 的命令定义")
    replies = [r for r in dicts_with(flat, "command_name", "result_code", "response_paras")]
    env.check("twin.proxy.response", bool(replies) and all(r["result_code"] == 0 for r in replies),
              "控制代理 200 响应样例的 result_code 应为 0")
    env.check("twin.proxy.mock", any(r.get("command_id") is None for r in replies),
              "控制代理应有 mock 模式的回执样例（command_id 为 null）")
    health = [h for h in flat if isinstance(h, dict) and {"status", "mode", "iotda_configured"} <= set(h)]
    healthy = all(h["status"] == "ok" and isinstance(h["iotda_configured"], bool) for h in health)
    env.check("twin.health", {h.get("mode") for h in health} == {"mock", "live"} and healthy,
              "health 样例应覆盖 mock 与 live 两种模式，status 为 ok，iotda_configured 为布尔值")

    # --- 遥测历史 ---
    history = next((b for b in flat if isinstance(b, dict) and isinstance(b.get("samples"), list)), None)
    env.check("twin.telemetry", history is not None and bool(history["samples"]) and all(
        {"ts", "values"} <= set(s) and set(s["values"]) == set(SPEC_PROPERTIES) for s in history["samples"]),
              "遥测历史样例应为 samples[].{ts, values}，values 含 10 个属性")

    # --- WebSocket ---
    messages = [m for m in dicts_with(flat, "type", "seq", "server_time", "data")]
    env.check("twin.ws.envelope", bool(messages) and all(m["type"] in WS_TYPES for m in messages),
              "WS 报文样例应为 {type, seq, server_time, data}")
    for name in WS_TYPES:
        env.check(f"twin.ws.type {name}", any(m["type"] == name for m in messages), f"缺少 WS 报文 {name}")

    # --- 错误码 ---
    codes = {e["error"]["code"] for e in flat if isinstance(e, dict) and isinstance(e.get("error"), dict)}
    env.check("twin.error.envelope", set(ERROR_CODES) <= codes, f"错误包络样例缺少: {sorted(set(ERROR_CODES) - codes)}")
    _, errors = section(md, r"错误码表")
    rows = table_rows(errors)
    for code, status in ERROR_CODES.items():
        row = next((r for r in rows if code in [cell.strip("`") for cell in r]), None)
        env.check(f"twin.error.table {code}", row is not None and str(status) in row, f"错误码表缺少 {code}（HTTP {status}）")


# ---- 读取既有接线资料（标准库解析 Office XML）----
def office_rows(path: Path, kind: str):
    """返回表格的文本行 [[单元格...]]；kind 为 xlsx 时读第 1 张工作表，为 docx 时读正文全部表格。"""
    cells = []
    with zipfile.ZipFile(path) as archive:
        if kind == "xlsx":
            main = "{http://schemas.openxmlformats.org/spreadsheetml/2006/main}"
            shared = ["".join(t.text or "" for t in si.iter(main + "t"))
                      for si in ET.fromstring(archive.read("xl/sharedStrings.xml")).iter(main + "si")] \
                if "xl/sharedStrings.xml" in archive.namelist() else []
            sheet = ET.fromstring(archive.read("xl/worksheets/sheet1.xml"))
            for row in sheet.iter(main + "row"):
                line = []
                for cell in row.iter(main + "c"):
                    value = cell.find(main + "v")
                    if cell.get("t") == "s" and value is not None:
                        line.append(shared[int(value.text)])
                    elif cell.get("t") == "inlineStr":
                        line.append("".join(t.text or "" for t in cell.iter(main + "t")))
                    else:
                        line.append(value.text if value is not None else "")
                cells.append(line)
        else:
            word = "{http://schemas.openxmlformats.org/wordprocessingml/2006/main}"
            body = ET.fromstring(archive.read("word/document.xml")).find(word + "body")
            for row in body.iter(word + "tr"):
                cells.append(["".join(t.text or "" for t in paragraph.iter(word + "t"))
                              for column in row.findall(word + "tc") for paragraph in column.iter(word + "p")])
    return [line for line in cells if any(line)]


def doc_lines(path: Path):
    """接线资料的文本行：xlsx/docx 取表格行，接线示例取每条示例的说明。文件缺失时返回空列表。"""
    if not path.is_file():
        return []
    if path.suffix == ".json":
        wiring = try_json(read_text(path))
        examples = wiring.get("examples") if isinstance(wiring, dict) else None
        return [[example.get("note", "")] for example in examples if isinstance(example, dict)] \
            if isinstance(examples, list) else []
    return office_rows(path, "xlsx" if path.suffix == ".xlsx" else "docx")


def pins_in(text: str):
    """提取文本里提到的引脚，展开 PF0~PF4、PA13/14/15 这类简写。"""
    found = {f"P{port}{number}" for port, number in PIN_NAME.findall(text)}
    for port, start, end in PIN_RANGE.findall(text):
        found.update(f"P{port}{number}" for number in range(int(start), int(end) + 1))
    for match in PIN_LIST.finditer(text):
        port = match.group(1)
        for item in match.group(0).split("/"):
            part = re.fullmatch(r"\s*(?:P([A-G]))?(\d{1,2})\s*", item)
            port = part.group(1) or port
            found.add(f"P{port}{part.group(2)}")
    return found


def doc_pin_records(lines):
    """{引脚: (提到的行数, 记为在用的行数)}。带“未使用”等字样的行不算在用。"""
    mentioned, in_use = {}, {}
    for line in lines:
        text = " | ".join(cell for cell in line if cell)
        for pin in pins_in(text):
            mentioned[pin] = mentioned.get(pin, 0) + 1
            if not any(marker in text for marker in UNUSED_MARKERS):
                in_use[pin] = in_use.get(pin, 0) + 1
    return {pin: (count, in_use.get(pin, 0)) for pin, count in mentioned.items()}


def firmware_pins(folder: Path):
    """v0.1 固件源码里初始化或写过的引脚。认三种写法：HAL_GPIO_Init 之前最近的 var.Pin 赋值里的
    GPIO_PIN_n 字面量、HAL_GPIO_WritePin/TogglePin 的字面量参数、结构体数组字面量 {GPIOx, GPIO_PIN_n, …}。
    结构体字面量的首项是端口；后面各项的端口看该成员在 HAL_GPIO_WritePin 里的用法——第二个参数写成
    var.member 时，第一个参数是 GPIOx 就用 GPIOx，是 var.<首成员> 就沿用字面量里的端口。"""
    pins = set()
    for path in sorted(folder.glob("*")) if folder.is_dir() else []:
        if path.suffix not in (".cpp", ".hpp", ".c", ".h"):
            continue
        text = read_text(path)
        for init in re.finditer(r"HAL_GPIO_Init\s*\(\s*GPIO([A-G])\s*,\s*&\s*(\w+)\s*\)", text):
            assigned = list(re.finditer(r"\b" + re.escape(init.group(2)) + r"\.Pin\s*=\s*([^;]+);", text[:init.start()]))
            if assigned:
                pins.update(f"P{init.group(1)}{number}" for number in re.findall(r"GPIO_PIN_(\d+)", assigned[-1].group(1)))
        pins.update(f"P{port}{number}" for port, number in re.findall(
            r"HAL_GPIO_(?:Write|Toggle)Pin\s*\(\s*GPIO([A-G])\s*,\s*GPIO_PIN_(\d+)", text))
        for brace in re.finditer(r"\{\s*GPIO([A-G])\s*,\s*((?:GPIO_PIN_\d+\s*,?\s*)+)\}", text):
            port, numbers = brace.group(1), re.findall(r"GPIO_PIN_(\d+)", brace.group(2))
            pins.add(f"P{port}{numbers[0]}")
            definitions = list(re.finditer(r"struct\s+\w+\s*\{([^}]*)\}", text[:brace.start()]))
            members = re.findall(r"(\w+)\s*;", definitions[-1].group(1)) if definitions else []
            if len(members) != len(numbers) + 1:
                continue
            for member, number in zip(members[1:], numbers):
                use = re.search(r"HAL_GPIO_WritePin\s*\(\s*([^,]+?)\s*,\s*\w+\." + re.escape(member) + r"\s*,", text)
                if not use:
                    continue
                argument = use.group(1)
                if re.fullmatch(r"GPIO[A-G]", argument):
                    pins.add(f"P{argument[4:]}{number}")
                elif re.fullmatch(r"\w+\." + re.escape(members[0]), argument):
                    pins.add(f"P{port}{number}")
    return pins


def check_pin_sources(env: Env, rows, header, pin_column, function_column):
    """5.1 的“来源”列：列出的资料必须确有该引脚的记录，把该引脚记为在用的资料必须列出。"""
    source_column = header.index("来源")
    records = {label: doc_pin_records(doc_lines(env.root / relative)) for label, relative in PIN_LABELS.items()
               if (env.root / relative).is_file()}
    firmware = firmware_pins(env.root / FIRMWARE_DIR)
    for row in rows[1:]:
        row_pins = re.findall(r"P[A-G]\d{1,2}", row[pin_column]) if len(row) > pin_column else []
        if not row_pins:
            continue
        function = row[function_column]
        where = f"5.1“{function}”一行"
        before = len(env.failures)
        cell = row[source_column] if len(row) > source_column else ""
        listed = dict(PIN_LABELS) if ALL_PIN_DOCS in cell else \
            {label: relative for label, relative in PIN_LABELS.items() if label in cell}
        if not listed and FIRMWARE_SOURCE not in cell:
            env.check(f"pins.sources {function}", False, f"{where}的“来源”列是空的或无法识别: {cell!r}")
        for pin in row_pins:
            for label in listed:
                if label in records and not records[label].get(pin, (0, 0))[0]:
                    env.check(f"pins.sources {function}", False, f"{where}列了{label}，但{label}里没有 {pin} 的记录")
            if FIRMWARE_SOURCE in cell and pin not in firmware:
                env.check(f"pins.sources {function}", False, f"{where}列了{FIRMWARE_SOURCE}，但 {FIRMWARE_DIR} 里没有驱动 {pin}")
            for label, hits in records.items():
                if hits.get(pin, (0, 0))[1] and label not in listed:
                    env.check(f"pins.sources {function}", False,
                              f"{label}把 {pin} 记为在用，{where}的“来源”列应列出{label}")
        if len(env.failures) == before:
            env.passed.append((env.ac, f"pins.sources {function}"))


def ac2_pins(env: Env, md: str):
    env.ac = "AC2"
    if md is None:
        return
    title, pins = section(md, r"引脚分配表")
    env.check("pins.table", bool(title), "缺少引脚分配表")
    if not title:
        return
    rows = table_rows(pins)
    header = rows[0] if rows else []
    env.check("pins.table.columns", {"功能", "引脚", "来源"} <= set(header),
              f"引脚分配表的表头需要“功能”“引脚”“来源”三列: {header}")
    if "引脚" not in header:
        return
    pin_column, function_column = header.index("引脚"), header.index("功能")
    owner = {}  # 引脚 -> 所在行
    for row in rows[1:]:
        for pin in re.findall(r"P[A-G]\d{1,2}", row[pin_column]):
            owner.setdefault(pin, []).append(row)
    for function, pin, keyword in EXPECTED_PINS:
        hit = owner.get(pin, [])
        env.check(f"pins.contract {pin}", len(hit) == 1 and function in hit[0][function_column],
                  f"引脚 {pin} 应恰好出现在一行，且功能列含“{function}”: {hit}")
        if hit and keyword:
            env.check(f"pins.contract {pin}", keyword in " ".join(hit[0]), f"引脚 {pin} 的一行应写明 {keyword}")
    duplicated = sorted(pin for pin, found in owner.items() if len(found) > 1)
    env.check("pins.unique", not duplicated, f"同一引脚被分配到多行，定义互相矛盾: {duplicated}")
    # 数据手册：TIM2 默认通道只有 PA0..PA3；PA6/PA7 是 TIM3_CH1/CH2
    wrong = sorted(pin for pin, found in owner.items() if "TIM2_CH" in " ".join(found[0]) and pin not in DATASHEET_TIM2)
    env.check("pins.datasheet.tim2", not wrong, f"这些引脚不属于 TIM2，不能标成 TIM2 通道: {wrong}")

    for source, expectations in PIN_SOURCES.items():
        lines = doc_lines(env.root / source)
        env.check(f"pins.source {Path(source).name}", bool(lines), f"接线资料缺失或为空: {source}")
        for pin, keyword in expectations.items():
            env.check(f"pins.source {Path(source).name} {pin}",
                      any(pin in cell and keyword in " ".join(line) for line in lines for cell in line),
                      f"{source} 里找不到“{pin} … {keyword}”的记录，契约与接线资料不一致或资料已变更")
    if "来源" in header:
        check_pin_sources(env, rows, header, pin_column, function_column)
    _, notes = section(md, r"与既有资料不一致")
    for token in ("APDS", "PC6", "SU-03T", "PG2~PG11", "TIM2", "PB9"):
        env.check(f"pins.conflict_note {token}", token in notes, f"“与既有资料不一致的处理”一节应登记 {token}")


def ac2_consistency(env: Env, md: str, blocks):
    env.ac = "AC2"
    if md is None:
        return
    flat = [value for _, value in blocks]
    _, defaults = section(md, r"边缘自治默认参数")
    default_rows = table_rows(defaults)

    def rule(label, pattern):
        row = next((r for r in default_rows if label in " ".join(r)), None)
        found = re.search(pattern, " ".join(row)) if row else None
        return float(found.group(1)) if found else None

    watchdog = rule("运动看门狗", r"(\d+)\s*ms")
    motion = re.search(r"min\(duration_ms,\s*(\d+)\)", md)
    env.check("consistency.watchdog", watchdog is not None and motion is not None and int(motion.group(1)) == watchdog,
              "2.6 的 min(duration_ms, N) 与 4.2 的运动看门狗毫秒数应一致")
    head_on, head_off = rule("开灯阈值", r"(\d+(?:\.\d+)?)%"), rule("关灯阈值", r"(\d+(?:\.\d+)?)%")
    fan_off, fan_full = rule("起转温度", r"(\d+(?:\.\d+)?)\s*°C"), rule("满速温度", r"(\d+(?:\.\d+)?)\s*°C")
    env.check("consistency.thresholds", None not in (head_on, head_off, head_on, fan_off, fan_full),
              "4.2 的阈值行应能解析出数值")

    for truck in dicts_with(flat, "truck_id", "kind", "telemetry", "policy"):
        label = f"车辆快照 {truck['truck_id']}"
        values, policy = truck["telemetry"], truck["policy"]
        mask = values["LampMask"]
        if values["SafetyHold"]:
            env.check("consistency.hold_disarms", values["MotorArmed"] is False and values["SpeedPct"] == 0,
                      f"{label}: SafetyHold=true 时必须 MotorArmed=false 且 SpeedPct=0")
        if not values["MotorArmed"]:
            env.check("consistency.locked_stops", values["SpeedPct"] == 0, f"{label}: MotorArmed=false 时 SpeedPct 应为 0")
        env.check("consistency.speed_limit", abs(values["SpeedPct"]) <= policy["speed_limit_pct"],
                  f"{label}: |SpeedPct| 不能超过 speed_limit_pct")
        expected = (0 if values["MotorArmed"] else 2) | (4 if values["ActuatorMode"] in ("LOAD", "DUMP") else 0) \
            | (8 if values["FanPct"] > 0 else 0) | (16 if truck["kind"] == "real" and truck["online"] else 0)
        if not policy["auto_headlight"] or values["LightPct"] >= head_off:
            expected |= 0
            env.check("consistency.lamp_mask", mask == expected,
                      f"{label}: 按 4.3 的点亮规则 LampMask 应为 {expected}，样例写了 {mask}")
        elif values["LightPct"] <= head_on:
            env.check("consistency.lamp_mask", mask == expected | 1,
                      f"{label}: 按 4.3 的点亮规则 LampMask 应为 {expected | 1}，样例写了 {mask}")
        else:
            env.check("consistency.lamp_mask", mask & ~1 == expected,
                      f"{label}: 除前照灯外 LampMask 应为 {expected}，样例写了 {mask}")
        if truck.get("telemetry_source", {}).get("kind") == "sim" and policy["auto_fan"]:
            fan = 0 if values["Temp"] <= fan_off else 100 if values["Temp"] >= fan_full \
                else round(100 * (values["Temp"] - fan_off) / (fan_full - fan_off))
            env.check("consistency.fan_curve", values["FanPct"] == fan,
                      f"{label}: 按 4.2 的风扇曲线 FanPct 应为 {fan}，样例写了 {values['FanPct']}")


def ac3_outdated(env: Env):
    env.ac = "AC3"
    index = read_text(env.root / "records" / "README.txt")
    env.check("outdated.records_index", "第三课" in index and "smartmine-contract" in index,
              "records/README.txt 应标注第三课转写里的“车被拆坏”只是课堂轶事，并指向契约")
    for relative in MOTOR_POWER_STEPS:
        text = read_text(env.root / relative)
        for number, line in enumerate(text.splitlines(), 1):
            if "电机动力供电" in line:
                env.check(f"outdated.motor_power {relative}:{number}", "v0.1" in line and "smartmine-contract" in line,
                          f"{relative}:{number} 的“断开电机动力供电”应标明只适用于 v0.1 固件并链接契约")
    lecture = read_text(env.root / "notes" / "第二课_接线与上云_要点.md")
    body = lecture[lecture.find("### 2.4"):lecture.find("### 2.5")]
    errata = "smartmine-contract" in body and all(pin in body for pin in ("PB6", "PB7", "PC0", "PC1", "PC3", "PC4"))
    env.check("outdated.lecture_pins", errata,
              "notes/第二课_接线与上云_要点.md 的 2.4 节应有引脚勘误并链接契约")
    todo = read_text(env.root / "TODO.md")
    env.check("outdated.todo", "smartmine-contract" in todo, "TODO.md 里“先确定字段、单位和回读规则”一项应指向契约")
    for relative in CURRENT_STATE_DOCS:
        start = env.root / relative
        files = [start] if start.is_file() else sorted(p for p in start.rglob("*.md") if "node_modules" not in p.parts)
        for path in files:
            lines = read_text(path).splitlines()
            for number, line in enumerate(lines, 1):
                if not MOTOR_UNAVAILABLE.search(line):
                    continue
                context = " ".join(lines[max(0, number - 2):number + 1])
                env.check(f"outdated.scan {path.relative_to(env.root).as_posix()}:{number}",
                          any(mark in context for mark in ANNOTATION),
                          f"未标注的“电机不可用”类表述: {line.strip()[:80]}")


def heading_slugs(path: Path):
    """按 GitHub 规则生成标题锚点：小写、去掉标点、空格变连字符。"""
    return {re.sub(r"[^\w\- ]", "", title.lower()).replace(" ", "-") for _, title, _ in headings(read_text(path))}


def ac4_index(env: Env, md: str):
    env.ac = "AC4"
    if md is None:
        return
    for relative, target in MODULE_ENTRIES:
        text = read_text(env.root / relative)
        env.check(f"index.link {relative}", re.search(r"\]\(" + re.escape(target) + r"(#[^)\s]*)?\)", text) is not None,
                  f"{relative} 应有指向 {target} 的链接")
    _, guide = section(md, r"按任务取用")
    env.check("index.guide", bool(guide), "缺少“按任务取用”一节")
    for ticket in TICKETS:
        hit = next((row for row in table_rows(guide) if f"#{ticket}" in " ".join(row)), None)
        env.check(f"index.guide #{ticket}", hit is not None and any("](#" in cell for cell in hit),
                  f"按任务取用表应有一行指向 #{ticket}，并带章节内链")
    _, changes = section(md, r"变更记录")
    env.check("index.changelog", any("v0.2.0" in " ".join(row) for row in table_rows(changes)), "缺少变更记录表（v0.2.0）")
    # 与 Spec 原文不同或原文没写的取舍要逐条写出来，不能静默决定
    _, decisions = section(md, r"待总控确认的取舍")
    decision_text = " ".join(" ".join(row) for row in table_rows(decisions))
    for token, why in (("HIGH", "触发 SAFETY_HOLD 的级别"), ("min(duration_ms, 500)", "生效时长与看门狗"),
                       ("ALARM", "SafetyHold 的置位与清除"), ("EdgePolicy", "前照灯与风扇只能经策略控制"),
                       ("鉴权", "孪生服务自身不做鉴权"), ("运行态", "任务不在运行态时收到事件")):
        env.check(f"index.decision {why}", token in decision_text, f"“待总控确认的取舍”一节应写明{why}（{token}）")
    env.check("index.check_command", "tools/check_contract.py" in md, "契约开头应写明校验命令")
    # 契约里的每个链接：目标文件存在，标题锚点存在
    base = (env.root / CONTRACT).parent
    broken = []
    for label, target in re.findall(r"\[([^\]]*)\]\(([^)\s]+)\)", md):
        if re.match(r"^[a-z]+:", target):
            continue
        file_part, _, anchor = target.partition("#")
        destination = (base / file_part) if file_part else env.root / CONTRACT
        if not destination.is_file():
            broken.append(f"{label} -> {target}（文件不存在）")
        elif anchor and destination.suffix == ".md" and anchor not in heading_slugs(destination):
            broken.append(f"{label} -> {target}（没有这个标题锚点）")
    env.check("index.links_resolve", not broken, "契约里有失效链接: " + "; ".join(broken[:8]))


def run(root: Path, only=()) -> Env:
    env = Env(root)
    path = root / CONTRACT
    md = read_text(path) if path.is_file() else None
    blocks, env.parse_errors = [], []
    if md is not None:
        for number, body in fences(md, "json"):
            try:
                blocks.append((number, json.loads(body)))
            except ValueError as error:
                env.parse_errors.append((number, str(error)))
    steps = (  # (验收标准分组, 检查函数, 实参)
        ("ac1", ac1_contract, (env, md, blocks)), ("ac1", ac1_iotda, (env, md, blocks)),
        ("ac1", ac1_can, (env, md, blocks)), ("ac1", ac1_twin, (env, md, blocks)),
        ("ac2", ac2_pins, (env, md)), ("ac2", ac2_consistency, (env, md, blocks)),
        ("ac3", ac3_outdated, (env,)), ("ac4", ac4_index, (env, md)),
    )
    reported = set()
    for group, check, arguments in steps:
        if only and group not in only:
            continue
        if md is None and group != "ac3":  # 契约不存在：依赖它的每一组都报失败，单独跑一组时也不能显示通过
            if group not in reported:
                env.failures.append((group.upper(), "contract.exists", f"缺少 {CONTRACT}"))
                reported.add(group)
            continue
        check(*arguments)
    return env


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--root", type=Path, default=ROOT, help="仓库根目录")
    parser.add_argument("--only", action="append", choices=("ac1", "ac2", "ac3", "ac4"), metavar="AC",
                        help="只跑某条验收标准的检查，可重复，例如 --only ac2 --only ac4")
    parser.add_argument("--verbose", action="store_true", help="列出每项通过的检查")
    args = parser.parse_args()
    for stream in (sys.stdout, sys.stderr):  # 中文 Windows 控制台缺字时用 ? 顶替，不因打印失败中断
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(errors="replace")
    env = run(args.root.resolve(), tuple(args.only or ()))
    if args.verbose:
        for ac, name in env.passed:
            print(f"PASS {ac} {name}")
    for ac, name, message in env.failures:
        print(f"FAIL {ac} {name}: {message}")
    print(f"{len(env.passed)} 项通过，{len(env.failures)} 项失败")
    return 1 if env.failures else 0


if __name__ == "__main__":
    sys.exit(main())
