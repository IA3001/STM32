from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timedelta
from typing import Any, Protocol

BASE_POLICY: dict[str, Any] = {
    "auto_headlight": True,
    "auto_fan": True,
    "speed_limit_pct": 100,
}

@dataclass
class CommandOutcome:
    status: str
    result_code: int | None = None
    error_code: str | None = None
    command_id: str | None = None
    response_paras: dict[str, Any] | None = None
    completed_at: datetime | None = None
    message: str | None = None
    device_id: str | None = None
    iotda_code: str | None = None
    operation: str = "CreateCommand"
    http_status: int | None = None
    cause: str | None = None


@dataclass
class TelemetrySnapshot:
    values: dict[str, Any]
    source: str
    observed_at: datetime
    reported_at: datetime | None
    online: bool
    age_ms: int | None = None


class TwinBackend(Protocol):
    """车端来源适配层：mock 为内存模拟，live 为华为云 IoTDA。"""

    mode: str
    iotda_configured: bool

    def device_id_for(self, truck_id: str) -> str | None:
        ...

    def poll(self, now: datetime) -> None:
        ...

    def refresh(self, truck_id: str, now: datetime, *, allow_failure: bool = False) -> TelemetrySnapshot | None:
        ...

    def read_telemetry(self, truck_id: str, now: datetime) -> TelemetrySnapshot:
        ...

    def send_command(
        self, truck_id: str, command_name: str, paras: dict[str, Any], now: datetime
    ) -> CommandOutcome:
        ...


def clamp(value: int, low: int, high: int) -> int:
    return max(low, min(high, value))


class SimVehicle:
    """按契约 4.1–4.4 演化的车端状态；mock 的 DEMO-01 与 SIM-02 共用。"""

    def __init__(
        self,
        truck_id: str,
        *,
        temp: float,
        humi: int,
        light: int,
        ambient_on: bool,
        motor_armed: bool,
        cloud_lamp: bool,
    ) -> None:
        self.truck_id = truck_id
        self.temp = temp
        self.humi = humi
        self.light = light
        self.ambient_on = ambient_on
        self.motor_armed = motor_armed
        self.cloud_lamp = cloud_lamp
        self.policy: dict[str, Any] = dict(BASE_POLICY)
        self.throttle_target = 0
        self.steer_target = 0
        self.speed_pct = 0
        self.watchdog_deadline: datetime | None = None
        self.headlight_on = False
        self.fan_pct = 0
        self.actuator_mode = "IDLE"
        self.safety_hold = False
        self.alarm = False
        self.alarm_muted = False
        self.buzzer_enabled = False
        self.refresh(None)

    def refresh(self, now: datetime | None) -> None:
        if self.watchdog_deadline is not None and (now is None or now >= self.watchdog_deadline):
            self.watchdog_deadline = None
            self.throttle_target = 0
            self.steer_target = 0
        limit = int(self.policy["speed_limit_pct"])
        if self.motor_armed and not self.safety_hold and self.watchdog_deadline is not None:
            self.speed_pct = clamp(int(self.throttle_target), -limit, limit)
        else:
            self.speed_pct = 0
        if self.policy["auto_fan"]:
            if self.temp <= 30.0:
                self.fan_pct = 0
            elif self.temp >= 45.0:
                self.fan_pct = 100
            else:
                self.fan_pct = clamp(round(100.0 * (self.temp - 30.0) / 15.0), 0, 100)
        if self.policy["auto_headlight"]:
            if self.light <= 30:
                self.headlight_on = True
            elif self.light >= 40:
                self.headlight_on = False

    def lamp_mask(self) -> int:
        mask = 0
        if self.headlight_on:
            mask |= 1
        if not self.motor_armed:
            mask |= 2
        if self.actuator_mode in ("LOAD", "DUMP"):
            mask |= 4
        if self.fan_pct > 0:
            mask |= 8
        if self.cloud_lamp:
            mask |= 16
        return mask

    def telemetry(self) -> dict[str, Any]:
        return {
            "Temp": self.temp,
            "Humi": self.humi,
            "LightPct": self.light,
            "AmbientOn": self.ambient_on,
            "MotorArmed": self.motor_armed,
            "SpeedPct": self.speed_pct,
            "FanPct": self.fan_pct,
            "ActuatorMode": self.actuator_mode,
            "SafetyHold": self.safety_hold,
            "LampMask": self.lamp_mask(),
            "BuzzerEnabled": self.buzzer_enabled,
            "BuzzerActive": self.buzzer_enabled or (self.alarm and not self.alarm_muted),
            "BuzzerAlarmActive": self.alarm,
        }

    def apply_command(self, command_name: str, paras: dict[str, Any], now: datetime) -> int:
        """执行一条已通过参数校验的命令，返回 result_code（0 执行，2 状态拒绝）。"""
        self.refresh(now)
        if command_name == "AmbientStrip":
            self.ambient_on = bool(paras["on"])
            return 0
        if command_name == "BuzzerControl":
            self.buzzer_enabled = paras["enabled"]
            if not self.buzzer_enabled and self.alarm and self.safety_hold:
                self.alarm_muted = True
            return 0
        if command_name == "CarEnable":
            armed = bool(paras["armed"])
            if armed and self.safety_hold:
                return 2
            self.motor_armed = armed
            if not armed:
                self.throttle_target = 0
                self.steer_target = 0
                self.watchdog_deadline = None
            self.refresh(now)
            return 0
        if command_name == "VehicleMotion":
            if not self.motor_armed or self.safety_hold:
                return 2
            self.throttle_target = int(paras["throttle"])
            self.steer_target = int(paras["steer"])
            if "duration_ms" in paras:
                ttl_ms = min(int(paras["duration_ms"]), 500)
                self.watchdog_deadline = now + timedelta(milliseconds=ttl_ms)
            else:
                self.watchdog_deadline = None
            self.refresh(now)
            return 0
        if command_name == "ActuatorAction":
            mode = str(paras["mode"])
            self.alarm = bool(paras["alarm"])
            if self.alarm:
                self.alarm_muted = False
            if mode == "ALARM":
                self.safety_hold = True
                self.motor_armed = False
                self.throttle_target = 0
                self.steer_target = 0
                self.watchdog_deadline = None
                self.actuator_mode = "ALARM"
            else:
                self.safety_hold = False
                self.alarm_muted = False
                self.actuator_mode = mode
            self.refresh(now)
            return 0
        if command_name == "EdgePolicy":
            self.policy = {
                "auto_headlight": bool(paras["auto_headlight"]),
                "auto_fan": bool(paras["auto_fan"]),
                "speed_limit_pct": int(paras["speed_limit_pct"]),
            }
            self.refresh(now)
            return 0
        return 1


