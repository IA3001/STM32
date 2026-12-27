from __future__ import annotations

import asyncio
import math
from contextlib import asynccontextmanager
from typing import Any

from fastapi import FastAPI, Request, WebSocket
from fastapi.exceptions import RequestValidationError
from starlette.exceptions import HTTPException as StarletteHTTPException

from . import VERSION
from .backend import MockBackend
from .clock import Clock, RealClock, TimestampError, format_iso, parse_iso
from .commands import validate_command
from .config import Config, load_config, parse_config
from .errors import ApiError, error_response, validation_error
from .events import validate_detection_event
from .live import build_backend
from .service import GEOFENCE_EVENTS, GEOFENCE_ZONES, Hub, Service, require_truck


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


def _require_int_range(value: object, field: str, low: int, high: int, *, default: int) -> int:
    if value is None:
        return default
    if type(value) is not int or value < low or value > high:
        raise validation_error(field, f"必须是 {low}..{high} 的整数")
    return value


def _upstream_error(outcome: Any, truck_id: str, command_name: str) -> ApiError:
    code = outcome.error_code or "IOTDA_ERROR"
    if code == "VEHICLE_OFFLINE":
        return ApiError(
            "VEHICLE_OFFLINE",
            "设备离线，命令未送达",
            {
                "truck_id": truck_id,
                "device_id": outcome.device_id,
                "iotda_error_code": outcome.iotda_code,
            },
        )
    if code == "IOTDA_TIMEOUT":
        details: dict[str, Any] = {"command_name": command_name}
        if outcome.iotda_code:
            details["iotda_error_code"] = outcome.iotda_code
        if outcome.cause:
            details["cause"] = outcome.cause
        return ApiError("IOTDA_TIMEOUT", "设备在 20 秒内没有回执" if outcome.iotda_code else "IoTDA 请求超时", details)
    if code == "UNAUTHORIZED":
        return ApiError(
            "UNAUTHORIZED",
            "IoTDA 凭据无效或已过期，请重新导入",
            {"http_status": 401, "operation": outcome.operation},
        )
    if code == "FORBIDDEN":
        return ApiError(
            "FORBIDDEN",
            "IoTDA 拒绝访问：IAM 身份缺少命令下发权限",
            {"http_status": 403, "operation": outcome.operation},
        )
    if code == "NOT_FOUND":
        return ApiError(
            "NOT_FOUND",
            "IoTDA 设备 ID 不存在",
            {"http_status": 404, "operation": outcome.operation},
        )
    details: dict[str, Any] = {"operation": outcome.operation, "cause": outcome.cause or outcome.iotda_code or code}
    if outcome.http_status is not None:
        details["http_status"] = outcome.http_status
    if outcome.iotda_code:
        details["iotda_error_code"] = outcome.iotda_code
    return ApiError("IOTDA_ERROR", "IoTDA 请求失败", details)


