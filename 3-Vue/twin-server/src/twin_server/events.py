from __future__ import annotations

import uuid
from typing import Any

from .clock import TimestampError, parse_iso
from .errors import validation_error

SCENARIO_EVENT_TYPES = {
    "ADAS": "ADAS_COLLISION_RISK",
    "DMS": "DMS_DRIVER_ALERT",
    "HELMET": "NO_HELMET",
}
SEVERITIES = ("HIGH", "CRITICAL")
FRAME_SOURCES = ("camera", "sample", "twin")
SCENE_MODES = ("reality", "twin")
CAMERA_FACINGS = ("front", "rear")


def _is_int(value: object) -> bool:
    return type(value) is int


def _is_number(value: object) -> bool:
    return type(value) in (int, float) and value == value  # 排除 NaN


def validate_detection_event(payload: dict[str, Any], *, truck_id: str) -> dict[str, Any]:
    """按契约第 9 节校验 DetectionEvent，返回规范化副本；不合法时抛 VALIDATION_ERROR。"""
    event_id = payload.get("event_id")
    if not isinstance(event_id, str):
        raise validation_error("event_id", "必须是 UUID v4 字符串")
    try:
        parsed_uuid = uuid.UUID(event_id)
    except (ValueError, AttributeError):
        raise validation_error("event_id", "必须是 UUID v4 字符串") from None
    if parsed_uuid.version != 4 or str(parsed_uuid) != event_id.lower():
        raise validation_error("event_id", "必须是 UUID v4 字符串")

    body_truck = payload.get("truck_id")
    if body_truck != truck_id:
        raise validation_error("truck_id", "必须与路径中的车号一致")

    scenario = payload.get("scenario")
    if scenario not in SCENARIO_EVENT_TYPES:
        raise validation_error("scenario", "必须是 ADAS、DMS、HELMET 之一")
    event_type = payload.get("event_type")
    if not isinstance(event_type, str) or event_type != SCENARIO_EVENT_TYPES[scenario]:
        raise validation_error("event_type", "与 scenario 不配对")
    severity = payload.get("severity")
    if severity not in SEVERITIES:
        raise validation_error("severity", "必须是 HIGH 或 CRITICAL")
    if scenario == "HELMET" and severity != "CRITICAL":
        raise validation_error("severity", "NO_HELMET 的严重级别固定为 CRITICAL")

    label = payload.get("label")
    if label is not None and not isinstance(label, str):
        raise validation_error("label", "必须是字符串")
    confidence = payload.get("confidence")
    if confidence is not None:
        if not _is_number(confidence) or confidence < 0 or confidence > 1:
            raise validation_error("confidence", "必须是 0..1 的数字")
    distance_m = payload.get("distance_m")
    if distance_m is not None and not _is_number(distance_m):
        raise validation_error("distance_m", "必须是数字或 null")
    bbox = payload.get("bbox")
    if bbox is not None:
        if (
            not isinstance(bbox, list)
            or len(bbox) != 4
            or not all(_is_number(item) and 0 <= item <= 1 for item in bbox)
        ):
            raise validation_error("bbox", "必须是 4 个 0..1 的数字")
    frame_source = payload.get("frame_source")
    if frame_source is not None and frame_source not in FRAME_SOURCES:
        raise validation_error("frame_source", "必须是 camera、sample、twin 或 null")
    scene_mode = payload.get("scene_mode")
    if scene_mode is not None and scene_mode not in SCENE_MODES:
        raise validation_error("scene_mode", "必须是 reality、twin 或 null")
    camera_facing = payload.get("camera_facing")
    if camera_facing is not None and camera_facing not in CAMERA_FACINGS:
        raise validation_error("camera_facing", "必须是 front、rear 或 null")
    frame_id = payload.get("frame_id")
    if frame_id is not None and not isinstance(frame_id, str):
        raise validation_error("frame_id", "必须是字符串或 null")

    occurred_at = payload.get("occurred_at")
    try:
        parse_iso(occurred_at)
    except TimestampError as exc:
        raise validation_error("occurred_at", str(exc)) from None

    debounce = payload.get("debounce")
    if not isinstance(debounce, dict):
        raise validation_error("debounce", "必须是对象")
    normalized_debounce = {}
    for key in ("confirm_frames", "cooldown_ms", "suppressed_count"):
        value = debounce.get(key)
        if not _is_int(value) or value < 0:
            raise validation_error(f"debounce.{key}", "必须是非负整数")
        normalized_debounce[key] = value

    normalized: dict[str, Any] = {
        "event_id": event_id,
        "truck_id": body_truck,
        "scenario": scenario,
        "event_type": event_type,
        "severity": severity,
        "label": label,
        "confidence": confidence,
        "distance_m": distance_m,
        "bbox": bbox,
        "frame_source": frame_source,
        "scene_mode": scene_mode,
        "camera_facing": camera_facing,
        "frame_id": frame_id,
        "occurred_at": occurred_at,
        "debounce": normalized_debounce,
    }
    return normalized
