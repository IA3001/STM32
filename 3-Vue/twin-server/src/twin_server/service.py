from __future__ import annotations

import asyncio
import threading
from dataclasses import dataclass, field
from datetime import datetime, timedelta
from typing import Any

from .backend import BASE_POLICY
from .clock import format_iso
from .errors import ApiError, require_command_confirmation, validation_error
from .road_network import (
    START_POSE,
    RoutePlan,
    RoutePose,
    plan_route,
    speed_limit_pct_at,
    step_route,
)

KNOWN_TRUCKS = ("DEMO-01", "SIM-02")
RUNNING_STATES = ("TO_LOAD", "LOADING", "HAULING", "DUMPING")
GEOFENCE_ZONES = ("DARK_ZONE", "LOAD_ZONE", "DUMP_ZONE", "RAMP_ZONE")
GEOFENCE_EVENTS = ("enter", "exit")
TABLET_TIMEOUT_S = 15.0
DWELL_S = 3.0
RAMP_SPEED_LIMIT = 40
SIM_STAGES = (
    ("TO_LOAD", 2.0, "LOADING", "sim enter LOAD_ZONE", "LOAD"),
    ("LOADING", 3.0, "HAULING", "sim loading done", "IDLE"),
    ("HAULING", 5.0, "DUMPING", "sim enter DUMP_ZONE", "DUMP"),
    ("DUMPING", 3.0, "COMPLETED", "sim dumping done", "IDLE"),
)
SIM_RESET_DELAY_S = 5.0
PROGRAM_ACTION_DWELL_S = 3.0
PROGRAM_THROTTLE = 30
PROGRAM_LEASE_RENEW_INTERVAL_S = 1.0


def require_truck(truck_id: object) -> str:
    if not isinstance(truck_id, str) or truck_id not in KNOWN_TRUCKS:
        raise validation_error("truck_id", "必须是 DEMO-01 或 SIM-02")
    return truck_id


