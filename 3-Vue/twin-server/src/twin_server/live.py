from __future__ import annotations

from datetime import datetime
from threading import Lock
from typing import Any, Protocol

from .backend import CommandOutcome, MockBackend, SimVehicle, TelemetrySnapshot
from .clock import parse_iotda_time
from .config import Config, IotdaConfig
from .errors import ApiError

OFFLINE_DEVICE_CODES = ("IOTDA.014016", "IOTDA.014112")
TIMEOUT_DEVICE_CODE = "IOTDA.014111"
SERVICE_ID = "SmartCockpit"


class IotdaClient(Protocol):
    """官方 huaweicloudsdkiotda.v5.IoTDAClient 所需的最小接口子集。"""

    def show_device_shadow(self, request: Any) -> Any:
        ...

    def create_command(self, request: Any) -> Any:
        ...


def build_sdk_client(config: IotdaConfig) -> IotdaClient:
    """按官方 SDK 构造 IoTDA 客户端：区域/项目 + 临时 AK/SK/SecurityToken。"""
    from huaweicloudsdkiotda.v5 import IoTDAClient
    from huaweicloudsdkiotda.v5.region.iotda_region import IoTDARegion
    from huaweicloudsdkcore.auth.credentials import BasicCredentials
    from huaweicloudsdkcore.http.http_config import HttpConfig
    from huaweicloudsdkcore.region.region import Region

    credentials = (
        BasicCredentials(ak=config.ak, sk=config.sk, project_id=config.project_id)
        .with_security_token(config.security_token)
    )
    http_config = HttpConfig(timeout=(5, 25), retry_times=0)
    builder = IoTDAClient.new_builder().with_credentials(credentials).with_http_config(http_config)
    if config.endpoint:
        builder = builder.with_region(Region(config.region, config.endpoint))
    else:
        builder = builder.with_region(IoTDARegion.value_of(config.region))
    return builder.build()


def _sdk_error_details(error: Any) -> tuple[int | None, str | None, str]:
    status_code = getattr(error, "status_code", None)
    error_code = getattr(error, "error_code", None)
    message = getattr(error, "error_msg", None) or str(error)
    return status_code, error_code, str(message)


def map_upstream_exception(error: BaseException, operation: str) -> ApiError:
    """把官方 SDK 的异常映射为契约 [11] 的错误包络。"""
    from huaweicloudsdkcore.exceptions.exceptions import (
        RequestTimeoutException,
        ServiceResponseException,
    )

    if isinstance(error, ServiceResponseException):
        status, upstream_code, _ = _sdk_error_details(error)
        if status == 401:
            return ApiError(
                "UNAUTHORIZED",
                "IoTDA 凭据无效或已过期，请重新导入",
                {"http_status": 401, "operation": operation},
            )
        if status == 403:
            return ApiError(
                "FORBIDDEN",
                "IoTDA 拒绝访问：IAM 身份缺少查询影子或命令下发权限",
                {"http_status": 403, "operation": operation},
            )
        if status == 404:
            return ApiError(
                "NOT_FOUND",
                "IoTDA 设备 ID 不存在" if operation == "ShowDeviceShadow" else "IAM 资源不存在",
                {"http_status": 404, "operation": operation, "iotda_error_code": upstream_code},
            )
        return ApiError(
            "IOTDA_ERROR",
            "IoTDA 请求失败",
            {"operation": operation, "http_status": status, "upstream_error_code": upstream_code},
        )
    if isinstance(error, (RequestTimeoutException, TimeoutError)):
        return ApiError(
            "IOTDA_TIMEOUT",
            "IoTDA 请求超时",
            {"operation": operation, "cause": type(error).__name__},
        )
    return ApiError(
        "IOTDA_ERROR",
        "IoTDA 请求失败",
        {"operation": operation, "cause": type(error).__name__},
    )