def create_app(
    *,
    clock: Clock | None = None,
    tick_interval: float | None = None,
    broadcast_interval: float | None = None,
    backend: Any | None = None,
    config: Config | None = None,
    iotda_client: Any | None = None,
    **_: Any,
) -> FastAPI:
    clock = clock or RealClock()
    config = config or parse_config({})
    if backend is None:
        backend = build_backend(config, client=iotda_client)
    tick_interval = config.server.tick_interval if tick_interval is None else tick_interval
    broadcast_interval = (
        config.server.broadcast_interval if broadcast_interval is None else broadcast_interval
    )
    hub = Hub()

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        loop = asyncio.get_running_loop()
        hub.bind_loop(loop)
        stop = asyncio.Event()

        async def background() -> None:
            while not stop.is_set():
                await asyncio.sleep(tick_interval)
                try:
                    await asyncio.to_thread(service.tick)
                except Exception:  # noqa: BLE001 - 后台定时任务不因单次错误退出
                    pass

        async def broadcaster() -> None:
            while not stop.is_set():
                await asyncio.sleep(broadcast_interval)
                if not hub.has_subscribers():
                    continue

                def emit() -> None:
                    now = clock.now()
                    with service.lock:
                        service._check_tablet(now)
                        data = service.safe_fleet_locked(now)
                    hub.publish("fleet.update", {"trucks": data["trucks"]}, now)

                try:
                    await asyncio.to_thread(emit)
                except Exception:  # noqa: BLE001
                    pass

        tasks = [asyncio.create_task(background()), asyncio.create_task(broadcaster())]
        try:
            yield
        finally:
            stop.set()
            for task in tasks:
                task.cancel()
            for task in tasks:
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

    @app.exception_handler(Exception)
    async def handle_unexpected(_: Request, error: Exception):
        import uuid

        return error_response(
            "INTERNAL_ERROR",
            "服务端内部错误",
            {"request_id": f"req-{uuid.uuid4().hex[:12]}"},
        )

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

    # ---------- 车机 ----------

    @app.post("/api/v1/trucks/{truck_id}/heartbeat")
    async def heartbeat(truck_id: str, request: Request):
        require_truck(truck_id)
        body = await _read_object(request)
        ts = None
        if body.get("ts") is not None:
            try:
                ts = parse_iso(body.get("ts"))
            except TimestampError as exc:
                raise validation_error("ts", str(exc)) from None
        scenario = body.get("scenario")
        if scenario is not None and scenario not in ("ADAS", "DMS", "HELMET"):
            raise validation_error("scenario", "必须是 ADAS、DMS、HELMET 或 null")
        frame_source = body.get("frame_source")
        if frame_source is not None and frame_source not in ("camera", "sample"):
            raise validation_error("frame_source", "必须是 camera、sample 或 null")
        app_version = body.get("app_version")
        if app_version is not None and not isinstance(app_version, str):
            raise validation_error("app_version", "必须是字符串")
        battery_pct = body.get("battery_pct")
        if battery_pct is not None:
            if type(battery_pct) is not int or battery_pct < 0 or battery_pct > 100:
                raise validation_error("battery_pct", "必须是 0..100 的整数")
        payload = dict(body)
        payload["scenario"] = scenario
        payload["frame_source"] = frame_source
        return await asyncio.to_thread(service.heartbeat, truck_id, payload, ts)

    @app.post("/api/v1/trucks/{truck_id}/events")
    async def post_event(truck_id: str, request: Request):
        require_truck(truck_id)
        body = await _read_object(request)
        event = validate_detection_event(body, truck_id=truck_id)
        status, response_body = await asyncio.to_thread(service.handle_event, truck_id, event)
        from fastapi.responses import JSONResponse

        return JSONResponse(status_code=status, content=response_body)

    @app.get("/api/v1/trucks/{truck_id}/events")
    def get_events(truck_id: str, limit: str | None = None):
        require_truck(truck_id)
        parsed_limit = 50
        if limit is not None:
            try:
                parsed_limit = int(limit)
            except ValueError:
                raise validation_error("limit", "必须是 1..200 的整数") from None
            if parsed_limit < 1 or parsed_limit > 200:
                raise validation_error("limit", "必须是 1..200 的整数")
        return service.list_events(truck_id, parsed_limit)

    @app.post("/api/v1/trucks/{truck_id}/geofence-events")
    async def geofence_event(truck_id: str, request: Request):
        require_truck(truck_id)
        body = await _read_object(request)
        zone = body.get("zone")
        if zone not in GEOFENCE_ZONES:
            raise validation_error("zone", "必须是 DARK_ZONE、LOAD_ZONE、DUMP_ZONE、RAMP_ZONE 之一")
        action = body.get("event")
        if action not in GEOFENCE_EVENTS:
            raise validation_error("event", "必须是 enter 或 exit")
        at_raw = body.get("at")
        try:
            at = parse_iso(at_raw)
        except TimestampError as exc:
            raise validation_error("at", str(exc)) from None
        position = body.get("position")
        if position is not None:
            if not isinstance(position, dict):
                raise validation_error("position", "必须是对象")
            for axis in ("x", "y", "z"):
                value = position.get(axis)
                if type(value) not in (int, float) or not math.isfinite(value):
                    raise validation_error(f"position.{axis}", "必须是数字")
        response = await asyncio.to_thread(service.geofence_event, truck_id, zone, action, at)
        return response

    @app.post("/api/v1/trucks/{truck_id}/camera-links")
    async def camera_links(truck_id: str, request: Request):
        require_truck(truck_id)
        body = await _read_object(request)
        cab = body.get("cab_frame_id")
        road = body.get("road_frame_id")
        if not isinstance(cab, str) or not cab:
            raise validation_error("cab_frame_id", "必须是非空字符串")
        if not isinstance(road, str) or not road:
            raise validation_error("road_frame_id", "必须是非空字符串")
        try:
            captured_at = parse_iso(body.get("captured_at"))
        except TimestampError as exc:
            raise validation_error("captured_at", str(exc)) from None
        return await asyncio.to_thread(service.camera_link, truck_id, cab, road, captured_at)

    # ---------- 任务 ----------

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
        return await asyncio.to_thread(service.dispatch, truck_id, task_type, duration_s)

    @app.get("/api/v1/tasks")
    def list_tasks(truck_id: str | None = None):
        if truck_id is not None:
            require_truck(truck_id)
        return service.list_tasks(truck_id)

    @app.get("/api/v1/tasks/{task_id}")
    def get_task(task_id: str):
        return service.get_task(task_id)

    @app.post("/api/v1/tasks/{task_id}/reset")
    async def reset_task(task_id: str, request: Request):
        body = await _read_object(request, allow_empty=True)
        operator = body.get("operator")
        if operator is not None and not isinstance(operator, str):
            raise validation_error("operator", "必须是字符串")
        return await asyncio.to_thread(service.reset, task_id, operator)

    @app.post("/api/v1/tasks/{task_id}/release")
    async def release_task(task_id: str, request: Request):
        body = await _read_object(request, allow_empty=True)
        operator = body.get("operator")
        if operator is not None and not isinstance(operator, str):
            raise validation_error("operator", "必须是字符串")
        note = body.get("note")
        if note is not None and not isinstance(note, str):
            raise validation_error("note", "必须是字符串")
        return await asyncio.to_thread(service.release, task_id, operator, note)

    # ---------- 车队与遥测 ----------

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

    # ---------- 控制代理 ----------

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

    # ---------- WebSocket ----------

    @app.websocket("/api/v1/ws")
    async def websocket_endpoint(websocket: WebSocket):
        await websocket.accept()
        now = clock.now()
        hello_data = await asyncio.to_thread(service.initial_hello)
        queue, hello = hub.subscribe(hello_data, now)
        disconnected = asyncio.Event()

        async def watch_disconnect() -> None:
            try:
                while True:
                    message = await websocket.receive()
                    if message.get("type") == "websocket.disconnect":
                        break
            except Exception:  # noqa: BLE001
                pass
            disconnected.set()

        watcher = asyncio.create_task(watch_disconnect())
        try:
            await websocket.send_json(hello)
            while not disconnected.is_set():
                pending = asyncio.create_task(queue.get())
                done, _ = await asyncio.wait(
                    {pending, watcher}, return_when=asyncio.FIRST_COMPLETED
                )
                if pending in done:
                    await websocket.send_json(pending.result())
                else:
                    pending.cancel()
                    try:
                        await pending
                    except asyncio.CancelledError:
                        pass
        except Exception:  # noqa: BLE001 - 连接断开即退出
            pass
        finally:
            watcher.cancel()
            hub.unsubscribe(queue)

    return app
