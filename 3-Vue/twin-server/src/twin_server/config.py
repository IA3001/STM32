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
class Config:
    mode: str = "mock"
    server: ServerConfig = field(default_factory=ServerConfig)
    iotda: IotdaConfig | None = None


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
    return Config(mode=mode, server=server, iotda=iotda)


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
