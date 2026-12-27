from __future__ import annotations

import asyncio
import threading
from dataclasses import dataclass, field
from datetime import datetime, timedelta
from typing import Any

from .backend import BASE_POLICY
from .clock import format_iso
from .errors import ApiError, validation_error

KNOWN_TRUCKS = ("DEMO-01", "SIM-02")
RUNNING_STATES = ("TO_LOAD", "LOADING", "HAULING", "DUMPING")
GEOFENCE_ZONES = ("DARK_ZONE", "LOAD_ZONE", "DUMP_ZONE", "RAMP_ZONE")
GEOFENCE_EVENTS = ("enter", "exit")
TABLET_TIMEOUT_S = 15.0
DWELL_S = 3.0
RAMP_SPEED_LIMIT = 40


def require_truck(truck_id: object) -> str:
    if not isinstance(truck_id, str) or truck_id not in KNOWN_TRUCKS:
        raise validation_error("truck_id", "必须是 DEMO-01 或 SIM-02")
    return truck_id


class Hub:
    """WebSocket 广播中心：全局单调 seq、各连接的 asyncio 队列。"""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._seq = 0
        self._subscribers: list[asyncio.Queue] = []
        self.loop: asyncio.AbstractEventLoop | None = None

    def bind_loop(self, loop: asyncio.AbstractEventLoop) -> None:
        self.loop = loop

    def subscribe(self, hello_data: dict[str, Any], now: datetime) -> tuple[asyncio.Queue, dict[str, Any]]:
        queue: asyncio.Queue = asyncio.Queue()
        with self._lock:
            self._subscribers.append(queue)
            self._seq += 1
            hello = {
                "type": "hello",
                "seq": self._seq,
                "server_time": format_iso(now),
                "data": hello_data,
            }
        return queue, hello

    def unsubscribe(self, queue: asyncio.Queue) -> None:
        with self._lock:
            if queue in self._subscribers:
                self._subscribers.remove(queue)

    def publish(self, message_type: str, data: dict[str, Any], now: datetime) -> None:
        with self._lock:
            self._seq += 1
            message = {
                "type": message_type,
                "seq": self._seq,
                "server_time": format_iso(now),
                "data": data,
            }
            loop = self.loop
            subscribers = list(self._subscribers)
        if loop is None:
            return
        for queue in subscribers:
            try:
                loop.call_soon_threadsafe(queue.put_nowait, message)
            except RuntimeError:
                pass


@dataclass
class Task:
    task_id: str
    truck_id: str
    task_type: str
    status: str
    created_at: datetime
    updated_at: datetime
    held_from: str | None = None
    duration_s: int | None = None
    history: list[dict[str, Any]] = field(default_factory=list)
    inspect_deadline: datetime | None = None
    inspect_remaining_s: float | None = None
    seq: int = 0

    def to_dict(self) -> dict[str, Any]:
        return {
            "task_id": self.task_id,
            "truck_id": self.truck_id,
            "task_type": self.task_type,
            "status": self.status,
            "created_at": format_iso(self.created_at),
            "updated_at": format_iso(self.updated_at),
            "held_from": self.held_from,
            "duration_s": self.duration_s,
            "history": [
                {"status": entry["status"], "at": format_iso(entry["at"]), "event": entry["event"]}
                for entry in self.history
            ],
        }


@dataclass
class TabletState:
    online: bool = False
    last_heartbeat_at: datetime | None = None
    scenario: str | None = None
    frame_source: str | None = None


@dataclass
class TruckState:
    truck_id: str
    kind: str
    policy: dict[str, Any] = field(default_factory=lambda: dict(BASE_POLICY))
    zones: list[str] = field(default_factory=list)
    zone_saved: dict[str, Any] = field(default_factory=dict)
    dwell_zone: str | None = None
    dwell_started_at: datetime | None = None
    task: Task | None = None
    tablet: TabletState = field(default_factory=TabletState)
    last_alert: dict[str, Any] | None = None
    camera_link: dict[str, Any] | None = None


@dataclass
class TelemetrySample:
    ts: datetime
    reported_at: datetime | None
    source: str
    values: dict[str, Any]

    def to_dict(self) -> dict[str, Any]:
        return {
            "ts": format_iso(self.ts),
            "reported_at": format_iso(self.reported_at) if self.reported_at is not None else None,
            "source": self.source,
            "values": self.values,
        }


