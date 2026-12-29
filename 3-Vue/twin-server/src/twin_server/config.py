from __future__ import annotations

import os
import tomllib
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

DEFAULT_HOST = "127.0.0.1"
DEFAULT_PORT = 8000
DEFAULT_CONFIG_NAME = "config.local.toml"


class ConfigError(ValueError):
    pass


@dataclass(frozen=True)
class IotdaConfig:
    region: str = ""
    project_id: str = ""
    device_id: str = ""
    ak: str = ""
    sk: str = ""
    security_token: str = ""
    instance_id: str | None = None
    endpoint: str | None = None

    @property
    def complete(self) -> bool:
        required = (
            self.region,
            self.project_id,
            self.device_id,
            self.ak,
            self.sk,
            self.security_token,
        )
        return all(bool(value and value.strip()) for value in required) and _endpoint_ok(self.endpoint)


def _endpoint_ok(endpoint: str | None) -> bool:
    if endpoint is None or not endpoint.strip():
        return True
    from urllib.parse import urlparse

    parsed = urlparse(endpoint.strip())
    host = (parsed.hostname or "").lower()
    return (
        parsed.scheme == "https"
        and host.endswith(".myhuaweicloud.com")
        and parsed.port in (None, 443)
    )


@dataclass(frozen=True)
class ServerConfig:
    host: str = DEFAULT_HOST
    port: int = DEFAULT_PORT
    tick_interval: float = 0.25
    broadcast_interval: float = 0.5


@dataclass(frozen=True)
class DriveOperator:
    name: str
    role: str
    token: str = field(repr=False)
    panel: str = field(default="", repr=False)

    @property
    def holder(self) -> tuple[str, str]:
        return self.name, self.panel


@dataclass(frozen=True)
class BenchLogin:
    dispatcher: DriveOperator
    driver: DriveOperator
    password: str = field(repr=False)
    pin: str = field(repr=False)


@dataclass(frozen=True)
class DriveConfig:
    enabled: bool = False
    audit_file: str = ""
    operators: tuple[DriveOperator, ...] = ()
    bench: BenchLogin | None = None


@dataclass(frozen=True)
class Config:
    mode: str = "mock"
    server: ServerConfig = field(default_factory=ServerConfig)
    iotda: IotdaConfig | None = None
    drive: DriveConfig = field(default_factory=DriveConfig)


def project_dir() -> Path:
    """twin-server 工程目录（含 config.example.toml）。"""
    return Path(__file__).resolve().parents[2]


def default_config_path() -> Path:
    override = os.environ.get("TWIN_CONFIG")
    if override:
        return Path(override)
    return project_dir() / DEFAULT_CONFIG_NAME


def _section(data: dict[str, Any], key: str) -> dict[str, Any]:
    value = data.get(key, {})
    if not isinstance(value, dict):
        raise ConfigError(f"[{key}] 必须是表")
    return value


def _text(value: Any, name: str) -> str:
    if not isinstance(value, str):
        raise ConfigError(f"{name} 必须是字符串")
    return value.strip()


def parse_config(data: dict[str, Any]) -> Config:
    mode = data.get("mode", "mock")
    if mode not in ("mock", "live"):
        raise ConfigError("mode 必须是 mock 或 live")

    server_raw = _section(data, "server")
    host = _text(server_raw.get("host", DEFAULT_HOST), "server.host") or DEFAULT_HOST
    port = server_raw.get("port", DEFAULT_PORT)
    if type(port) is not int or not 1 <= port <= 65535:
        raise ConfigError("server.port 必须是 1..65535 的整数")
    tick = server_raw.get("tick_interval", 0.25)
    broadcast = server_raw.get("broadcast_interval", 0.5)
    for value, name in ((tick, "server.tick_interval"), (broadcast, "server.broadcast_interval")):
        if type(value) not in (int, float) or value <= 0:
            raise ConfigError(f"{name} 必须是正数")
    server = ServerConfig(
        host=host,
        port=port,
        tick_interval=float(tick),
        broadcast_interval=float(broadcast),
    )

    iotda_raw = _section(data, "iotda")
    instance = iotda_raw.get("instance_id")
    if instance is not None and not isinstance(instance, str):
        raise ConfigError("iotda.instance_id 必须是字符串")
    endpoint = iotda_raw.get("endpoint")
    if endpoint is not None and not isinstance(endpoint, str):
        raise ConfigError("iotda.endpoint 必须是字符串")
    if endpoint is not None and endpoint.strip() and not _endpoint_ok(endpoint):
        raise ConfigError("iotda.endpoint 必须是 https://*.myhuaweicloud.com 地址")
    iotda = IotdaConfig(
        region=_text(iotda_raw.get("region", ""), "iotda.region"),
        project_id=_text(iotda_raw.get("project_id", ""), "iotda.project_id"),
        device_id=_text(iotda_raw.get("device_id", ""), "iotda.device_id"),
        ak=_text(iotda_raw.get("ak", ""), "iotda.ak"),
        sk=_text(iotda_raw.get("sk", ""), "iotda.sk"),
        security_token=_text(iotda_raw.get("security_token", ""), "iotda.security_token"),
        instance_id=(instance.strip() or None) if isinstance(instance, str) else None,
        endpoint=(endpoint.strip() or None) if isinstance(endpoint, str) else None,
    )
    drive = _parse_drive(_section(data, "drive"))
    if drive.enabled and server.host not in ("127.0.0.1", "::1"):
        raise ConfigError("实车接管服务必须绑定回环地址，由同机 HTTPS 网关代理")
    if drive.enabled and (mode != "live" or not iotda.complete):
        raise ConfigError("实车接管需要完整的 live IoTDA 配置")
    return Config(mode=mode, server=server, iotda=iotda, drive=drive)


