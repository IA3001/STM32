"""孪生服务端命令行入口：`uv run twin-server` 或 `python -m twin_server`。"""

from __future__ import annotations

import argparse
import sys
from dataclasses import replace
from pathlib import Path

import uvicorn

from .app import create_app
from .config import ConfigError, load_config, parse_config


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="twin-server",
        description="SmartMine Co-Pilot 本地数字孪生与调度服务端（默认 mock 模式，零凭据）",
    )
    parser.add_argument(
        "--mode",
        choices=("mock", "live"),
        default=None,
        help="覆盖配置文件的运行模式；默认 mock",
    )
    parser.add_argument("--host", default=None, help="监听地址；默认取配置文件，建议只绑定 127.0.0.1")
    parser.add_argument("--port", type=int, default=None, help="监听端口；默认 8000")
    parser.add_argument(
        "--config",
        default=None,
        help="本机 TOML 配置文件路径；默认读取 twin-server/config.local.toml（不存在时用默认值）",
    )
    parser.add_argument("--ssl-certfile", default=None, help="本机 HTTPS 证书 PEM 路径")
    parser.add_argument("--ssl-keyfile", default=None, help="本机 HTTPS 私钥 PEM 路径")
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    try:
        config_path: Path | None = Path(args.config) if args.config else None
        config = load_config(config_path)
        server = config.server
        if args.host is not None:
            server = replace(server, host=args.host)
        if args.port is not None:
            server = replace(server, port=args.port)
        if args.mode is not None:
            config = replace(config, mode=args.mode)
        config = replace(config, server=server)
        # 经 parse_config 复核命令行覆盖后的取值范围
        config = parse_config(
            {
                "mode": config.mode,
                "server": {
                    "host": config.server.host,
                    "port": config.server.port,
                    "tick_interval": config.server.tick_interval,
                    "broadcast_interval": config.server.broadcast_interval,
                },
                "drive": {
                    "enabled": config.drive.enabled and config.mode == "live",
                    "audit_file": config.drive.audit_file,
                    "operators": [{"name": entry.name, "role": entry.role, "token": entry.token}
                                  for entry in config.drive.operators],
                    **({"bench": {
                        "dispatcher": config.drive.bench.dispatcher.name,
                        "local": config.drive.bench.driver.name,
                        "password": config.drive.bench.password,
                        "pin": config.drive.bench.pin,
                    }} if config.drive.bench else {}),
                },
                "iotda": {
                    "region": config.iotda.region if config.iotda else "",
                    "project_id": config.iotda.project_id if config.iotda else "",
                    "device_id": config.iotda.device_id if config.iotda else "",
                    "ak": config.iotda.ak if config.iotda else "",
                    "sk": config.iotda.sk if config.iotda else "",
                    "security_token": config.iotda.security_token if config.iotda else "",
                    "instance_id": config.iotda.instance_id if config.iotda else None,
                    "endpoint": config.iotda.endpoint if config.iotda else None,
                },
            }
        )
    except ConfigError as error:
        print(f"配置错误：{error}", file=sys.stderr)
        return 2

    app = create_app(config=config)
    scheme = "https" if args.ssl_certfile and args.ssl_keyfile else "http"
    base_url = f"{scheme}://{config.server.host}:{config.server.port}"
    print(f"SmartMine 孪生服务端 v{app.version} · 模式 {config.mode} · {base_url}")
    print(f"健康检查 {base_url}/api/v1/health · REST 前缀 /api/v1 · WebSocket /api/v1/ws")
    if config.mode == "mock":
        print("mock 模式使用内存闭环，无需华为云凭据。")
    elif not (config.iotda and config.iotda.complete):
        print("live 模式尚未在本机配置完整的 IoTDA 凭据，接口会返回 UNAUTHORIZED。", file=sys.stderr)
    uvicorn.run(
        app,
        host=config.server.host,
        port=config.server.port,
        ws_ping_interval=10.0,
        ws_ping_timeout=20.0,
        log_level="info",
        ssl_certfile=args.ssl_certfile,
        ssl_keyfile=args.ssl_keyfile,
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
