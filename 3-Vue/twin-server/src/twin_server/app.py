from __future__ import annotations

import asyncio
import math
import uuid
from contextlib import asynccontextmanager
from typing import Any

from fastapi import FastAPI, Request, WebSocket
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from starlette.exceptions import HTTPException as StarletteHTTPException

from . import VERSION
from .clock import Clock, RealClock, TimestampError, format_iso, parse_iso
from .commands import control_readback_status, validate_command
from .config import Config, parse_config
from .drive import DriveController, TRUCK_ID
from .drive_sessions import DriveSessions
from .errors import ApiError, error_response, require_command_confirmation, validation_error
from .events import validate_detection_event
from .live import LiveBackend, build_backend
from .service import GEOFENCE_EVENTS, GEOFENCE_ZONES, Hub, Service, require_truck
from .road_network import GOAL_POINTS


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
        backend = build_backend(config, client=iotda_client, clock=clock)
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
                await asyncio.sleep(min(broadcast_interval, 1.0) if service.mode == "live" else broadcast_interval)
                if not hub.has_subscribers():
                    continue

                try:
                    await asyncio.to_thread(service.broadcast_fleet)
                except Exception:  # noqa: BLE001
                    continue

        async def shadow_poller() -> None:
            while not stop.is_set():
                await asyncio.sleep(1.0)
                try:
                    await asyncio.to_thread(service.poll_shadow)
                except Exception:  # noqa: BLE001
                    pass

        tasks = [asyncio.create_task(background()), asyncio.create_task(broadcaster())]
        if service.mode == "live":
            tasks.append(asyncio.create_task(shadow_poller()))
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
    drive = DriveController(config.drive, backend) if config.drive.enabled and isinstance(backend, LiveBackend) else None
    service = Service(backend, clock, hub=hub, drive=drive)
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
    def health(request: Request):
        return {
            "status": "ok",
            "mode": service.mode,
            "version": VERSION,
            "started_at": format_iso(service.started_at),
            "server_time": format_iso(clock.now()),
            "iotda_configured": bool(backend.iotda_configured),
            **({"drive_control_enabled": True} if drive is not None else {}),
            **({"drive_pairing_enabled": True} if drive_sessions.bench(request) else {}),
        }

    drive_sessions = DriveSessions(drive)

    @app.post("/api/v1/trucks/{truck_id}/drive-session")
    async def login_drive(truck_id: str, request: Request):
        return drive_sessions.login(truck_id, request)

    @app.get("/api/v1/trucks/{truck_id}/drive-pin")
    async def read_drive_pin(truck_id: str, request: Request):
        return drive_sessions.read_pin(truck_id, request)

    @app.post("/api/v1/trucks/{truck_id}/drive-pair")
    async def pair_drive(truck_id: str, request: Request):
        return drive_sessions.pair(truck_id, request)

    @app.delete("/api/v1/trucks/{truck_id}/drive-session")
    async def logout_drive(truck_id: str, request: Request):
        return drive_sessions.logout(truck_id, request)

    @app.get("/api/v1/trucks/{truck_id}/drive-control")
    async def read_drive(truck_id: str, request: Request):
        if drive is None:
            raise ApiError("NOT_FOUND")
        operator = drive_sessions.authenticate(truck_id, request)
        state = await asyncio.to_thread(drive.read, operator)
        return JSONResponse(state, headers={"Cache-Control": "no-store"})

    @app.post("/api/v1/trucks/{truck_id}/drive-control")
    async def write_drive(truck_id: str, request: Request):
        if drive is None:
            raise ApiError("NOT_FOUND")
        operator = drive_sessions.authenticate(truck_id, request)
        body = await _read_object(request)
        state = await asyncio.to_thread(drive.execute, operator, body)
        return JSONResponse(state, headers={"Cache-Control": "no-store"})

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
        if frame_source is not None and frame_source not in ("camera", "sample", "twin"):
            raise validation_error("frame_source", "必须是 camera、sample、twin 或 null")
        scene_mode = body.get("scene_mode")
        if scene_mode is not None and scene_mode not in ("reality", "twin"):
            raise validation_error("scene_mode", "必须是 reality、twin 或 null")
        camera_facing = body.get("camera_facing")
        if camera_facing is not None and camera_facing not in ("front", "rear"):
            raise validation_error("camera_facing", "必须是 front、rear 或 null")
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
        payload["scene_mode"] = scene_mode
        payload["camera_facing"] = camera_facing
        return await asyncio.to_thread(service.heartbeat, truck_id, payload, ts)

    def require_expected_mode(request: Request) -> None:
        expected = request.headers.get("X-SmartMine-Expected-Mode")
        if expected is not None and expected != service.mode:
            raise ApiError("CONFLICT", "事件目标模式与孪生服务不一致",
                           {"expected_mode": expected, "actual_mode": service.mode})

    @app.post("/api/v1/trucks/{truck_id}/events")
    async def post_event(truck_id: str, request: Request):
        require_truck(truck_id)
        require_expected_mode(request)
        body = await _read_object(request)
        event = validate_detection_event(body, truck_id=truck_id)
        status, response_body = await asyncio.to_thread(service.handle_event, truck_id, event)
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
        require_expected_mode(request)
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
        objective = body.get("objective")
        if objective is not None:
            if not isinstance(objective, dict):
                raise validation_error("objective", "必须是对象")
            stops = objective.get("stops")
            if not isinstance(stops, list) or not stops:
                raise validation_error("objective.stops", "必须是非空数组")
            normalized_stops: list[dict[str, Any]] = []
            for index, stop in enumerate(stops):
                if not isinstance(stop, dict):
                    raise validation_error(f"objective.stops[{index}]", "必须是对象")
                zone = stop.get("zone")
                action = stop.get("action")
                if zone not in GOAL_POINTS:
                    raise validation_error(
                        f"objective.stops[{index}].zone", "必须是 LOAD_ZONE 或 DUMP_ZONE"
                    )
                if action not in ("LOAD", "DUMP", "IDLE"):
                    raise validation_error(
                        f"objective.stops[{index}].action", "必须是 LOAD、DUMP 或 IDLE"
                    )
                dwell_s = stop.get("dwell_s", 3)
                if type(dwell_s) not in (int, float) or dwell_s < 0 or dwell_s > 3600:
                    raise validation_error(
                        f"objective.stops[{index}].dwell_s", "必须在 0..3600 之间"
                    )
                normalized_stops.append(
                    {"zone": zone, "action": action, "dwell_s": float(dwell_s)}
                )
            objective = {"stops": normalized_stops}
        return await asyncio.to_thread(
            service.dispatch, truck_id, task_type, duration_s, objective=objective
        )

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
        if drive is not None and truck_id == TRUCK_ID:
            command_name = normalized["command_name"]
            paras = normalized["paras"]
            if (command_name == "VehicleMotion" or (command_name == "CarEnable" and paras["armed"])
                    or (command_name == "ActuatorAction" and paras["mode"] != "ALARM")):
                raise ApiError("FORBIDDEN", "受控车辆须使用实车控制权接口")
        outcome, completed_at, snapshot = await asyncio.to_thread(
            service.control_proxy, truck_id, normalized["command_name"], normalized["paras"]
        )
        require_command_confirmation(outcome, truck_id, normalized["command_name"])
        delivered = outcome.status in ("applied", "confirmed")
        if not delivered:
            readback_status = "not_applicable"
            physical_status = "not_applicable"
        elif snapshot.source == "sim":
            readback_status = "simulated"
            physical_status = "simulated"
        elif snapshot.reported_at is not None and snapshot.reported_at > completed_at:
            readback_status = control_readback_status(
                normalized["command_name"], normalized["paras"], snapshot.values
            )
            physical_status = "unverified"
        else:
            readback_status = "pending"
            physical_status = "unverified"
        return {
            "command_id": outcome.command_id,
            "service_id": normalized["service_id"],
            "command_name": normalized["command_name"],
            "paras": normalized["paras"],
            "result_code": outcome.result_code if outcome.result_code is not None else 0,
            "response_paras": outcome.response_paras if outcome.response_paras is not None else normalized["paras"],
            "completed_at": format_iso(completed_at),
            "execution": {
                "delivery_status": "accepted" if delivered else "rejected",
                "readback_status": readback_status,
                "physical_status": physical_status,
                "telemetry_source": snapshot.source,
                "telemetry_observed_at": format_iso(snapshot.observed_at),
                "telemetry_reported_at": format_iso(snapshot.reported_at) if snapshot.reported_at else None,
                "telemetry": snapshot.values,
            },
        }

    # ---------- WebSocket ----------

    @app.websocket("/api/v1/ws")
    async def websocket_endpoint(websocket: WebSocket):
        await websocket.accept()
        queue, hello = await asyncio.to_thread(service.subscribe)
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
