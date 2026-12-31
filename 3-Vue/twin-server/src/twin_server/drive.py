from __future__ import annotations

import json
from contextlib import ExitStack
from dataclasses import dataclass
from datetime import datetime, timezone
from hmac import compare_digest
from pathlib import Path
from threading import Lock
from time import monotonic
from typing import Any
from uuid import UUID, uuid4

from .config import DriveConfig, DriveOperator
from .errors import ApiError, require_command_confirmation, validation_error
from .live import LiveBackend

TRUCK_ID = "DEMO-01"
COMMAND_WINDOW_MS = 1500
RECENT_RECEIPT_SECONDS = 0.7
OBSERVER_RECEIPT_SECONDS = 1.25
FAST_RECEIPT_SECONDS = 3.0
UINT32 = (1 << 32) - 1


@dataclass(frozen=True)
class Lease:
    operator: tuple[str, str]
    role: str
    lease_id: str
    epoch: str
    generation: int
    request_id: str | None = None
    fast_commands: bool = False


@dataclass(frozen=True)
class Handoff:
    request_id: str
    local_operator: tuple[str, str]
    dispatcher: tuple[str, str]
    deadline: float


class DriveController:
    def __init__(self, config: DriveConfig, backend: LiveBackend):
        self.config = config
        self.backend = backend
        self.transition_lock = Lock()
        self.poll_lock = Lock()
        self.motion_lock = Lock()
        self.reserved_seq = 0
        self.revision = 0
        self.state_lock = Lock()
        self.audit_lock = Lock()
        self.interruption = 0
        self.lease: Lease | None = None
        self.pending: Handoff | None = None
        self.last_decision: tuple[str, str, tuple[str, str]] | None = None
        self.stop_pending = False
        self.stop_lock = Lock()
        self.last_readback: tuple[float, dict[str, Any]] | None = None
        self.received_at = 0.0
        self.last_dispatcher_holder: tuple[str, str] | None = None

    def authenticate(self, truck_id: str, authorization: str, *, secure: bool) -> DriveOperator:
        if truck_id != TRUCK_ID:
            raise ApiError("NOT_FOUND")
        if not secure:
            raise ApiError("FORBIDDEN", "实车接管需要 HTTPS")
        scheme, _, token = authorization.partition(" ")
        if scheme.lower() == "bearer" and token.isascii() and len(token) <= 256:
            for operator in self.config.operators:
                if compare_digest(token, operator.token):
                    return operator
        raise ApiError("UNAUTHORIZED", "缺少有效的驾控登录凭据")

    def audit(self, operator: DriveOperator, action: str, fields: dict[str, Any]) -> None:
        entry = {
            "at": datetime.now(timezone.utc).isoformat(),
            "truck_id": TRUCK_ID,
            "operator": operator.name,
            "role": operator.role,
            "action": action,
            **fields,
        }
        with self.audit_lock, Path(self.config.audit_file).open("a", encoding="utf-8") as file:
            file.write(json.dumps(entry, ensure_ascii=False) + "\n")

    def query(self) -> dict[str, Any]:
        return self.exchange({"action": "status"})

    def exchange(self, paras: dict[str, Any], revision: int | None = None) -> dict[str, Any]:
        with self.state_lock:
            if revision is None:
                revision = self.revision
            self.check_revision(revision)
        started = monotonic()
        outcome = self.backend.send_command(TRUCK_ID, "DriveControl", paras, datetime.now(timezone.utc))
        with self.state_lock:
            self.check_revision(revision)
        require_command_confirmation(outcome, TRUCK_ID, "DriveControl")
        reply = outcome.response_paras or {}
        if (
            reply.get("action") != paras["action"]
            or not isinstance(reply.get("boot_epoch"), str)
            or not reply["boot_epoch"].isdigit()
            or not 0 < int(reply["boot_epoch"]) <= UINT32
            or any(type(reply.get(key)) is not int or not 0 <= reply[key] <= UINT32
                   for key in ("uptime_ms", "last_seq", "generation"))
            or reply.get("owner") not in ("none", "local", "dispatcher")
            or not isinstance(reply.get("lease_id"), str)
            or (reply["owner"] == "none") != (reply["lease_id"] == "")
            or any(type(reply.get(key)) is not bool for key in ("MotorArmed", "SafetyHold"))
            or any(type(reply.get(key)) is not int or not -100 <= reply[key] <= 100
                   for key in ("left", "right"))
            or (paras["action"] != "status" and
                (reply["last_seq"] != paras["seq"] or reply["boot_epoch"] != paras["boot_epoch"]))
        ):
            raise ApiError("IOTDA_ERROR", "车端控制权回执不匹配")
        with self.state_lock:
            self.check_revision(revision)
            if self.last_readback is None or started >= self.last_readback[0]:
                self.last_readback = (started, reply)
                self.received_at = monotonic()
        return reply

    def check_revision(self, revision: int) -> None:
        if revision != self.revision:
            raise ApiError("CONFLICT", "该车的控制操作正在处理")

    def recent_readback(self, *, observing: bool = False) -> dict[str, Any] | None:
        with self.state_lock:
            if self.last_readback is None:
                return None
            started, reply = self.last_readback
            # A second panel can display the holder's latest stationary receipt.
            # Commands always use the stricter age limit for the device deadline.
            stationary = reply["left"] == reply["right"] == 0
            age_limit = OBSERVER_RECEIPT_SECONDS if observing and self.lease and stationary else RECENT_RECEIPT_SECONDS
            return reply if monotonic() - started < age_limit else None

    def send(self, reply: dict[str, Any], action: str, **fields: Any) -> dict[str, Any]:
        if reply["last_seq"] >= UINT32:
            raise ApiError("CONFLICT", "车端控制序号已用尽")
        return self.exchange({
            "action": action,
            "boot_epoch": reply["boot_epoch"],
            "generation": reply["generation"],
            "seq": reply["last_seq"] + 1,
            "valid_until_ms": (reply["uptime_ms"] + COMMAND_WINDOW_MS) & UINT32,
            **fields,
        })

    def wait_for_locked_readback(self, expected: dict[str, Any]) -> datetime:
        if expected["MotorArmed"] or expected["left"] or expected["right"]:
            raise ApiError("CONFLICT", "车端尚未确认停车锁定")

        # DriveControl returns the board's complete state in the command
        # receipt. That receipt is the synchronous vehicle confirmation. The
        # shadow is still sampled below for observability, but its report can
        # legitimately lag the command by more than one polling interval.
        # Requiring a fresh shadow here turned a valid receipt into a timeout.
        try:
            values, reported_at, _ = self.backend.fetch_drive_shadow()
            if (
                reported_at is not None
                and -1 <= (datetime.now(timezone.utc) - reported_at).total_seconds() <= 2.5
                and str(values.get("DriveBootEpoch")) == expected["boot_epoch"]
                and values.get("DriveGeneration") == expected["generation"]
                and values.get("DriveSeq") == expected["last_seq"]
                and values.get("DriveOwner") == expected["owner"]
                and values.get("DriveLeaseId", "") == expected["lease_id"]
                and values.get("MotorArmed") is False
                and values.get("SafetyHold") is expected["SafetyHold"]
                and type(values.get("SpeedPct")) is int and values["SpeedPct"] == 0
            ):
                return reported_at
        except ApiError:
            pass
        return datetime.now(timezone.utc)

    def park(self) -> dict[str, Any]:
        now = datetime.now(timezone.utc)
        outcome = self.backend.send_command(TRUCK_ID, "CarEnable", {"armed": False}, now)
        require_command_confirmation(outcome, TRUCK_ID, "CarEnable")
        reply = self.query()
        if reply["owner"] != "none":
            raise ApiError("CONFLICT", "车端仍存在控制权")
        self.wait_for_locked_readback(reply)
        return reply

    def interrupt(self, operator: DriveOperator, reason: str) -> dict[str, Any]:
        # This path can stop a vehicle even if a motion request is awaiting its IoTDA receipt.
        with self.state_lock:
            self.interruption += 1
            self.revision += 1
            self.lease = self.pending = None
            self.last_readback = None
            self.stop_pending = True
            interruption = self.interruption
        with self.stop_lock:
            try:
                reply = self.park()
            except ApiError as error:
                self.audit(operator, reason, {"result": "parking_unconfirmed", "error": error.code})
                raise
            self.audit(operator, reason, {"result": "parked", "boot_epoch": reply["boot_epoch"],
                                         "generation": reply["generation"]})
            with self.state_lock:
                if interruption == self.interruption:
                    self.stop_pending = False
        return self.view(operator, reply)

    def current_lease(self, reply: dict[str, Any]) -> Lease | None:
        current = self.lease
        if current and (
            current.lease_id != reply["lease_id"] or current.epoch != reply["boot_epoch"]
            or current.generation != reply["generation"] or current.role != reply["owner"]
        ):
            self.lease = self.pending = None
            return None
        return current

    def view(self, operator: DriveOperator, reply: dict[str, Any], revision: int | None = None) -> dict[str, Any]:
        with self.state_lock:
            if revision is not None:
                self.check_revision(revision)
            current = self.current_lease(reply)
            pending = self.pending
            if pending and monotonic() >= pending.deadline:
                pending = self.pending = None
            allowed = current is not None and current.operator == operator.holder and not self.stop_pending
            can_confirm = pending is not None and pending.local_operator == operator.holder
            visible_request = pending and (can_confirm or pending.dispatcher == operator.holder)
            renew_after_ms = 1250 if reply.get("lease_ms") == 5000 else 250
            return {
                "operator": operator.name,
                "role": operator.role,
                "owner": reply["owner"],
                "lease_id": current.lease_id if allowed else None,
                "renew_after_ms": renew_after_ms if allowed else None,
                "request_id": pending.request_id if visible_request else None,
                "requester": pending.dispatcher[0] if visible_request else None,
                "can_confirm": can_confirm,
                "MotorArmed": reply["MotorArmed"],
                "SafetyHold": reply["SafetyHold"],
                "left": reply["left"],
                "right": reply["right"],
                "status": "parking_unconfirmed" if self.stop_pending else ("requested" if pending else reply["owner"]),
            }

    def read(self, operator: DriveOperator) -> dict[str, Any]:
        if not self.poll_lock.acquire(blocking=False):
            raise ApiError("CONFLICT", "该车的控制操作正在处理")
        try:
            with self.state_lock:
                if self.transition_lock.locked() or self.motion_lock.locked():
                    raise ApiError("CONFLICT", "该车的控制操作正在处理")
                revision = self.revision
            reply = self.recent_readback(observing=True) or self.exchange({"action": "status"}, revision)
            self.reconcile_stop_pending(reply)
            return self.view(operator, reply, revision)
        finally:
            self.poll_lock.release()

    def reconcile_stop_pending(self, reply: dict[str, Any]) -> None:
        """Clear a stale stop gate after a fresh safe vehicle receipt.

        A transient IoTDA timeout deliberately blocks all new control actions.
        Once a later status command returns the vehicle's parked, unowned state,
        that receipt is sufficient to reopen the handoff path. Without this
        reconciliation, the service stayed in ``parking_unconfirmed`` until a
        full process restart even though the vehicle had recovered.
        """
        if reply["owner"] != "none" or reply["MotorArmed"] or reply["SafetyHold"]:
            return
        if reply["left"] != 0 or reply["right"] != 0:
            return
        with self.state_lock:
            if not self.stop_pending:
                return
            self.stop_pending = False
            self.last_readback = (monotonic(), reply)
            self.received_at = monotonic()

    def check_interruption(self, starting: int) -> None:
        if self.interruption != starting or self.stop_pending:
            raise ApiError("CONFLICT", "停车或控制权收回已取消当前操作")

    def grant(self, holder: tuple[str, str], role: str, reply: dict[str, Any], starting: int,
              request_id: str | None = None) -> dict[str, Any]:
        if reply["SafetyHold"]:
            raise ApiError("CONFLICT", "车辆仍处于安全联锁")
        if reply["owner"] != "none":
            raise ApiError("CONFLICT", "该车已有控制权，先停车交还")
        self.wait_for_locked_readback(reply)
        parked = reply
        reply = self.query()
        same_stop = all(reply[key] == parked[key] for key in ("boot_epoch", "generation", "last_seq"))
        if not same_stop or reply["owner"] != "none" or reply["MotorArmed"] or reply["SafetyHold"]:
            raise ApiError("CONFLICT", "停车状态已变化")
        identifier = str(uuid4())
        with self.state_lock:
            self.check_interruption(starting)
        accepted = self.send(reply, "grant", lease_id=identifier, owner=role)
        if accepted["lease_id"] != identifier or accepted["owner"] != role or accepted["MotorArmed"]:
            raise ApiError("IOTDA_ERROR", "车端授权回执不匹配")
        self.wait_for_locked_readback(accepted)
        with self.state_lock:
            self.check_interruption(starting)
            self.reserved_seq = 0
            self.lease = Lease(holder, role, identifier, accepted["boot_epoch"], accepted["generation"],
                               request_id, fast_commands=accepted.get("lease_ms") == 5000)
            self.pending = None
        return accepted

    def release(self, lease: Lease, reply: dict[str, Any]) -> dict[str, Any]:
        if (reply["lease_id"], reply["boot_epoch"], reply["generation"]) == (
            lease.lease_id, lease.epoch, lease.generation
        ):
            try:
                reply = self.send(reply, "revoke")
            except ApiError as error:
                if error.code != "VEHICLE_REJECTED":
                    raise
                reply = self.query()
        if reply["owner"] != "none" or reply["boot_epoch"] != lease.epoch or reply["generation"] <= lease.generation:
            raise ApiError("CONFLICT", "车端尚未确认交还控制权")
        self.wait_for_locked_readback(reply)
        return reply

    def execute(self, operator: DriveOperator, body: dict[str, Any]) -> dict[str, Any]:
        action = validate_action(body)
        if action == "stop":
            return self.interrupt(operator, action)
        if action == "reclaim_local":
            if operator.role != "local":
                raise ApiError("FORBIDDEN", "只有现场驾驶员可以收回控制权")
            return self.interrupt(operator, action)
        # A request may wait for a renewal of the same lease. A departing panel
        # must be able to withdraw even while approval is in progress.
        with self.state_lock:
            starting = self.interruption
            original_lease = self.lease
            fast = action in ("motion", "renew") and original_lease is not None and original_lease.fast_commands
        # Only a short pulse may pass a background renewal or an observer.
        # All handoffs and legacy writes still exclude both lanes.
        with ExitStack() as locks:
            if not (fast and action == "motion"):
                wait_seconds = {"request": 1.25, "cancel_request": -1}.get(action, 0)
                if not self.transition_lock.acquire(timeout=wait_seconds):
                    raise ApiError("CONFLICT", "该车的控制操作正在处理")
                locks.callback(self.transition_lock.release)
            if not (fast and action == "renew"):
                if not self.motion_lock.acquire(blocking=False):
                    raise ApiError("CONFLICT", "该车的控制操作正在处理")
                locks.callback(self.motion_lock.release)
            if not fast:
                if not self.poll_lock.acquire(timeout=0 if action == "motion" else 0.8):
                    raise ApiError("CONFLICT", "该车的控制操作正在处理")
                self.poll_lock.release()
            with self.state_lock:
                self.check_interruption(starting)
                if action == "request" and self.lease is not original_lease:
                    raise ApiError("CONFLICT", "现场驾驶权已变化，请重新申请")
                revision = self.revision
            return self.run_action(operator, action, body, starting, fast, revision)

    def run_action(self, operator: DriveOperator, action: str, body: dict[str, Any],
                   starting: int, fast: bool, revision: int) -> dict[str, Any]:
        try:
            self.audit(operator, action, {"result": "requested", **{k: v for k, v in body.items() if k != "action"}})
            if fast:
                with self.state_lock:
                    self.check_interruption(starting)
                    self.check_revision(revision)
                    if action == "renew" and self.motion_lock.locked():
                        raise ApiError("CONFLICT", "该车的控制操作正在处理")
                    command = self.lease_command(operator, action, body)
                    self.revision += 1
                    revision = self.revision
                reply = self.exchange(command, revision)
            else:
                reply = self.apply(operator, action, body, starting)
            with self.state_lock:
                self.check_interruption(starting)
                self.check_revision(revision)
            self.audit(operator, action, {"result": "confirmed", "owner": reply["owner"],
                                          "boot_epoch": reply["boot_epoch"], "seq": reply["last_seq"],
                                          "generation": reply["generation"], "lease_id": reply["lease_id"],
                                          "MotorArmed": reply["MotorArmed"], "SafetyHold": reply["SafetyHold"],
                                          "left": reply["left"], "right": reply["right"]})
            return self.view(operator, reply, revision)
        except ApiError as error:
            if error.status_code >= 500 or error.code == "VEHICLE_REJECTED":
                with self.state_lock:
                    self.check_revision(revision)
                    self.last_readback = None
                    if error.status_code >= 500:
                        self.lease = self.pending = None
                        self.stop_pending = True
            self.audit(operator, action, {"result": "failed", "error": error.code})
            raise

    def execute_programmatic(self, action: str, **fields: Any) -> dict[str, Any]:
        """Run a scheduled action through the active dispatcher lease.

        Programmatic dispatch is deliberately tied to the lease already held by
        the dispatcher panel. It cannot create a second lease or act on behalf
        of a local driver, so changing from the drive tab to the dispatch tab
        does not transfer control to an untracked background operator.
        """
        with self.state_lock:
            lease = self.lease
            if lease is None or lease.role != "dispatcher":
                raise ApiError("CONFLICT", "请先取得大屏远程控制权")
            self.last_dispatcher_holder = lease.operator
            operator = DriveOperator(
                name=lease.operator[0],
                role=lease.role,
                token="programmatic",
                panel=lease.operator[1],
            )
            body = {"action": action, **fields}
            if action not in ("stop", "reclaim_local"):
                body["lease_id"] = lease.lease_id
        return self.execute(operator, body)

    def resume_programmatic(self) -> dict[str, Any]:
        """Restore the dispatcher lease after a program safety hold.

        A program may have parked and revoked its lease while entering
        ``SAFETY_HOLD``. The dispatcher that started it is remembered so the
        explicit safety-release action can safely reacquire the same role.
        """
        with self.state_lock:
            holder = self.last_dispatcher_holder
            current = self.lease
        if holder is None:
            raise ApiError("CONFLICT", "没有可恢复的调度控制权")

        reply = self.query()
        if reply["SafetyHold"]:
            safety = next((item for item in self.config.operators if item.role == "safety"), None)
            if safety is None:
                raise ApiError("CONFLICT", "未配置安全员，无法解除车辆安全联锁")
            safety_operator = DriveOperator(safety.name, safety.role, "programmatic", panel="service")
            self.execute(safety_operator, {"action": "clear_hold"})
            reply = self.query()

        if current is not None and reply["owner"] == "dispatcher":
            return reply
        if reply["owner"] != "none":
            raise ApiError("CONFLICT", "车辆仍由其他操作员控制")
        if reply["MotorArmed"] or reply["left"] or reply["right"]:
            reply = self.park()
        return self.grant(holder, "dispatcher", reply, self.interruption)

    def programmatic_status(self) -> dict[str, Any]:
        """Read the vehicle state while requiring an active dispatcher lease."""
        with self.state_lock:
            lease = self.lease
            if lease is None or lease.role != "dispatcher":
                raise ApiError("CONFLICT", "请先取得大屏远程控制权")
            operator = DriveOperator(
                name=lease.operator[0],
                role=lease.role,
                token="programmatic",
                panel=lease.operator[1],
            )
        return self.read(operator)

    def lease_command(self, operator: DriveOperator, action: str, body: dict[str, Any]) -> dict[str, Any]:
        # Called under state_lock. Reserve before I/O so an overtaking pulse
        # always has a higher sequence than the in-flight renewal.
        lease = self.lease
        if not lease or lease.operator != operator.holder or lease.lease_id != body["lease_id"]:
            raise ApiError("FORBIDDEN", "当前操作员没有该车控制权")
        now = monotonic()
        if not self.last_readback or now - self.last_readback[0] >= FAST_RECEIPT_SECONDS:
            raise ApiError("CONFLICT", "车端回执超时，已取消本次操作")
        reply = self.last_readback[1]
        if reply.get("lease_ms") != 5000 or self.current_lease(reply) is None or reply["SafetyHold"]:
            raise ApiError("CONFLICT", "车端驾驶状态已变化")
        if action == "motion" and not reply["MotorArmed"]:
            raise ApiError("CONFLICT", "动力已锁定")
        sequence = max(reply["last_seq"], self.reserved_seq) + 1
        if sequence > UINT32:
            raise ApiError("CONFLICT", "车端控制序号已用尽")
        self.reserved_seq = sequence
        # Only advance by time elapsed *after* receiving the board clock.
        # Network time is never added to the 1500 ms command window.
        elapsed_ms = int((now - self.received_at) * 1000)
        return {
            **body, "boot_epoch": lease.epoch, "generation": lease.generation, "seq": sequence,
            "valid_until_ms": (reply["uptime_ms"] + elapsed_ms + COMMAND_WINDOW_MS) & UINT32,
        }

    def apply(self, operator: DriveOperator, action: str, body: dict[str, Any], starting: int) -> dict[str, Any]:
        with self.state_lock:
            self.check_interruption(starting)
            if action == "cancel_request":
                if operator.role != "dispatcher":
                    raise ApiError("FORBIDDEN", "只有调度员可以撤回接管请求")
                pending = self.pending
                lease = self.lease
                target = (body["request_id"], operator.holder)
                if pending and (pending.request_id, pending.dispatcher) == target:
                    self.pending = None
                elif not lease or (lease.request_id, lease.operator) != target:
                    raise ApiError("CONFLICT", "接管申请已结束或属于其他窗口")
        recent = self.recent_readback() if action in ("arm", "motion", "renew", "release") else None
        reply = recent or self.query()
        with self.state_lock:
            self.check_interruption(starting)
            lease = self.lease if action == "release" else self.current_lease(reply)
            pending = self.pending
            if pending and monotonic() >= pending.deadline:
                pending = self.pending = None

            if action == "request":
                if operator.role != "dispatcher":
                    raise ApiError("FORBIDDEN", "只有调度员可以请求接管")
                if pending and (pending.request_id, pending.dispatcher) == (body["request_id"], operator.holder):
                    return reply
                if not lease or lease.role != "local" or pending:
                    raise ApiError("CONFLICT", "该车没有可交接的现场控制权，或已有请求")
                self.pending = Handoff(body["request_id"], lease.operator, operator.holder, monotonic() + 30)
                return reply

            if action in ("approve", "reject"):
                if operator.role != "local":
                    raise ApiError("FORBIDDEN", "只有现场驾驶员可以批准或拒绝请求")
                decision = (body["request_id"], action, operator.holder)
                if self.last_decision == decision:
                    return reply
                if not (pending and pending.request_id == body["request_id"] and pending.local_operator == operator.holder):
                    raise ApiError("CONFLICT", "接管请求已失效或属于其他驾驶员")
                if action == "reject":
                    self.pending = None
                    self.last_decision = decision
                    return reply

        if action == "cancel_request":
            # Approval may have won the race. Leave any local driver's lease intact.
            if lease and lease.request_id == body["request_id"] and lease.operator == operator.holder:
                return self.release(lease, reply)
            return reply

        if action in ("claim_local", "claim_dispatcher"):
            expected_role = "local" if action == "claim_local" else "dispatcher"
            if operator.role != expected_role:
                message = "只有现场驾驶员可以请领现场控制权" if expected_role == "local" else "只有调度员可以取得远程控制权"
                raise ApiError("FORBIDDEN", message)
            return self.grant(operator.holder, operator.role, reply, starting)

        if action == "approve" and pending:
            with self.state_lock:
                self.check_interruption(starting)
            parked = self.send(reply, "revoke")
            granted = self.grant(pending.dispatcher, "dispatcher", parked, starting, pending.request_id)
            with self.state_lock:
                self.last_decision = decision
            return granted

        if action == "clear_hold":
            if operator.role != "safety":
                raise ApiError("FORBIDDEN", "只有安全员可以解除联锁")
            return self.send(reply, "clear_hold")

        if not lease or lease.operator != operator.holder or lease.lease_id != body.get("lease_id"):
            raise ApiError("FORBIDDEN", "当前操作员没有该车控制权")
        with self.state_lock:
            self.check_interruption(starting)
        if action == "release":
            return self.release(lease, reply)
        if action == "motion":
            fields = {
                "lease_id": lease.lease_id,
                "throttle": body["throttle"],
                "steer": body["steer"],
            }
            if "duration_ms" in body:
                fields["duration_ms"] = body["duration_ms"]
            return self.send(reply, action, **fields)
        return self.send(reply, action, lease_id=lease.lease_id)