class Service:
    """孪生服务状态与调度状态机。所有状态修改都在同一把锁下执行。"""

    def __init__(self, backend, clock, *, hub: Hub | None = None) -> None:
        self.backend = backend
        self.clock = clock
        self.hub = hub
        self.mode = backend.mode
        self.started_at = clock.now()
        self.lock = threading.RLock()
        self._task_seq = 0
        self._tasks: list[Task] = []
        self._telemetry_cache: dict[str, Any] = {}
        self._last_sample_at: dict[str, datetime | None] = {truck_id: None for truck_id in KNOWN_TRUCKS}
        self._history: dict[str, list[TelemetrySample]] = {truck_id: [] for truck_id in KNOWN_TRUCKS}
        self._events: dict[str, list[dict[str, Any]]] = {truck_id: [] for truck_id in KNOWN_TRUCKS}
        self._event_results: dict[str, tuple[int, dict[str, Any]]] = {}
        self.trucks: dict[str, TruckState] = {
            "DEMO-01": TruckState("DEMO-01", "real"),
            "SIM-02": TruckState("SIM-02", "sim"),
        }

    # ---------- 广播 ----------

    def emit_task_update(self, task: Task) -> None:
        if self.hub is not None:
            self.hub.publish("task.update", {"task": task.to_dict()}, self.clock.now())

    def emit_camera_link(self, data: dict[str, Any]) -> None:
        if self.hub is not None:
            self.hub.publish("camera.link", data, self.clock.now())

    # ---------- 任务 ----------

    def _new_task_id(self, now: datetime) -> str:
        self._task_seq += 1
        return f"t-{now.strftime('%Y%m%d')}-{self._task_seq:04d}"

    def _append_status(
        self, task: Task, status: str, event: str, now: datetime, *, held_from: str | None | object = ...
    ) -> None:
        task.status = status
        if held_from is not ...:
            task.held_from = held_from  # type: ignore[assignment]
        task.updated_at = now
        task.history.append({"status": status, "at": now, "event": event})

    def dispatch(
        self, truck_id: str, task_type: str, duration_s: int | None, *, event: str = "dispatch"
    ) -> dict[str, Any]:
        with self.lock:
            now = self.clock.now()
            return self._dispatch_locked(truck_id, task_type, duration_s, event=event, now=now)

    def _dispatch_locked(
        self, truck_id: str, task_type: str, duration_s: int | None, *, event: str, now: datetime
    ) -> dict[str, Any]:
        truck = self.trucks[truck_id]
        if truck.task is not None and truck.task.status in RUNNING_STATES + ("SAFETY_HOLD",):
            raise ApiError(
                "CONFLICT",
                "车辆已有未结束的任务",
                {"truck_id": truck_id, "task_id": truck.task.task_id, "status": truck.task.status},
            )
        status = "TO_LOAD" if task_type == "HAUL" else "HAULING"
        task = Task(
            task_id=self._new_task_id(now),
            truck_id=truck_id,
            task_type=task_type,
            status=status,
            created_at=now,
            updated_at=now,
            duration_s=duration_s if task_type == "INSPECT" else None,
            history=[{"status": status, "at": now, "event": event}],
            inspect_deadline=now + timedelta(seconds=duration_s) if task_type == "INSPECT" and duration_s else None,
            seq=self._task_seq,
        )
        truck.task = task
        truck.dwell_zone = None
        truck.dwell_started_at = None
        self._tasks.append(task)
        self.emit_task_update(task)
        return task.to_dict()

    def find_task(self, task_id: str) -> Task:
        for task in self._tasks:
            if task.task_id == task_id:
                return task
        raise ApiError("NOT_FOUND", "任务不存在", {"task_id": task_id})

    def reset(self, task_id: str, operator: str | None = None) -> dict[str, Any]:
        with self.lock:
            now = self.clock.now()
            task = self.find_task(task_id)
            if task.status == "SAFETY_HOLD":
                raise ApiError(
                    "CONFLICT",
                    "任务处于 SAFETY_HOLD，必须先安全解除",
                    {"task_id": task.task_id, "truck_id": task.truck_id, "status": task.status},
                )
            truck = self.trucks[task.truck_id]
            if task.status != "IDLE":
                self._append_status(task, "IDLE", "reset", now, held_from=None)
                task.inspect_deadline = None
                task.inspect_remaining_s = None
                truck.dwell_zone = None
                truck.dwell_started_at = None
                self.emit_task_update(task)
            self._run_command(truck, "ActuatorAction", {"mode": "IDLE", "alarm": False}, now)
            return task.to_dict()

    # ---------- 命令代理 ----------

    def _run_command(self, truck: TruckState, command_name: str, paras: dict[str, Any], now: datetime):
        return self.backend.send_command(truck.truck_id, command_name, paras, now)

    def control_proxy(self, truck_id: str, command_name: str, paras: dict[str, Any]):
        with self.lock:
            now = self.clock.now()
            truck = self.trucks[truck_id]
            outcome = self._run_command(truck, command_name, paras, now)
            if outcome.status in ("applied", "confirmed"):
                if command_name == "EdgePolicy":
                    truck.policy = dict(paras)
                if command_name == "CarEnable" and paras.get("armed") is False:
                    self._apply_emergency_stop(truck, now, "CarEnable armed=false")
            return outcome, outcome.completed_at or now

    def _apply_emergency_stop(self, truck: TruckState, now: datetime, event: str) -> None:
        task = truck.task
        if task is not None and task.status in RUNNING_STATES:
            held_from = task.status
            self._append_status(task, "SAFETY_HOLD", event, now, held_from=held_from)
            self.emit_task_update(task)

    # ---------- 车轮/车队 ----------

    def _check_tablet(self, now: datetime) -> None:
        for truck in self.trucks.values():
            if truck.tablet.online and truck.tablet.last_heartbeat_at is not None:
                if (now - truck.tablet.last_heartbeat_at).total_seconds() > TABLET_TIMEOUT_S:
                    truck.tablet.online = False

    def truck_snapshot(self, truck_id: str, now: datetime, equilibrium: Any) -> dict[str, Any]:
        truck = self.trucks[truck_id]
        age_ms = 0
        if equilibrium.reported_at is not None:
            age_ms = max(0, int((equilibrium.observed_at - equilibrium.reported_at).total_seconds() * 1000))
        tablet = truck.tablet
        return {
            "truck_id": truck.truck_id,
            "kind": truck.kind,
            "device_id": self.backend.device_id_for(truck_id),
            "online": equilibrium.online,
            "telemetry": equilibrium.values,
            "telemetry_source": {
                "kind": equilibrium.source,
                "observed_at": format_iso(equilibrium.observed_at),
                "reported_at": (
                    format_iso(equilibrium.reported_at) if equilibrium.reported_at is not None else None
                ),
                "age_ms": age_ms,
            },
            "policy": dict(truck.policy),
            "zones": list(truck.zones),
            "tablet": {
                "online": tablet.online,
                "last_heartbeat_at": (
                    format_iso(tablet.last_heartbeat_at) if tablet.last_heartbeat_at is not None else None
                ),
                "scenario": tablet.scenario,
                "frame_source": tablet.frame_source,
            },
            "task": truck.task.to_dict() if truck.task is not None else None,
            "last_alert": truck.last_alert,
        }

    def fleet_snapshot(self) -> dict[str, Any]:
        with self.lock:
            now = self.clock.now()
            self._check_tablet(now)
            trucks = []
            for truck_id in KNOWN_TRUCKS:
                snapshot = self.backend.read_telemetry(truck_id, now, refresh=True)
                self._telemetry_cache[truck_id] = snapshot
                trucks.append(self.truck_snapshot(truck_id, now, snapshot))
            return {"server_time": format_iso(now), "mode": self.mode, "trucks": trucks}

    def telemetry_history(self, truck_id: str, limit: int = 60, before: datetime | None = None) -> dict[str, Any]:
        with self.lock:
            samples = self._history[truck_id]
            if before is not None:
                samples = [sample for sample in samples if sample.ts < before]
            samples = samples[-limit:] if limit > 0 else []
            return {
                "truck_id": truck_id,
                "interval_ms": 1000,
                "samples": [sample.to_dict() for sample in samples],
            }

    def tick(self) -> None:
        with self.lock:
            now = self.clock.now()
            self._check_tablet(now)
            for truck_id in KNOWN_TRUCKS:
                last = self._last_sample_at[truck_id]
                if last is not None and (now - last).total_seconds() < 1.0:
                    continue
                try:
                    snapshot = self.backend.read_telemetry(truck_id, now, refresh=True)
                except Exception:  # noqa: BLE001 - 周期采样失败不终止后台循环
                    continue
                self._telemetry_cache[truck_id] = snapshot
                self._last_sample_at[truck_id] = now
                buffer = self._history[truck_id]
                buffer.append(
                    TelemetrySample(
                        ts=now,
                        reported_at=snapshot.reported_at,
                        source=snapshot.source,
                        values=dict(snapshot.values),
                    )
                )
                if len(buffer) > 600:
                    del buffer[: len(buffer) - 600]
                try:
                    self.backend.poll(now)
                except Exception:  # noqa: BLE001
                    pass
