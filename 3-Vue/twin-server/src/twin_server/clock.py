from __future__ import annotations

from datetime import datetime, timezone
from typing import Protocol


class Clock(Protocol):
    def now(self) -> datetime:
        ...


class RealClock:
    def now(self) -> datetime:
        return datetime.now(timezone.utc)


def format_iso(moment: datetime) -> str:
    """契约时间格式：UTC ISO 8601，固定三位毫秒，结尾 Z。"""
    utc = moment.astimezone(timezone.utc)
    millis = utc.microsecond // 1000
    return utc.strftime("%Y-%m-%dT%H:%M:%S.") + f"{millis:03d}Z"


class TimestampError(ValueError):
    pass


def parse_iotda_time(value: str) -> datetime | None:
    """IoTDA 的 event_time：yyyyMMddTHHmmssZ（UTC）；格式不符返回 None。"""
    try:
        return datetime.strptime(value.strip(), "%Y%m%dT%H%M%SZ").replace(tzinfo=timezone.utc)
    except (ValueError, AttributeError):
        return None


def parse_iso(value: object) -> datetime:
    if not isinstance(value, str) or not value.strip():
        raise TimestampError("必须是 ISO 8601 时间字符串")
    text = value.strip()
    if text.endswith("Z"):
        text = text[:-1] + "+00:00"
    try:
        parsed = datetime.fromisoformat(text)
    except ValueError as exc:
        raise TimestampError("必须是 ISO 8601 时间字符串") from exc
    if parsed.tzinfo is None:
        raise TimestampError("时间必须带时区（UTC 写作 Z）")
    return parsed.astimezone(timezone.utc)