class MockBackend:
    """内存闭环：两辆车都由本地模拟车端驱动。"""

    mode = "mock"
    iotda_configured = False

    def __init__(self, device_id: str | None = None) -> None:
        self._device_id = device_id
        self.vehicles: dict[str, SimVehicle] = {
            "DEMO-01": SimVehicle(
                "DEMO-01",
                temp=23.4,
                humi=56,
                light=62,
                ambient_on=True,
                motor_armed=False,
                cloud_lamp=True,
            ),
            "SIM-02": SimVehicle(
                "SIM-02",
                temp=32.0,
                humi=49,
                light=88,
                ambient_on=False,
                motor_armed=True,
                cloud_lamp=False,
            ),
        }

    def device_id_for(self, truck_id: str) -> str | None:
        return self._device_id if truck_id == "DEMO-01" else None

    def poll(self, now: datetime) -> None:
        for vehicle in self.vehicles.values():
            vehicle.refresh(now)

    def refresh(self, truck_id: str, now: datetime, *, allow_failure: bool = False) -> None:
        self.vehicles[truck_id].refresh(now)

    def read_telemetry(self, truck_id: str, now: datetime) -> TelemetrySnapshot:
        vehicle = self.vehicles[truck_id]
        vehicle.refresh(now)
        reported = now if truck_id == "SIM-02" else None
        return TelemetrySnapshot(
            values=vehicle.telemetry(),
            source="sim",
            observed_at=now,
            reported_at=reported,
            online=True,
        )

    def send_command(
        self, truck_id: str, command_name: str, paras: dict[str, Any], now: datetime
    ) -> CommandOutcome:
        vehicle = self.vehicles[truck_id]
        code = vehicle.apply_command(command_name, paras, now)
        if code == 0:
            return CommandOutcome(
                status="applied",
                result_code=0,
                command_id=None,
                response_paras=dict(paras),
                completed_at=now,
            )
        return CommandOutcome(
            status="rejected",
            result_code=code,
            command_id=None,
            response_paras=None,
            completed_at=now,
        )