def _parse_drive(raw: dict[str, Any]) -> DriveConfig:
    enabled = raw.get("enabled", False)
    if type(enabled) is not bool:
        raise ConfigError("drive.enabled 必须为布尔值")
    if not enabled:
        return DriveConfig()
    audit_file = _text(raw.get("audit_file", ""), "drive.audit_file")
    operators_raw = raw.get("operators", [])
    if not audit_file or not isinstance(operators_raw, list):
        raise ConfigError("启用实车接管需要配置审计文件和操作员")
    operators = []
    for item in operators_raw:
        if not isinstance(item, dict):
            raise ConfigError("drive.operators 必须为表列表")
        name = _text(item.get("name"), "drive.operators.name")
        role = _text(item.get("role"), "drive.operators.role")
        token = _text(item.get("token"), "drive.operators.token")
        if not name or role not in ("local", "dispatcher", "safety"):
            raise ConfigError("实车接管操作员名称或角色不合法")
        if not 32 <= len(token) <= 256 or not token.isascii() or not token.isalnum():
            raise ConfigError("每个操作员需要单独的 32–256 位随机字母数字令牌")
        operators.append(DriveOperator(name, role, token))
    if (len({operator.name for operator in operators}) != len(operators)
            or len({operator.token for operator in operators}) != len(operators)
            or not {"local", "dispatcher", "safety"} <= {operator.role for operator in operators}):
        raise ConfigError("实车接管需要不重复的现场驾驶员、调度员和安全员")
    bench = _parse_bench(_section(raw, "bench"), operators)
    return DriveConfig(True, audit_file, tuple(operators), bench)


def _parse_bench(raw: dict[str, Any], operators: list[DriveOperator]) -> BenchLogin | None:
    if not raw:
        return None
    password = _text(raw.get("password"), "drive.bench.password")
    pin = _text(raw.get("pin"), "drive.bench.pin")
    if not (4 <= len(password) < 32 and password.isascii() and password.isalnum() and password != pin):
        raise ConfigError("台架密码须为 4–31 位字母数字，且与平板码不同")
    if len(pin) != 4 or not pin.isascii() or not pin.isdigit():
        raise ConfigError("平板码须为四位数字字符串")

    def resolve(role: str) -> DriveOperator:
        for operator in operators:
            if operator.role == role and operator.name == raw.get(role):
                return operator
        raise ConfigError(f"drive.bench.{role} 必须对应已登记的同角色操作员")

    return BenchLogin(resolve("dispatcher"), resolve("local"), password, pin)


def load_config(path: str | Path | None = None) -> Config:
    config_path = Path(path) if path is not None else default_config_path()
    if not config_path.exists():
        return parse_config({})
    try:
        raw = config_path.read_bytes()
    except OSError as exc:
        raise ConfigError(f"无法读取配置文件 {config_path}: {exc}") from exc
    try:
        data = tomllib.loads(raw.decode("utf-8"))
    except (tomllib.TOMLDecodeError, UnicodeDecodeError) as exc:
        raise ConfigError(f"配置文件不是合法 UTF-8 TOML: {exc}") from exc
    return parse_config(data)