class Hub:
    """WebSocket 广播中心：全局单调 seq、各连接的 asyncio 队列。"""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._seq = 1
        self._subscribers: list[asyncio.Queue] = []
        self.loop: asyncio.AbstractEventLoop | None = None

    def bind_loop(self, loop: asyncio.AbstractEventLoop) -> None:
        self.loop = loop

    def subscribe(self, hello_data: dict[str, Any], now: datetime) -> tuple[asyncio.Queue, dict[str, Any]]:
        queue: asyncio.Queue = asyncio.Queue()
        with self._lock:
            self._subscribers.append(queue)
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

    def has_subscribers(self) -> bool:
        with self._lock:
            return bool(self._subscribers)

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
            if loop is None:
                return
            for queue in self._subscribers:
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
    objective: dict[str, Any] | None = None
    seq: int = 0

    def to_dict(self) -> dict[str, Any]:
        result = {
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
        if self.objective is not None:
            result["objective"] = self.objective
        return result


@dataclass
class TabletState:
    online: bool = False
    last_heartbeat_at: datetime | None = None
    scenario: str | None = None
    frame_source: str | None = None
    scene_mode: str | None = None
    camera_facing: str | None = None


@dataclass
class TruckState:
    truck_id: str
    kind: str
    policy: dict[str, Any] = field(default_factory=lambda: dict(BASE_POLICY))
    zones: list[str] = field(default_factory=list)
    zone_saved: dict[str, Any] = field(default_factory=dict)
    dwell_zone: str | None = None
    dwell_deadline: datetime | None = None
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


@dataclass
class ProgramState:
    stage_started_at: datetime
    target: tuple[int, int] | None = None
    last_renew_at: datetime | None = None
    last_step_at: datetime | None = None
    pose: RoutePose = field(default_factory=lambda: RoutePose(START_POSE.x, START_POSE.z, START_POSE.heading))
    route: RoutePlan | None = None
    waypoint_index: int = 1
    route_goal: str | None = None
    route_phase: str = "planning"
    held_phase: str | None = None
    arrived: bool = False
    stop_index: int = 0
    stops: tuple[dict[str, Any], ...] = ()


def _wheel_outputs(throttle: int, steer: int) -> tuple[int, int]:
    return (
        max(-100, min(100, throttle - steer)),
        max(-100, min(100, throttle + steer)),
    )


class Service:
    """孪生服务状态与调度状态机。所有状态修改都在同一把锁下执行。"""

    def __init__(self, backend, clock, *, hub: Hub | None = None, drive=None) -> None:
        self.backend = backend
        self.clock = clock
        self.drive = drive
        self.hub = hub
        self.mode = backend.mode
        self.started_at = clock.now()
        self.lock = threading.RLock()
        self._task_seq = 0
        self._tasks: list[Task] = []
        self._history: dict[str, list[TelemetrySample]] = {truck_id: [] for truck_id in KNOWN_TRUCKS}
        self._last_sample_at: dict[str, datetime | None] = {truck_id: None for truck_id in KNOWN_TRUCKS}
        self._events: dict[str, list[dict[str, Any]]] = {truck_id: [] for truck_id in KNOWN_TRUCKS}
        self._event_results: dict[str, tuple[int, dict[str, Any]]] = {}
        self._programs: dict[str, ProgramState] = {}
        self._last_program_poses: dict[str, RoutePose] = {
            "DEMO-01": RoutePose(START_POSE.x, START_POSE.z, START_POSE.heading),
        }
        self._sim_dispatch_at: datetime | None = None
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

    def emit_alert(self, data: dict[str, Any]) -> None:
        if self.hub is not None:
            self.hub.publish("alert", data, self.clock.now())

    # ---------- 任务 ----------

    def _new_task_id(self, now: datetime) -> str:
        self._task_seq += 1
        return f"t-{now.strftime('%Y%m%d')}-{self._task_seq:04d}"

    def _append_status(
        self,
        task: Task,
        status: str,
        event: str,
        at: datetime,
        *,
        held_from: str | None | object = ...,
    ) -> None:
        task.status = status
        if held_from is not ...:
            task.held_from = held_from  # type: ignore[assignment]
        task.updated_at = at
        task.history.append({"status": status, "at": at, "event": event})

    def dispatch(
        self,
        truck_id: str,
        task_type: str,
        duration_s: int | None,
        *,
        event: str = "dispatch",
        objective: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        with self.lock:
            now = self.clock.now()
            if self._uses_live_program(truck_id, task_type):
                self._prepare_live_program_locked()
                if objective is None:
                    objective = {"stops": [dict(stop) for stop in self._default_program_stops()]}
            task = self._dispatch_locked(
                truck_id, task_type, duration_s, event=event, now=now, objective=objective
            )
            if self._uses_live_program(truck_id, task_type):
                task_obj = self.find_task(task["task_id"])
                pose = self._last_program_poses.get(truck_id, START_POSE)
                program = ProgramState(
                    now,
                    last_renew_at=now,
                    last_step_at=now,
                    pose=RoutePose(pose.x, pose.z, pose.heading),
                )
                stops = self._program_stops(task_obj)
                program.stops = stops
                self._plan_program_route_locked(program, stops[0]["zone"])
                self._programs[task_obj.task_id] = program
                try:
                    self.drive.execute_programmatic("arm")
                    self._send_program_motion_locked(task_obj, program)
                except ApiError:
                    self._fail_program_locked(task_obj, "program start failed", now)
                    raise
            return task

    def _uses_live_program(self, truck_id: str, task_type: str) -> bool:
        return self.mode == "live" and truck_id == "DEMO-01" and task_type == "HAUL" and self.drive is not None

    def _prepare_live_program_locked(self) -> None:
        state = self.drive.programmatic_status()
        if state.get("owner") != "dispatcher" or not state.get("lease_id"):
            raise ApiError("CONFLICT", "请先在驾控面板取得大屏远程控制权")
        if state.get("SafetyHold"):
            raise ApiError("CONFLICT", "车辆仍处于安全联锁")
        if state.get("MotorArmed") or state.get("left") or state.get("right"):
            raise ApiError("CONFLICT", "开始任务前车辆必须停车并锁定")

    def _program_stops(self, task: Task) -> tuple[dict[str, Any], ...]:
        if task.objective is not None:
            stops = task.objective.get("stops")
            if isinstance(stops, list) and stops:
                return tuple(dict(stop) for stop in stops)
        return self._default_program_stops()

    @staticmethod
    def _default_program_stops() -> tuple[dict[str, Any], ...]:
        return (
            {"zone": "LOAD_ZONE", "action": "LOAD", "dwell_s": PROGRAM_ACTION_DWELL_S},
            # The route is a map objective. These waypoints are real semantic
            # areas on the mine map, not timed motion commands.
            {"zone": "DARK_ZONE", "action": "IDLE", "dwell_s": 0},
            {"zone": "RAMP_ZONE", "action": "IDLE", "dwell_s": 0},
            {"zone": "DUMP_ZONE", "action": "DUMP", "dwell_s": PROGRAM_ACTION_DWELL_S},
        )

    @staticmethod
    def _program_arrival_status(action: str) -> str:
        return {"LOAD": "LOADING", "DUMP": "DUMPING", "IDLE": "HAULING"}.get(action, "HAULING")

    @staticmethod
    def _program_done_event(action: str, final: bool) -> str:
        if action == "LOAD":
            return "programmatic loading done"
        if action == "DUMP" and final:
            return "programmatic dumping done"
        return "programmatic action done"

    def _plan_program_route_locked(self, program: ProgramState, goal: str) -> None:
        program.route = plan_route(program.pose, goal)
        program.route_goal = goal
        program.route_phase = "enroute"
        program.waypoint_index = 1
        program.arrived = False

    def _send_program_motion_locked(
        self, task: Task, program: ProgramState, *, now: datetime | None = None
    ) -> bool:
        if program.route is None:
            return False
        moment = now or self.clock.now()
        dt = 0.0
        if program.last_step_at is not None:
            dt = max(0.0, (moment - program.last_step_at).total_seconds())
        program.last_step_at = moment
        pose, index, arrived, command = step_route(
            program.pose,
            program.route,
            program.waypoint_index,
            dt,
            throttle=round(PROGRAM_THROTTLE * speed_limit_pct_at(program.pose) / 100),
        )
        if arrived:
            program.route_phase = "arrived"
            self._set_program_motion_locked(task, 0, 0)
            program.pose = pose
            program.waypoint_index = index
            program.arrived = True
            return True
        program.route_phase = "turning" if command[0] == 0 and command[1] != 0 else "enroute"
        self._set_program_motion_locked(task, command[0], command[1])
        program.pose = pose
        program.waypoint_index = index
        program.arrived = False
        return False

    def _set_program_motion_locked(self, task: Task, throttle: int, steer: int) -> None:
        program = self._programs.get(task.task_id)
        if program is None or self.drive is None:
            return
        target = (throttle, steer)
        if program.target == target:
            return
        self.drive.execute_programmatic(
            "motion",
            throttle=throttle,
            steer=steer,
        )
        program.target = target

    def _renew_program_lease_locked(self, task: Task, now: datetime) -> None:
        program = self._programs.get(task.task_id)
        if program is None or self.drive is None:
            return
        if program.last_renew_at is not None and (
            now - program.last_renew_at
        ).total_seconds() < PROGRAM_LEASE_RENEW_INTERVAL_S:
            return
        try:
            self.drive.execute_programmatic("renew")
        except ApiError as error:
            # The dispatch loop and the visible drive panel can renew the same
            # dispatcher lease at the same time. The controller rejects a
            # renewal while another command is in flight so command ordering
            # stays deterministic. That transient conflict does not revoke the
            # lease and must be retried on the next tick instead of turning a
            # running haul into SAFETY_HOLD.
            if error.code == "CONFLICT" and error.message == "该车的控制操作正在处理":
                return
            raise
        program.last_renew_at = now

    def _stop_program_motion_locked(self, task: Task) -> None:
        self._set_program_motion_locked(task, 0, 0)

    def _program_actuator_locked(self, truck: TruckState, mode: str, now: datetime) -> None:
        outcome = self._run_command(truck, "ActuatorAction", {"mode": mode, "alarm": False}, now)
        require_command_confirmation(outcome, truck.truck_id, "ActuatorAction")

    def _fail_program_locked(self, task: Task, event: str, now: datetime) -> None:
        program = self._programs.get(task.task_id)
        if program is not None:
            self._last_program_poses[task.truck_id] = RoutePose(
                program.pose.x, program.pose.z, program.pose.heading
            )
            program.target = None
            program.held_phase = program.route_phase
            program.route_phase = "held"
        truck = self.trucks[task.truck_id]
        if self.drive is not None:
            try:
                self.drive.execute_programmatic("stop")
            except ApiError:
                pass
        if task.status in RUNNING_STATES:
            self._append_status(task, "SAFETY_HOLD", event, now, held_from=task.status)
            truck.dwell_zone = None
            truck.dwell_deadline = None
            self.emit_task_update(task)

    def _advance_live_programs(self, now: datetime) -> None:
        if self.mode != "live" or self.drive is None:
            return
        for task_id, program in list(self._programs.items()):
            task = next((item for item in self._tasks if item.task_id == task_id), None)
            if task is None or task.status not in RUNNING_STATES:
                self._programs.pop(task_id, None)
                continue
            truck = self.trucks[task.truck_id]
            try:
                self._renew_program_lease_locked(task, now)
                if program.route_phase == "dwell":
                    # Dwell is a route phase, not a task-status shortcut. It
                    # also covers semantic pass-through stops such as the
                    # tunnel and ramp where the action is IDLE.
                    self._stop_program_motion_locked(task)
                    stop = program.stops[program.stop_index]
                    dwell_s = float(stop.get("dwell_s", PROGRAM_ACTION_DWELL_S))
                    if (now - program.stage_started_at).total_seconds() >= dwell_s:
                        self._program_actuator_locked(truck, "IDLE", now)
                        program.stop_index += 1
                        if program.stop_index >= len(program.stops):
                            self.drive.execute_programmatic("stop")
                            self._append_status(
                                task, "COMPLETED", self._program_done_event(stop["action"], True), now
                            )
                            self._last_program_poses[task.truck_id] = RoutePose(
                                program.pose.x, program.pose.z, program.pose.heading
                            )
                            self._programs.pop(task_id, None)
                        else:
                            self._append_status(
                                task, "HAULING", self._program_done_event(stop["action"], False), now
                            )
                            self._plan_program_route_locked(program, program.stops[program.stop_index]["zone"])
                            program.last_step_at = now
                            program.stage_started_at = now
                elif task.status in ("TO_LOAD", "HAULING"):
                    if self._send_program_motion_locked(task, program, now=now):
                        stop = program.stops[program.stop_index]
                        self._program_actuator_locked(truck, stop["action"], now)
                        arrival_status = self._program_arrival_status(stop["action"])
                        event = f"programmatic enter {stop['zone']}"
                        self._append_status(task, arrival_status, event, now)
                        program.stage_started_at = now
                        program.route_phase = "dwell"
                self.emit_task_update(task)
            except ApiError as error:
                if error.code == "CONFLICT" and error.message == "该车的控制操作正在处理":
                    self.emit_task_update(task)
                    continue
                self._fail_program_locked(task, "program execution failed", now)

    def _dispatch_locked(
        self,
        truck_id: str,
        task_type: str,
        duration_s: int | None,
        *,
        event: str,
        now: datetime,
        objective: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        truck = self.trucks[truck_id]
        if truck.task is not None and truck.task.status in RUNNING_STATES + ("SAFETY_HOLD",):
            raise ApiError(
                "CONFLICT",
                "车辆已有未结束的任务",
                {"truck_id": truck_id, "task_id": truck.task.task_id, "status": truck.task.status},
            )
        first_action = None
        if objective is not None:
            stops = objective.get("stops")
            if isinstance(stops, list) and stops and isinstance(stops[0], dict):
                first_action = stops[0].get("action")
        status = "TO_LOAD" if task_type == "HAUL" and first_action != "DUMP" else "HAULING"
        task = Task(
            task_id=self._new_task_id(now),
            truck_id=truck_id,
            task_type=task_type,
            status=status,
            created_at=now,
            updated_at=now,
            duration_s=duration_s if task_type == "INSPECT" else None,
            history=[{"status": status, "at": now, "event": event}],
            inspect_deadline=now + timedelta(seconds=duration_s)
            if task_type == "INSPECT" and duration_s is not None
            else None,
            objective=objective,
            seq=self._task_seq,
        )
        truck.task = task
        truck.dwell_zone = None
        truck.dwell_deadline = None
        self._tasks.append(task)
        self.emit_task_update(task)
        return task.to_dict()

    def find_task(self, task_id: str) -> Task:
        for task in self._tasks:
            if task.task_id == task_id:
                return task
        raise ApiError("NOT_FOUND", "任务不存在", {"task_id": task_id})

    def get_task(self, task_id: str) -> dict[str, Any]:
        with self.lock:
            return self.find_task(task_id).to_dict()

    def list_tasks(self, truck_id: str | None = None) -> dict[str, Any]:
        with self.lock:
            tasks = [task for task in self._tasks if truck_id is None or task.truck_id == truck_id]
            tasks = sorted(tasks, key=lambda task: (task.created_at, task.seq), reverse=True)
            return {"tasks": [task.to_dict() for task in tasks]}

    def reset(self, task_id: str, operator: str | None = None) -> dict[str, Any]:
        with self.lock:
            now = self.clock.now()
            task = self.find_task(task_id)
            truck = self.trucks[task.truck_id]
            if truck.task is not task:
                raise ApiError(
                    "CONFLICT",
                    "只能复位车辆的当前任务",
                    {"task_id": task.task_id, "truck_id": task.truck_id, "status": task.status},
                )
            if task.status == "SAFETY_HOLD":
                raise ApiError(
                    "CONFLICT",
                    "任务处于 SAFETY_HOLD，必须先安全解除",
                    {"task_id": task.task_id, "truck_id": task.truck_id, "status": task.status},
                )
            if task.status != "IDLE":
                if task.task_id in self._programs:
                    try:
                        self._stop_program_motion_locked(task)
                        if self.drive is not None:
                            self.drive.execute_programmatic("stop")
                    except ApiError:
                        pass
                    program = self._programs.pop(task.task_id, None)
                    if program is not None:
                        self._last_program_poses[task.truck_id] = RoutePose(
                            program.pose.x, program.pose.z, program.pose.heading
                        )
                self._append_status(task, "IDLE", "reset", now, held_from=None)
                task.inspect_deadline = None
                task.inspect_remaining_s = None
                truck.dwell_zone = None
                truck.dwell_deadline = None
                self.emit_task_update(task)
            self._run_command(truck, "ActuatorAction", {"mode": "IDLE", "alarm": False}, now)
            return task.to_dict()

    def release(self, task_id: str, operator: str | None = None, note: str | None = None) -> dict[str, Any]:
        with self.lock:
            now = self.clock.now()
            task = self.find_task(task_id)
            if task.status != "SAFETY_HOLD":
                raise ApiError(
                    "CONFLICT",
                    "任务不在 SAFETY_HOLD",
                    {"task_id": task.task_id, "truck_id": task.truck_id, "status": task.status},
                )
            truck = self.trucks[task.truck_id]
            self._reconcile_zone_policy(truck, now)
            clear = self._run_command(truck, "ActuatorAction", {"mode": "IDLE", "alarm": False}, now)
            require_command_confirmation(clear, truck.truck_id, "ActuatorAction")
            now = self.clock.now()
            program = self._programs.get(task.task_id)
            if program is not None and self.drive is not None:
                resume = getattr(self.drive, "resume_programmatic", None)
                if resume is None:
                    raise ApiError("CONFLICT", "程序任务缺少可恢复的调度控制权")
                resume()
                self.drive.execute_programmatic("arm")
                if program.held_phase is not None:
                    program.route_phase = program.held_phase
                    program.held_phase = None
                if program.route_phase == "dwell":
                    program.stage_started_at = now
                else:
                    program.last_step_at = now
                program.target = None
            target = task.held_from
            restart_dwell: str | None = None
            if target == "LOADING":
                if "LOAD_ZONE" in truck.zones:
                    restart_dwell = "LOAD_ZONE"
                else:
                    target = "TO_LOAD"
            elif target == "DUMPING":
                if "DUMP_ZONE" in truck.zones:
                    restart_dwell = "DUMP_ZONE"
                else:
                    target = "HAULING"
            if target is None:
                target = "IDLE"
            self._append_status(task, target, "release", now, held_from=None)
            if restart_dwell is not None:
                truck.dwell_zone = restart_dwell
                truck.dwell_deadline = now + timedelta(seconds=DWELL_S)
            else:
                truck.dwell_zone = None
                truck.dwell_deadline = None
            if task.task_type == "INSPECT" and target == "HAULING":
                remaining = task.inspect_remaining_s if task.inspect_remaining_s is not None else 0.0
                task.inspect_deadline = now + timedelta(seconds=remaining)
                task.inspect_remaining_s = None
            self.emit_task_update(task)
            return task.to_dict()

    # ---------- 命令 ----------

    def _run_command(self, truck: TruckState, command_name: str, paras: dict[str, Any], now: datetime):
        return self.backend.send_command(truck.truck_id, command_name, paras, now)

    @staticmethod
    def command_result(command_name: str, paras: dict[str, Any], outcome) -> dict[str, Any]:
        entry: dict[str, Any] = {"command_name": command_name, "paras": paras, "status": outcome.status}
        if outcome.status == "failed":
            entry["error_code"] = outcome.error_code or "IOTDA_ERROR"
        else:
            entry["result_code"] = outcome.result_code if outcome.result_code is not None else 0
        return entry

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
            # 返回命令完成时的车端读数。live 后端的读数可能仍是旧影子，
            # 由 API 层根据来源和时间戳标记为 pending，不能把命令回执冒充成固件回读。
            snapshot = self.backend.read_telemetry(truck_id, outcome.completed_at or now)
            return outcome, outcome.completed_at or now, snapshot

    def _apply_emergency_stop(self, truck: TruckState, now: datetime, event: str) -> None:
        """契约 7.2：控制代理 CarEnable{armed:false} 使运行态任务进入 SAFETY_HOLD，随后下发告警命令。"""
        task = truck.task
        if task is not None and task.status in RUNNING_STATES:
            held_from = task.status
            if task.task_type == "INSPECT" and task.inspect_deadline is not None:
                task.inspect_remaining_s = max(0.0, (task.inspect_deadline - now).total_seconds())
            self._append_status(task, "SAFETY_HOLD", event, now, held_from=held_from)
            truck.dwell_zone = None
            truck.dwell_deadline = None
            self.emit_task_update(task)
            # 进入 SAFETY_HOLD 后先锁死（上一条 CarEnable），再让车端进入告警
            self._run_command(truck, "ActuatorAction", {"mode": "ALARM", "alarm": True}, now)

    # ---------- 检测事件 ----------

    def handle_event(self, truck_id: str, event: dict[str, Any]) -> tuple[int, dict[str, Any]]:
        with self.lock:
            now = self.clock.now()
            event_id = event["event_id"]
            cached = self._event_results.get(event_id)
            if cached is not None:
                return 200, cached[1]
            truck = self.trucks[truck_id]
            task = truck.task
            hold_triggered = False
            if task is not None and task.status in RUNNING_STATES:
                hold_triggered = True
                if task.task_type == "INSPECT" and task.inspect_deadline is not None:
                    task.inspect_remaining_s = max(0.0, (task.inspect_deadline - now).total_seconds())
                self._append_status(
                    task,
                    "SAFETY_HOLD",
                    f"DetectionEvent {event_id[:8]} {event['severity']}",
                    now,
                    held_from=task.status,
                )
                truck.dwell_zone = None
                truck.dwell_deadline = None
                self.emit_task_update(task)
            commands = []
            for command_name, paras in (
                ("CarEnable", {"armed": False}),
                ("ActuatorAction", {"mode": "ALARM", "alarm": True}),
            ):
                outcome = self._run_command(truck, command_name, paras, now)
                commands.append(self.command_result(command_name, paras, outcome))
            task_status = task.status if task is not None else None
            received_at = format_iso(now)
            timeline_item = dict(event)
            timeline_item.update(
                {
                    "received_at": received_at,
                    "task_status": task_status,
                    "hold_triggered": hold_triggered,
                    "commands": commands,
                }
            )
            self._events[truck_id].append(timeline_item)
            alert_data = {
                "truck_id": truck_id,
                "event": dict(event),
                "received_at": received_at,
                "task_status": task_status,
                "commands": commands,
            }
            truck.last_alert = alert_data
            self.emit_alert(alert_data)
            body = {
                "accepted": True,
                "event_id": event_id,
                "task_status": task_status,
                "commands": commands,
            }
            self._event_results[event_id] = (202, body)
            return 202, body

    def list_events(self, truck_id: str, limit: int = 50) -> dict[str, Any]:
        with self.lock:
            events = list(reversed(self._events[truck_id]))[:limit]
            return {"truck_id": truck_id, "events": events}

    # ---------- 围栏 ----------

    def _set_policy(self, truck: TruckState, policy: dict[str, Any], now: datetime):
        outcome = None
        if policy != truck.policy:
            outcome = self._run_command(truck, "EdgePolicy", policy, now)
            if outcome.status in ("applied", "confirmed"):
                truck.policy = dict(policy)
        return outcome

    def _reconcile_zone_policy(self, truck: TruckState, now: datetime):
        policy = dict(truck.policy)
        saved = dict(truck.zone_saved)
        for zone, key in (("DARK_ZONE", "auto_headlight"), ("RAMP_ZONE", "speed_limit_pct")):
            if zone in truck.zones:
                base = saved.setdefault(zone, policy[key])
                policy[key] = True if zone == "DARK_ZONE" else min(base, RAMP_SPEED_LIMIT)
            elif zone in saved:
                policy[key] = saved.pop(zone)
        outcome = self._set_policy(truck, policy, now)
        if outcome is not None:
            require_command_confirmation(outcome, truck.truck_id, "EdgePolicy")
        truck.zone_saved = saved
        return outcome

    def _settle_dwell(self, truck: TruckState, moment: datetime, timestamp: datetime) -> None:
        """停留满 3 s 就推进任务；命令在推进时下发，但不随围栏响应返回。"""
        task = truck.task
        if task is None or truck.dwell_deadline is None or moment < truck.dwell_deadline:
            return
        if task.status == "LOADING" and truck.dwell_zone == "LOAD_ZONE" and "LOAD_ZONE" in truck.zones:
            truck.dwell_zone = None
            truck.dwell_deadline = None
            self._append_status(task, "HAULING", "loading done", timestamp)
            self.emit_task_update(task)
            self._run_command(truck, "ActuatorAction", {"mode": "IDLE", "alarm": False}, timestamp)
        elif task.status == "DUMPING" and truck.dwell_zone == "DUMP_ZONE" and "DUMP_ZONE" in truck.zones:
            truck.dwell_zone = None
            truck.dwell_deadline = None
            self._append_status(task, "COMPLETED", "dumping done", timestamp)
            self.emit_task_update(task)
            self._run_command(truck, "ActuatorAction", {"mode": "IDLE", "alarm": False}, timestamp)

    def geofence_event(self, truck_id: str, zone: str, action: str, at: datetime) -> dict[str, Any]:
        with self.lock:
            now = self.clock.now()
            truck = self.trucks[truck_id]
            if truck.dwell_deadline is not None:
                self._settle_dwell(truck, at, truck.dwell_deadline)
            task = truck.task
            commands: list[dict[str, Any]] = []
            is_enter = action == "enter"
            if (is_enter and zone in truck.zones) or (not is_enter and zone not in truck.zones):
                return {
                    "accepted": True,
                    "truck_id": truck_id,
                    "zones": list(truck.zones),
                    "task_status": task.status if task is not None else None,
                    "commands": [],
                }
            if is_enter:
                truck.zones.append(zone)
            else:
                truck.zones.remove(zone)
            if task is not None and task.status == "SAFETY_HOLD":
                return {
                    "accepted": True,
                    "truck_id": truck_id,
                    "zones": list(truck.zones),
                    "task_status": task.status,
                    "commands": [],
                }
            if zone in ("DARK_ZONE", "RAMP_ZONE"):
                policy = dict(truck.policy)
                if zone == "DARK_ZONE":
                    key, wanted = "auto_headlight", True
                else:
                    key, wanted = "speed_limit_pct", RAMP_SPEED_LIMIT
                if is_enter:
                    truck.zone_saved[zone] = policy[key]
                    if key == "auto_headlight":
                        policy[key] = wanted
                    else:
                        policy[key] = min(policy[key], wanted)
                else:
                    saved = truck.zone_saved.pop(zone, None)
                    if saved is not None:
                        policy[key] = saved
                outcome = self._set_policy(truck, policy, now)
                if outcome is not None:
                    commands.append(self.command_result("EdgePolicy", policy, outcome))
            if task is not None and task.task_type == "HAUL" and task.task_id not in self._programs:
                transition = None
                if zone == "LOAD_ZONE" and is_enter and task.status == "TO_LOAD":
                    transition = ("LOADING", "enter LOAD_ZONE", "LOAD", "LOAD_ZONE")
                elif zone == "LOAD_ZONE" and not is_enter and task.status == "LOADING":
                    transition = ("TO_LOAD", "exit LOAD_ZONE", "IDLE", None)
                elif zone == "DUMP_ZONE" and is_enter and task.status == "HAULING":
                    transition = ("DUMPING", "enter DUMP_ZONE", "DUMP", "DUMP_ZONE")
                elif zone == "DUMP_ZONE" and not is_enter and task.status == "DUMPING":
                    transition = ("HAULING", "exit DUMP_ZONE", "IDLE", None)
                if transition is not None:
                    new_status, history_event, mode, dwell_zone = transition
                    self._append_status(task, new_status, history_event, at)
                    if dwell_zone is not None:
                        truck.dwell_zone = dwell_zone
                        truck.dwell_deadline = at + timedelta(seconds=DWELL_S)
                    else:
                        truck.dwell_zone = None
                        truck.dwell_deadline = None
                    self.emit_task_update(task)
                    paras = {"mode": mode, "alarm": False}
                    outcome = self._run_command(truck, "ActuatorAction", paras, now)
                    commands.append(self.command_result("ActuatorAction", paras, outcome))
            return {
                "accepted": True,
                "truck_id": truck_id,
                "zones": list(truck.zones),
                "task_status": task.status if task is not None else None,
                "commands": commands,
            }

    # ---------- 心跳与镜头 ----------

    def heartbeat(self, truck_id: str, payload: dict[str, Any], ts: datetime | None = None) -> dict[str, Any]:
        with self.lock:
            now = self.clock.now()
            truck = self.trucks[truck_id]
            truck.tablet.online = True
            truck.tablet.last_heartbeat_at = now
            truck.tablet.scenario = payload.get("scenario")
            truck.tablet.frame_source = payload.get("frame_source")
            truck.tablet.scene_mode = payload.get("scene_mode")
            truck.tablet.camera_facing = payload.get("camera_facing")
            return {
                "server_time": format_iso(now),
                "truck_id": truck_id,
                "task": truck.task.to_dict() if truck.task is not None else None,
            }

    def camera_link(self, truck_id: str, cab_frame_id: str, road_frame_id: str, captured_at: datetime) -> dict[str, Any]:
        with self.lock:
            response = {
                "status": "ACCEPTED",
                "truck_id": truck_id,
                "cab_frame_id": cab_frame_id,
                "road_frame_id": road_frame_id,
                "captured_at": format_iso(captured_at),
            }
            self.trucks[truck_id].camera_link = {
                key: value for key, value in response.items() if key != "status"
            }
            self.emit_camera_link(dict(self.trucks[truck_id].camera_link))
            return response

    # ---------- 遥测与车队 ----------

    def _check_tablet(self, now: datetime) -> None:
        for truck in self.trucks.values():
            if truck.tablet.online and truck.tablet.last_heartbeat_at is not None:
                if (now - truck.tablet.last_heartbeat_at).total_seconds() > TABLET_TIMEOUT_S:
                    truck.tablet.online = False

    def _program_motion_locked(self, truck_id: str) -> dict[str, Any] | None:
        truck = self.trucks[truck_id]
        task = truck.task
        if task is None:
            return None
        program = self._programs.get(task.task_id)
        if program is None or program.target is None:
            return None
        left, right = _wheel_outputs(*program.target)
        route: dict[str, Any] | None = None
        if program.route is not None:
            target = program.route.points[min(program.waypoint_index, len(program.route.points) - 1)]
            route = {
                "task_id": task.task_id,
                "goal": program.route_goal,
                "phase": program.route_phase,
                "waypoint_index": program.waypoint_index,
                "waypoint_count": len(program.route.points),
                "remaining_m": sum(
                    ((program.route.points[i + 1].x - program.route.points[i].x) ** 2
                     + (program.route.points[i + 1].z - program.route.points[i].z) ** 2) ** 0.5
                    for i in range(max(0, program.waypoint_index - 1), len(program.route.points) - 1)
                ),
                "pose": {
                    "x": program.pose.x,
                    "z": program.pose.z,
                    "heading": program.pose.heading,
                },
                "target": {"x": target.x, "z": target.z},
                "arrived": program.arrived,
                "stop_index": program.stop_index,
                "stop_count": len(program.stops),
                "speed_limit_pct": speed_limit_pct_at(program.pose),
            }
        return {
            "left": left,
            "right": right,
            "armed": True,
            "safetyHold": False,
            "route": route,
        }

    def truck_snapshot(self, truck_id: str, snapshot: Any) -> dict[str, Any]:
        truck = self.trucks[truck_id]
        if snapshot.age_ms is not None:
            age_ms = snapshot.age_ms
        elif snapshot.reported_at is not None:
            age_ms = max(0, int((snapshot.observed_at - snapshot.reported_at).total_seconds() * 1000))
        else:
            age_ms = 0
        tablet = truck.tablet
        return {
            "truck_id": truck.truck_id,
            "kind": truck.kind,
            "device_id": self.backend.device_id_for(truck_id),
            "online": snapshot.online,
            "telemetry": snapshot.values,
            "program_motion": self._program_motion_locked(truck_id),
            "telemetry_source": {
                "kind": snapshot.source,
                "observed_at": format_iso(snapshot.observed_at),
                "reported_at": (
                    format_iso(snapshot.reported_at) if snapshot.reported_at is not None else None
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
                "scene_mode": tablet.scene_mode,
                "camera_facing": tablet.camera_facing,
            },
            "task": truck.task.to_dict() if truck.task is not None else None,
            "last_alert": truck.last_alert,
        }

    def subscribe(self):
        with self.lock:
            now = self.clock.now()
            self._check_tablet(now)
            data = self.safe_fleet_locked(now)
            return self.hub.subscribe(data, now)

    def fleet_snapshot(self) -> dict[str, Any]:
        if self.mode == "live":
            self.poll_shadow(allow_failure=False)
        with self.lock:
            now = self.clock.now()
            self._check_tablet(now)
            trucks = []
            for truck_id in KNOWN_TRUCKS:
                if self.mode != "live" or truck_id != "DEMO-01":
                    self.backend.refresh(truck_id, now)
                snapshot = self.backend.read_telemetry(truck_id, now)
                trucks.append(self.truck_snapshot(truck_id, snapshot))
            return {"server_time": format_iso(now), "mode": self.mode, "trucks": trucks}

    def safe_fleet_locked(self, now: datetime) -> dict[str, Any]:
        """上游失败时沿用缓存，不抛错（WebSocket 广播与 hello 使用）。"""
        trucks = []
        for truck_id in KNOWN_TRUCKS:
            try:
                snapshot = self.backend.read_telemetry(truck_id, now)
            except Exception:  # noqa: BLE001
                snapshot = None
            if snapshot is not None:
                trucks.append(self.truck_snapshot(truck_id, snapshot))
        return {"mode": self.mode, "trucks": trucks}

    def broadcast_fleet(self) -> None:
        with self.lock:
            now = self.clock.now()
            self._check_tablet(now)
            data = self.safe_fleet_locked(now)
            self.hub.publish("fleet.update", {"trucks": data["trucks"]}, now)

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

    # ---------- 后台循环 ----------

    def _record_sample(self, truck_id: str, snapshot, ts: datetime) -> None:
        last = self._last_sample_at[truck_id]
        if last is not None and (ts - last).total_seconds() < 1.0:
            return
        self._last_sample_at[truck_id] = ts
        buffer = self._history[truck_id]
        buffer.append(TelemetrySample(ts, snapshot.reported_at, snapshot.source, dict(snapshot.values)))
        del buffer[:-600]

    def poll_shadow(self, *, allow_failure: bool = True) -> None:
        if self.mode != "live":
            return
        snapshot = self.backend.refresh("DEMO-01", self.clock.now(), allow_failure=allow_failure)
        if snapshot is not None:
            with self.lock:
                self._record_sample("DEMO-01", snapshot, snapshot.observed_at)

    def _sample_telemetry(self, now: datetime) -> None:
        for truck_id in KNOWN_TRUCKS:
            if self.mode == "live" and truck_id == "DEMO-01":
                continue
            try:
                snapshot = self.backend.read_telemetry(truck_id, now)
            except Exception:  # noqa: BLE001
                continue
            self._record_sample(truck_id, snapshot, now)

    def _advance_tasks(self, now: datetime) -> None:
        for truck_id in KNOWN_TRUCKS:
            truck = self.trucks[truck_id]
            task = truck.task
            if task is None:
                continue
            if task.task_type == "INSPECT" and task.status == "HAULING" and task.inspect_deadline is not None:
                if now >= task.inspect_deadline:
                    deadline = task.inspect_deadline
                    self._append_status(task, "COMPLETED", "inspect done", deadline)
                    task.inspect_deadline = None
                    task.inspect_remaining_s = None
                    self.emit_task_update(task)
            if truck.dwell_deadline is not None:
                self._settle_dwell(truck, now, truck.dwell_deadline)

    def _sim_auto(self, now: datetime) -> None:
        if self.mode != "mock":
            return
        truck = self.trucks["SIM-02"]
        task = truck.task
        if task is None:
            self._dispatch_locked("SIM-02", "HAUL", None, event="auto dispatch", now=now)
            return
        if task.status == "SAFETY_HOLD":
            return
        for status, wait, next_status, event, mode in SIM_STAGES:
            if task.status == status:
                due = task.updated_at + timedelta(seconds=wait)
                if now >= due:
                    self._append_status(task, next_status, event, due)
                    truck.dwell_zone = None
                    truck.dwell_deadline = None
                    self.emit_task_update(task)
                    self._run_command(truck, "ActuatorAction", {"mode": mode, "alarm": False}, due)
                return
        if task.status in ("COMPLETED", "IDLE"):
            due = task.updated_at + timedelta(seconds=SIM_RESET_DELAY_S)
            if now >= due:
                try:
                    self._dispatch_locked("SIM-02", "HAUL", None, event="auto dispatch", now=due)
                except ApiError:
                    pass

    def tick(self) -> None:
        with self.lock:
            now = self.clock.now()
            self._check_tablet(now)
            try:
                self.backend.poll(now)
            except Exception:  # noqa: BLE001
                pass
            self._sample_telemetry(now)
            self._advance_live_programs(now)
            self._advance_tasks(now)
            self._sim_auto(now)