class LiveBackend:
    """live 模式：DEMO-01 走 IoTDA 设备影子与命令下发，SIM-02 仍由本地仿真驱动。"""

    mode = "live"

    def __init__(self, config: IotdaConfig, client: IotdaClient | None = None) -> None:
        self._config = config
        self._client = client if client is not None else (
            build_sdk_client(config) if config.complete else None
        )
        self._shadow_client = client if client is not None else (
            build_sdk_client(config) if config.complete else None
        )
        self._shadow_request = Lock()
        self._cache_lock = Lock()
        self._command_generation = 0
        self._sim = MockBackend()
        self._sim_vehicle: SimVehicle = self._sim.vehicles["SIM-02"]
        self._reported: dict[str, Any] | None = None
        self._reported_at: datetime | None = None
        self._observed_at: datetime | None = None
        self._online = False

    @property
    def iotda_configured(self) -> bool:
        return self._config.complete and self._client is not None

    def device_id_for(self, truck_id: str) -> str | None:
        if truck_id == "DEMO-01":
            return self._config.device_id or None
        return None

    def _require_client(self, operation: str) -> IotdaClient:
        if not self._config.complete:
            raise ApiError(
                "UNAUTHORIZED",
                "IoTDA 凭据无效或已过期，请重新导入",
                {"http_status": 401, "operation": operation, "cause": "iotda_credentials_missing"},
            )
        if self._client is None:
            self._client = build_sdk_client(self._config)
        return self._client

    # ---------- 影子 ----------

    def _fetch_shadow(self) -> tuple[dict[str, Any], datetime | None]:
        from huaweicloudsdkiotda.v5 import ShowDeviceShadowRequest

        client = self._shadow_client if self.iotda_configured else self._require_client("ShowDeviceShadow")
        request = ShowDeviceShadowRequest(device_id=self._config.device_id, instance_id=self._config.instance_id)
        try:
            response = client.show_device_shadow(request)
        except ApiError:
            raise
        except Exception as exc:  # noqa: BLE001 - 统一映射上游异常
            raise map_upstream_exception(exc, "ShowDeviceShadow") from exc
        return _parse_shadow(response)

    def refresh(self, truck_id: str, now: datetime, *, allow_failure: bool = False) -> TelemetrySnapshot | None:
        if truck_id != "DEMO-01":
            self._sim_vehicle.refresh(now)
            return None
        with self._shadow_request:
            with self._cache_lock:
                generation = self._command_generation
            try:
                values, reported_at = self._fetch_shadow()
            except ApiError:
                with self._cache_lock:
                    if generation == self._command_generation:
                        self._online = False
                if not allow_failure:
                    raise
                return None
            with self._cache_lock:
                if generation != self._command_generation:
                    return None  # 命令回执比本次查询更新，不能被迟到的影子覆盖。
                if self._observed_at is not None and now < self._observed_at:
                    return None
                if (reported_at is not None and self._reported_at is not None
                        and reported_at < self._reported_at):
                    return None
                self._reported = values
                self._reported_at = reported_at
                self._observed_at = now
                self._online = True
                return self._snapshot(now)

    def _snapshot(self, now: datetime) -> TelemetrySnapshot:
        if self._reported is None:
            values = _default_live_values()
            reported_at = None
            online = False
        else:
            values = dict(self._reported)
            reported_at = self._reported_at
            online = self._online
        age_ms = 0
        if reported_at is not None and self._observed_at is not None:
            age_ms = max(0, int((self._observed_at - reported_at).total_seconds() * 1000))
        return TelemetrySnapshot(
            values=values,
            source="iotda_shadow",
            observed_at=self._observed_at or now,
            reported_at=reported_at,
            online=online,
            age_ms=age_ms,
        )

    def read_telemetry(self, truck_id: str, now: datetime) -> TelemetrySnapshot:
        if truck_id == "SIM-02":
            return self._sim.read_telemetry(truck_id, now)
        with self._cache_lock:
            return self._snapshot(now)

    def poll(self, now: datetime) -> None:
        self._sim_vehicle.refresh(now)

    # ---------- 命令 ----------

    def send_command(
        self, truck_id: str, command_name: str, paras: dict[str, Any], now: datetime
    ) -> CommandOutcome:
        if truck_id == "SIM-02":
            return self._sim.send_command(truck_id, command_name, paras, now)
        return self._send_vehicle_command(truck_id, command_name, paras, now)

    def _send_vehicle_command(
        self, truck_id: str, command_name: str, paras: dict[str, Any], now: datetime
    ) -> CommandOutcome:
        from huaweicloudsdkiotda.v5 import CreateCommandRequest, DeviceCommandRequest

        try:
            client = self._require_client("CreateCommand")
        except ApiError as error:
            return _failed(error)
        body = DeviceCommandRequest(service_id=SERVICE_ID, command_name=command_name, paras=dict(paras))
        request = CreateCommandRequest(
            device_id=self._config.device_id, instance_id=self._config.instance_id, body=body
        )
        try:
            result = client.create_command(request)
        except Exception as exc:  # noqa: BLE001
            return _failed(map_upstream_exception(exc, "CreateCommand"))
        error_code = getattr(result, "error_code", None) or ""
        command_id = getattr(result, "command_id", None)
        if error_code:
            if error_code in OFFLINE_DEVICE_CODES:
                return CommandOutcome(
                    status="failed",
                    error_code="VEHICLE_OFFLINE",
                    command_id=command_id,
                    completed_at=now,
                    device_id=self._config.device_id,
                    iotda_code=error_code,
                    operation="CreateCommand",
                )
            if error_code == TIMEOUT_DEVICE_CODE:
                return CommandOutcome(
                    status="failed",
                    error_code="IOTDA_TIMEOUT",
                    command_id=command_id,
                    completed_at=now,
                    iotda_code=error_code,
                    operation="CreateCommand",
                )
            return CommandOutcome(
                status="failed",
                error_code="IOTDA_ERROR",
                command_id=command_id,
                completed_at=now,
                iotda_code=error_code,
                operation="CreateCommand",
            )
        receipt = getattr(result, "response", None)
        if not isinstance(receipt, dict):
            return CommandOutcome(
                status="failed",
                error_code="IOTDA_ERROR",
                command_id=command_id,
                completed_at=now,
                operation="CreateCommand",
                cause="empty_response",
            )
        result_code = receipt.get("result_code")
        response_paras = receipt.get("paras") if isinstance(receipt.get("paras"), dict) else None
        if type(result_code) is not int:
            return CommandOutcome(
                status="failed",
                error_code="IOTDA_ERROR",
                command_id=command_id,
                completed_at=now,
                operation="CreateCommand",
                cause="invalid_result_code",
            )
        if result_code != 0:
            return CommandOutcome(
                status="rejected",
                result_code=result_code,
                command_id=command_id,
                response_paras=response_paras,
                completed_at=now,
            )
        # 契约 2.3：车辆已确认 = result_code 为 0 且回显 paras 与下发一致
        if response_paras is None or response_paras.keys() != paras.keys() or any(
            type(response_paras[key]) is not type(value) or response_paras[key] != value
            for key, value in paras.items()
        ):
            return CommandOutcome(
                status="failed",
                error_code="IOTDA_ERROR",
                command_id=command_id,
                response_paras=response_paras,
                completed_at=now,
                operation="CreateCommand",
                cause="paras_mismatch",
            )
        with self._cache_lock:
            self._command_generation += 1
            self._apply_confirmed(command_name, paras)
        return CommandOutcome(
            status="confirmed",
            result_code=0,
            command_id=command_id,
            response_paras=response_paras,
            completed_at=now,
        )

    def _apply_confirmed(self, command_name: str, paras: dict[str, Any]) -> None:
        """把设备已确认的命令同步进影子缓存，供下一次快照展示。"""
        if self._reported is None:
            return
        values = dict(self._reported)
        if command_name == "AmbientStrip":
            values["AmbientOn"] = bool(paras["on"])
        elif command_name == "CarEnable":
            values["MotorArmed"] = bool(paras["armed"])
            if not paras["armed"]:
                values["SpeedPct"] = 0
        elif command_name == "ActuatorAction":
            mode = str(paras["mode"])
            if mode == "ALARM":
                values["SafetyHold"] = True
                values["MotorArmed"] = False
                values["SpeedPct"] = 0
                values["ActuatorMode"] = "ALARM"
            else:
                values["SafetyHold"] = False
                values["ActuatorMode"] = mode
        # VehicleMotion 回执只回显请求；实际 SpeedPct 要等设备上报。
        self._reported = values