def validate_action(body: dict[str, Any]) -> str:
    action = body.get("action")
    if not isinstance(action, str):
        raise validation_error("action", "缺少驾控动作")
    expected = {"action"}
    if action in ("request", "cancel_request", "approve", "reject"):
        expected.add("request_id")
    elif action in ("arm", "renew", "release", "motion"):
        expected.add("lease_id")
        if action == "motion":
            expected.update(("throttle", "steer"))
    elif action not in ("claim_local", "claim_dispatcher", "stop", "reclaim_local", "clear_hold"):
        raise validation_error("action", "未知驾控动作")
    allowed = expected | ({"duration_ms"} if action == "motion" else set())
    if not set(body) <= allowed or not expected <= set(body):
        raise validation_error(None, "驾控动作参数缺失或多余")
    for key in ("request_id", "lease_id"):
        if key not in expected:
            continue
        value = body[key]
        try:
            if not isinstance(value, str) or len(value) != 36 or str(UUID(value)) != value:
                raise ValueError
        except ValueError:
            raise validation_error(key, "必须为小写 UUID") from None
    if action == "motion":
        for key, low, high in (("throttle", -100, 100), ("steer", -100, 100)):
            if type(body[key]) is not int or not low <= body[key] <= high:
                raise validation_error(key, f"取值须为 {low} 至 {high} 的整数")
        if "duration_ms" in body and (type(body["duration_ms"]) is not int or not 100 <= body["duration_ms"] <= 500):
            raise validation_error("duration_ms", "取值须为 100 至 500 的整数")
    return action
