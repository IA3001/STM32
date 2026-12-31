from __future__ import annotations

from typing import Any

from .errors import validation_error

SERVICE_ID = "SmartCockpit"

ACTUATOR_MODES = ("IDLE", "LOAD", "DUMP", "ALARM")


def _is_int(value: object) -> bool:
    return type(value) is int


def _is_bool(value: object) -> bool:
    return type(value) is bool


def _require_bool(paras: dict[str, Any], key: str, field: str) -> bool:
    value = paras.get(key)
    if not _is_bool(value):
        raise validation_error(field, "必须是布尔值")
    return value


def _require_int(paras: dict[str, Any], key: str, field: str, low: int, high: int) -> int:
    value = paras.get(key)
    if not _is_int(value):
        raise validation_error(field, "必须是整数")
    if value < low or value > high:
        raise validation_error(field, f"必须在 {low}..{high} 之间")
    return value


def _require_exact_keys(paras: dict[str, Any], keys: set[str], field: str) -> None:
    missing = sorted(keys - set(paras))
    extra = sorted(set(paras) - keys)
    if missing:
        raise validation_error(field + "." + missing[0], "缺少必填参数")
    if extra:
        raise validation_error(field + "." + extra[0], "不支持的参数")


def validate_command(
    service_id: object, command_name: object, paras: object, *, field: str = "paras"
) -> dict[str, Any]:
    """校验一条 SmartCockpit 命令，返回规范化后的请求。"""
    if not isinstance(service_id, str) or service_id != SERVICE_ID:
        raise validation_error("service_id", "必须是 SmartCockpit")
    if not isinstance(command_name, str):
        raise validation_error("command_name", "必须是字符串")
    if not isinstance(paras, dict):
        raise validation_error(field, "必须是对象")
    if command_name == "AmbientStrip":
        _require_exact_keys(paras, {"on"}, field)
        normalized = {"on": _require_bool(paras, "on", field + ".on")}
    elif command_name == "CarEnable":
        _require_exact_keys(paras, {"armed"}, field)
        normalized = {"armed": _require_bool(paras, "armed", field + ".armed")}
    elif command_name == "BuzzerControl":
        _require_exact_keys(paras, {"enabled"}, field)
        normalized = {"enabled": _require_bool(paras, "enabled", field + ".enabled")}
    elif command_name == "VehicleMotion":
        _require_exact_keys(paras, {"throttle", "steer"} | ({"duration_ms"} if "duration_ms" in paras else set()), field)
        normalized = {
            "throttle": _require_int(paras, "throttle", field + ".throttle", -100, 100),
            "steer": _require_int(paras, "steer", field + ".steer", -100, 100),
        }
        if "duration_ms" in paras:
            normalized["duration_ms"] = _require_int(paras, "duration_ms", field + ".duration_ms", 100, 2000)
    elif command_name == "ActuatorAction":
        _require_exact_keys(paras, {"mode", "alarm"}, field)
        mode = paras.get("mode")
        if not isinstance(mode, str) or mode not in ACTUATOR_MODES:
            raise validation_error(field + ".mode", "必须是 IDLE、LOAD、DUMP、ALARM 之一")
        normalized = {"mode": mode, "alarm": _require_bool(paras, "alarm", field + ".alarm")}
    elif command_name == "EdgePolicy":
        _require_exact_keys(paras, {"auto_headlight", "auto_fan", "speed_limit_pct"}, field)
        normalized = {
            "auto_headlight": _require_bool(paras, "auto_headlight", field + ".auto_headlight"),
            "auto_fan": _require_bool(paras, "auto_fan", field + ".auto_fan"),
            "speed_limit_pct": _require_int(paras, "speed_limit_pct", field + ".speed_limit_pct", 20, 100),
        }
    else:
        raise validation_error("command_name", "不是 SmartCockpit 支持的命令")
    return {"service_id": SERVICE_ID, "command_name": command_name, "paras": normalized}


def control_readback_status(
    command_name: str, paras: dict[str, Any], values: dict[str, Any]
) -> str:
    """Match a fresh device report against the expected command state."""
    if command_name == "BuzzerControl":
        enabled = values.get("BuzzerEnabled")
        if not _is_bool(enabled):
            return "pending"
        if not paras["enabled"] and values.get("SafetyHold") is True and values.get("BuzzerAlarmActive") is True:
            active = values.get("BuzzerActive")
            if not _is_bool(active):
                return "pending"
            return "confirmed" if not enabled and not active else "mismatch"
        return "confirmed" if enabled == paras["enabled"] else "mismatch"

    if command_name not in ("CarEnable", "VehicleMotion"):
        return "confirmed"

    armed, speed, safety_hold = (values.get(key) for key in ("MotorArmed", "SpeedPct", "SafetyHold"))
    if not _is_bool(armed) or not _is_int(speed) or not _is_bool(safety_hold):
        return "pending"

    if command_name == "CarEnable":
        if paras["armed"]:
            matches = armed and not safety_hold
        else:
            matches = not armed and speed == 0
    else:
        throttle = paras["throttle"]
        if throttle == 0:
            speed_matches = speed == 0
        else:
            if armed and not safety_hold and speed == 0:
                return "motion_not_observed"
            speed_matches = speed != 0 and (speed > 0) == (throttle > 0)
        matches = armed and not safety_hold and speed_matches
    return "confirmed" if matches else "mismatch"