def _failed(error: ApiError) -> CommandOutcome:
    details = error.details or {}
    return CommandOutcome(
        status="failed",
        error_code=error.code,
        completed_at=None,
        device_id=details.get("device_id"),
        iotda_code=details.get("iotda_error_code"),
        operation=details.get("operation") or "CreateCommand",
        http_status=details.get("http_status"),
        cause=details.get("cause"),
    )


def _parse_property(value: Any) -> Any:
    if isinstance(value, str):
        stripped = value.strip()
        lowered = stripped.lower()
        if lowered in ("true", "false"):
            return lowered == "true"
        try:
            number = float(stripped)
            if number.is_integer() and "." not in stripped and "e" not in lowered:
                return int(stripped)
            return number
        except ValueError:
            return value
    return value


def _parse_shadow(response: Any) -> tuple[dict[str, Any], datetime | None]:
    shadow = getattr(response, "shadow", None) or []
    service = None
    for item in shadow:
        if getattr(item, "service_id", None) == SERVICE_ID:
            service = item
            break
    if service is None:
        raise ApiError(
            "IOTDA_ERROR",
            "设备影子缺少 SmartCockpit 服务",
            {"operation": "ShowDeviceShadow", "cause": "service_missing"},
        )
    reported = getattr(service, "reported", None)
    properties = getattr(reported, "properties", None) if reported is not None else None
    if not isinstance(properties, dict):
        raise ApiError(
            "IOTDA_ERROR",
            "设备影子缺少上报属性",
            {"operation": "ShowDeviceShadow", "cause": "reported_missing"},
        )
    values = {key: _parse_property(value) for key, value in properties.items()}
    event_time = getattr(reported, "event_time", None)
    reported_at = parse_iotda_time(event_time) if event_time else None
    return values, reported_at


def _default_live_values() -> dict[str, Any]:
    """影子尚未上报时给出一份安全的默认读数（上电状态，见契约 4.1–4.2）。"""
    return {
        "Temp": None,
        "Humi": None,
        "LightPct": None,
        "AmbientOn": False,
        "MotorArmed": False,
        "SpeedPct": 0,
        "FanPct": 0,
        "ActuatorMode": "IDLE",
        "SafetyHold": False,
        "LampMask": 0,
    }


def build_backend(config: Config, *, client: IotdaClient | None = None):
    if config.mode == "mock":
        device_id = config.iotda.device_id if config.iotda and config.iotda.device_id else None
        return MockBackend(device_id=device_id)
    return LiveBackend(config.iotda or IotdaConfig(), client=client)
