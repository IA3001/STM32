from __future__ import annotations

import asyncio
from contextlib import asynccontextmanager
from typing import Any

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from starlette.exceptions import HTTPException as StarletteHTTPException

from . import VERSION
from .backend import MockBackend
from .clock import Clock, RealClock, TimestampError, format_iso, parse_iso
from .commands import validate_command
from .errors import ApiError, error_response, validation_error
from .service import Hub, Service, require_truck


async def _read_json(request: Request, *, allow_empty: bool = False) -> Any:
    raw = await request.body()
    if not raw.strip():
        if allow_empty:
            return {}
        raise validation_error(None, "请求体不能为空")
    try:
        return await request.json()
    except Exception as exc:  # noqa: BLE001 - 任意解析错误都映射为契约错误
        raise validation_error(None, "请求体不是合法 JSON") from exc


async def _read_object(request: Request, *, allow_empty: bool = False) -> dict[str, Any]:
    payload = await _read_json(request, allow_empty=allow_empty)
    if not isinstance(payload, dict):
        raise validation_error(None, "请求体必须是 JSON 对象")
    return payload


def _upstream_error(outcome: Any, truck_id: str, command_name: str) -> ApiError:
    error_code = outcome.error_code or "IOTDA_ERROR"
    if error_code == "VEHICLE_OFFLINE":
        device_id = outcome.message or None
        details = {"truck_id": truck_id, "device_id": device_id}
        return ApiError("VEHICLE_OFFLINE", "设备离线，命令未送达", details)
    if error_code == "IOTDA_TIMEOUT":
        return ApiError(
            "IOTDA_TIMEOUT", "IoTDA 请求超时", {"command_name": command_name}
        )
    return ApiError("IOTDA_ERROR", "IoTDA 请求失败", {"command_name": command_name})


def create_app(
    *,
    clock: Clock | None = None,
    tick_interval: float = 0.05,
    broadcast_interval: float = 0.5,
    backend: Any | None = None,
    **_: Any,
) -> FastAPI:
    clock = clock or RealClock()
    backend = backend or MockBackend()
    hub = Hub()

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        loop = asyncio.get_running_loop()
        hub.bind_loop(loop)
        stop = asyncio.Event()

        async def background() -> None:
            while not stop.is_set():
                try:
                    await asyncio.to_thread(service.tick)
                except Exception:  # noqa: BLE001 - 后台定时任务不因单次错误退出
                    pass
                await asyncio.sleep(tick_interval)

        task = asyncio.create_task(background())
        try:
            yield
        finally:
            stop.set()
            task.cancel()
            try:
                await task
            except (asyncio.CancelledError, Exception):  # noqa: BLE001
                pass

    app = FastAPI(title="SmartMine Co-Pilot Twin Server", version=VERSION, lifespan=lifespan)
    service = Service(backend, clock, hub=hub)
    app.state.service = service
    app.state.clock = clock
    app.state.hub = hub

    @app.exception_handler(ApiError)
    async def handle_api_error(_: Request, error: ApiError):
        return error_response(error.code, error.message, error.details, error.status_code)

    @app.exception_handler(RequestValidationError)
    async def handle_request_validation(_: Request, error: RequestValidationError):
        return error_response("VALIDATION_ERROR", "请求参数不合法", {"reason": "请求格式不合法"})

    @app.exception_handler(StarletteHTTPException)
    async def handle_http_exception(request: Request, error: StarletteHTTPException):
        if error.status_code == 404:
            return error_response(
                "NOT_FOUND", "路径不存在", {"path": request.url.path}, status_code=404
            )
        return error_response(
            "VALIDATION_ERROR",
            "请求不合法",
            {"reason": str(error.detail)},
            status_code=error.status_code,
        )

    @app.get("/api/v1/health")
    def health():
        return {
            "status": "ok",
            "mode": service.mode,
            "version": VERSION,
            "started_at": format_iso(service.started_at),
            "server_time": format_iso(clock.now()),
            "iotda_configured": bool(backend.iotda_configured),
        }

    @app.post("/api/v1/tasks")
    async def create_task(request: Request):
        body = await _read_object(request)
        truck_id = require_truck(body.get("truck_id"))
        task_type = body.get("task_type")
        if not isinstance(task_type, str) or task_type not in ("HAUL", "INSPECT"):
            raise validation_error("task_type", "必须是 HAUL 或 INSPECT")
        duration_s = body.get("duration_s")
        if duration_s is not None:
            if type(duration_s) is not int:
                raise validation_error("duration_s", "必须是整数")
            if duration_s < 10 or duration_s > 3600:
                raise validation_error("duration_s", "必须在 10..3600 之间")
            if task_type != "INSPECT":
                raise validation_error("duration_s", "仅 INSPECT 使用")
        elif task_type == "INSPECT":
            duration_s = 60
        task = await asyncio.to_thread(service.dispatch, truck_id, task_type, duration_s)
        return task

    @app.post("/api/v1/tasks/{task_id}/reset")
    async def reset_task(task_id: str, request: Request):
        body = await _read_object(request, allow_empty=True)
        operator = body.get("operator")
        if operator is not None and not isinstance(operator, str):
            raise validation_error("operator", "必须是字符串")
        task = await asyncio.to_thread(service.reset, task_id, operator)
        return task

    @app.get("/api/v1/fleet")
    def get_fleet():
        return service.fleet_snapshot()

    @app.get("/api/v1/trucks/{truck_id}/telemetry")
    def get_telemetry(truck_id: str, limit: str | None = None, before: str | None = None):
        require_truck(truck_id)
        parsed_limit = 60
        if limit is not None:
            try:
                parsed_limit = int(limit)
            except ValueError:
                raise validation_error("limit", "必须是 1..600 的整数") from None
            if parsed_limit < 1 or parsed_limit > 600:
                raise validation_error("limit", "必须是 1..600 的整数")
        parsed_before = None
        if before is not None:
            try:
                parsed_before = parse_iso(before)
            except TimestampError as exc:
                raise validation_error("before", str(exc)) from None
        return service.telemetry_history(truck_id, parsed_limit, parsed_before)

    @app.post("/api/v1/control-proxy")
    async def control_proxy(request: Request):
        body = await _read_object(request)
        truck_id = require_truck(body.get("truck_id"))
        normalized = validate_command(
            body.get("service_id"), body.get("command_name"), body.get("paras")
        )
        outcome, completed_at = await asyncio.to_thread(
            service.control_proxy, truck_id, normalized["command_name"], normalized["paras"]
        )
        if outcome.status == "rejected":
            raise ApiError(
                "VEHICLE_REJECTED",
                "设备拒绝执行命令",
                {
                    "command_name": normalized["command_name"],
                    "result_code": outcome.result_code,
                    "response": outcome.response_paras,
                },
            )
        if outcome.status == "failed":
            raise _upstream_error(outcome, truck_id, normalized["command_name"])
        return {
            "command_id": outcome.command_id,
            "service_id": normalized["service_id"],
            "command_name": normalized["command_name"],
            "paras": normalized["paras"],
            "result_code": outcome.result_code if outcome.result_code is not None else 0,
            "response_paras": outcome.response_paras if outcome.response_paras is not None else normalized["paras"],
            "completed_at": format_iso(completed_at),
        }

    return app
