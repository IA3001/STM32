#!/usr/bin/env python3
"""Local orchestration backend for the unified development dashboard.

The server binds to loopback only. It exposes a small interface for reading
module status, starting and stopping local services, and reading their logs.
Module-specific commands stay behind the service registry so the browser does
not need to know PowerShell, uv, Gradle, or device details.
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass, field
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import signal
import socket
import subprocess
import tempfile
import threading
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from time import time
import tomllib
from typing import Any
from urllib.parse import urlparse


ROOT = Path(__file__).resolve().parents[1]
CAN_ROOT = ROOT / "1-STM32" / "can-simulator"
LOG_ROOT = ROOT / "1-STM32" / "artifacts" / "dashboard"
MAX_BODY_BYTES = 4096


def _command(name: str) -> str:
    return shutil.which(name) or name


def _powershell_script(path: Path, *arguments: str) -> list[str]:
    return [
        _command("powershell.exe"),
        "-NoLogo",
        "-NoProfile",
        "-ExecutionPolicy",
        "Bypass",
        "-File",
        str(path),
        *arguments,
    ]


def _stm32_flash_build_dir(stm32_root: Path) -> Path:
    """Select the dashboard's default STM32 image directory.

    The bench image is preferred because it includes the CAN ACK behavior used
    by the real-device dashboard flow.  A normal build remains a valid fallback
    for boards that do not use the bench adapter.
    """
    for directory_name in ("build-bench", "build"):
        directory = stm32_root / directory_name
        if (directory / "mining_truck.hex").is_file():
            return directory
    return stm32_root / "build-bench"


def _stm32_flash_command(stm32_root: Path, *, what_if: bool) -> tuple[str, ...]:
    arguments = ("-BuildDir", str(_stm32_flash_build_dir(stm32_root)))
    probe_serial = os.environ.get("STM32_PROBE_SERIAL", "").strip()
    if probe_serial:
        if not re.fullmatch(r"[A-Za-z0-9_-]+", probe_serial):
            raise ValueError("STM32_PROBE_SERIAL 只能包含字母、数字、下划线和短横线。")
        arguments += ("-ProbeSerial", probe_serial)
    if what_if:
        arguments += ("-WhatIf",)
    return tuple(_powershell_script(stm32_root / "flash.ps1", *arguments))


def _stm32_flash_status(active_action: str | None, result: dict[str, Any]) -> str | None:
    if active_action == "flash":
        return "burning"
    if active_action == "flash-whatif":
        return "prechecking"
    if result.get("action") == "flash-whatif":
        return "precheck-passed" if result.get("exit_code") == 0 else "precheck-failed"
    if result.get("action") == "flash":
        return "success" if result.get("exit_code") == 0 else "failed"
    return None


def _can_start_arguments(config_path: Path) -> tuple[str, ...]:
    try:
        with config_path.open("rb") as stream:
            config = tomllib.load(stream)
    except FileNotFoundError:
        return ()
    except (OSError, ValueError) as error:
        raise ValueError(f"无法读取 CAN 台架配置 {config_path}：{error}") from error

    mode = config.get("mode", "virtual")
    if mode == "virtual":
        return ()
    if mode != "hardware":
        raise ValueError("CAN 台架配置 mode 必须是 virtual 或 hardware。")

    dll = config.get("dll", "") or os.environ.get("CAN_CONTROL_DLL", "")
    if not isinstance(dll, str) or not dll.strip():
        raise ValueError("真机模式需要在 CAN 台架配置中填写 dll，或设置 CAN_CONTROL_DLL。")
    dll_path = config_path.parent / dll
    if not dll_path.is_file():
        raise ValueError(f"找不到 CAN 驱动文件：{dll_path}")

    verify_port = config.get("verify_port", "")
    if not isinstance(verify_port, str) or (
        verify_port and verify_port.lower() != "auto"
        and not re.fullmatch(r"COM[0-9]+", verify_port, re.I)
    ):
        raise ValueError("CAN 串口回读端口必须是 auto 或 COM 加数字。")

    arguments = ("-Hardware", "-Dll", str(dll_path.resolve()))
    if verify_port:
        arguments += ("-VerifyPort", verify_port.upper())
    return arguments


def _twin_mode(config_path: Path) -> str:
    try:
        with config_path.open("rb") as stream:
            config = tomllib.load(stream)
    except (FileNotFoundError, OSError, ValueError):
        return "mock"
    mode = config.get("mode", "mock")
    if mode not in ("mock", "live"):
        return "mock"
    return mode


@dataclass(frozen=True)
class ActionSpec:
    action_id: str
    label: str
    command: tuple[str, ...] = ()
    timeout_seconds: int = 45
    background: bool = False
    stop_background: bool = False


@dataclass(frozen=True)
class ServiceSpec:
    service_id: str
    label: str
    category: str
    port: int | None = None
    working_dir: Path | None = None
    start_command: tuple[str, ...] = ()
    stop_command: tuple[str, ...] = ()
    required_paths: tuple[Path, ...] = ()
    required_commands: tuple[str, ...] = ()
    capabilities: tuple[str, ...] = ()
    actions: tuple[ActionSpec, ...] = ()
    artifact_paths: tuple[Path, ...] = ()
    mode: str = "local"
    mode_label: str = "本地"
    source_label: str = "本地进程"
    verification_label: str = "仅表示本地进程状态"

    def available(self) -> tuple[bool, str | None]:
        for required in self.required_paths:
            if not required.exists():
                return False, f"缺少 {required}"
        for command in self.required_commands:
            if shutil.which(command) is None:
                return False, f"找不到 {command}"
        if not self.capabilities and not self.actions:
            return False, "适配器尚未接入"
        return True, None


@dataclass
class ManagedProcess:
    process: subprocess.Popen[str]
    log_file: Any
    started_at: float


@dataclass
class DashboardRuntime:
    specs: dict[str, ServiceSpec]
    processes: dict[str, ManagedProcess] = field(default_factory=dict)
    last_results: dict[str, dict[str, Any]] = field(default_factory=dict)
    active_actions: dict[str, str] = field(default_factory=dict)
    lock: threading.RLock = field(default_factory=threading.RLock)
    can_lock: threading.Lock = field(default_factory=threading.Lock)

    def _spec(self, service_id: str) -> ServiceSpec:
        try:
            return self.specs[service_id]
        except KeyError as error:
            raise ValueError(f"未知模块：{service_id}") from error

    def _log_path(self, service_id: str) -> Path:
        LOG_ROOT.mkdir(parents=True, exist_ok=True)
        return LOG_ROOT / f"{service_id}.log"

    def _port_open(self, port: int | None) -> bool:
        if port is None:
            return False
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
            sock.settimeout(0.2)
            return sock.connect_ex(("127.0.0.1", port)) == 0

    def _action_spec(self, spec: ServiceSpec, action_id: str) -> ActionSpec | None:
        return next((action for action in spec.actions if action.action_id == action_id), None)

    def _artifacts(self, spec: ServiceSpec) -> list[dict[str, Any]]:
        artifacts: list[dict[str, Any]] = []
        for path in spec.artifact_paths:
            if not path.is_file():
                continue
            stat = path.stat()
            artifacts.append({
                "path": str(path),
                "size": stat.st_size,
                "sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
                "modified_at": stat.st_mtime,
            })
        return artifacts

    def _managed_process(self, service_id: str) -> ManagedProcess | None:
        managed = self.processes.get(service_id)
        if managed and managed.process.poll() is not None:
            managed.log_file.close()
            self.processes.pop(service_id, None)
            return None
        return managed

    def _status(self, spec: ServiceSpec) -> str:
        if self._managed_process(spec.service_id) is not None:
            return "running"
        if spec.port and self._port_open(spec.port):
            return "running"
        return "stopped"

    def status(self) -> dict[str, Any]:
        with self.lock:
            services = []
            for spec in self.specs.values():
                available, reason = spec.available()
                managed = self._managed_process(spec.service_id)
                result = self.last_results.get(spec.service_id, {})
                metadata = self._metadata(spec)
                active_action = self.active_actions.get(spec.service_id)
                flash_target = None
                flash_status = None
                if spec.service_id == "stm32":
                    target = _stm32_flash_build_dir(ROOT / "1-STM32") / "mining_truck.hex"
                    flash_target = str(target)
                    flash_status = _stm32_flash_status(active_action, result)
                services.append({
                    "id": spec.service_id,
                    "label": spec.label,
                    "category": spec.category,
                    "status": self._status(spec),
                    "available": available,
                    "availability_reason": reason,
                    "capabilities": list(spec.capabilities),
                    "port": spec.port,
                    "pid": managed.process.pid if managed else None,
                    "started_at": managed.started_at if managed else None,
                    "last_action": result.get("action"),
                    "last_exit_code": result.get("exit_code"),
                    "last_error": result.get("error"),
                    "active_action": active_action,
                    "flash_target": flash_target,
                    "flash_status": flash_status,
                    "log_path": str(self._log_path(spec.service_id)),
                    "mode": metadata["mode"],
                    "mode_label": metadata["mode_label"],
                    "source_label": metadata["source_label"],
                    "verification_label": metadata["verification_label"],
                    "actions": [
                        {"id": action.action_id, "label": action.label}
                        for action in spec.actions
                    ],
                    "artifacts": self._artifacts(spec),
                })
            return {"generated_at": time(), "services": services}

    def _metadata(self, spec: ServiceSpec) -> dict[str, str]:
        if spec.service_id not in ("can", "twin"):
            return {
                "mode": spec.mode,
                "mode_label": spec.mode_label,
                "source_label": spec.source_label,
                "verification_label": spec.verification_label,
            }

        if spec.service_id == "twin":
            twin_mode = _twin_mode(ROOT / "3-Vue" / "twin-server" / "config.local.toml")
            if twin_mode == "live":
                return {
                    "mode": "twin-live",
                    "mode_label": "孪生 Live",
                    "source_label": "IoTDA 设备影子和命令代理",
                    "verification_label": "能证明云端接口回执，仍需实车动作验收",
                }
            return {
                "mode": "twin-mock",
                "mode_label": "孪生 Mock",
                "source_label": "本地内存模拟车辆",
                "verification_label": "只证明孪生状态机，不连接 IoTDA 或实车",
            }

        config_path = CAN_ROOT / "config.local.toml"
        try:
            with config_path.open("rb") as stream:
                config = tomllib.load(stream)
        except (FileNotFoundError, OSError, ValueError):
            config = {}
        mode = config.get("mode", "virtual")
        verify_port = config.get("verify_port", "")
        if mode == "hardware":
            source = "USB-CAN 转接器 + STM32 串口回读"
            if verify_port in (None, ""):
                verification = "只能证明适配器受理，不证明 STM32 已执行"
            elif str(verify_port).lower() == "auto":
                verification = "适配器受理 + 自动检测串口后的 STM32 回读"
            else:
                verification = f"适配器受理 + {str(verify_port).upper()} 的 STM32 回读"
            return {
                "mode": "hardware",
                "mode_label": "真机台架",
                "source_label": source,
                "verification_label": verification,
            }
        return {
            "mode": "virtual",
            "mode_label": "虚拟设备",
            "source_label": "本地内存中的模拟矿卡",
            "verification_label": "只证明软件状态机，不证明真实硬件动作",
        }

    def _ensure_action(self, spec: ServiceSpec, action: str) -> None:
        if action not in spec.capabilities:
            raise ValueError(f"{spec.label} 暂未支持 {action} 操作")
        available, reason = spec.available()
        if not available:
            raise RuntimeError(f"{spec.label} 不可用：{reason}")

    def _write_result(self, service_id: str, action: str, exit_code: int, error: str | None = None) -> None:
        with self.lock:
            self.last_results[service_id] = {
                "action": action,
                "exit_code": exit_code,
                "error": error,
                "recorded_at": time(),
            }

    def _run_script(
        self,
        spec: ServiceSpec,
        action: str,
        command: tuple[str, ...],
        timeout_seconds: int = 45,
    ) -> dict[str, Any]:
        log_path = self._log_path(spec.service_id)
        with self.lock:
            self.active_actions[spec.service_id] = action
        try:
            with log_path.open("a", encoding="utf-8") as log, tempfile.TemporaryFile() as output_file:
                log.write(f"\n--- {action} ---\n")
                try:
                    # A Windows background service can keep a launcher pipe open after exit.
                    completed = subprocess.run(
                        list(command),
                        cwd=spec.working_dir,
                        stdout=output_file,
                        stderr=subprocess.STDOUT,
                        timeout=timeout_seconds,
                        check=False,
                    )
                except subprocess.TimeoutExpired:
                    log.write(f"动作超时（{timeout_seconds} 秒）\n")
                    self._write_result(spec.service_id, action, -1, "超时")
                    raise RuntimeError(f"{spec.label} {action} 超时（{timeout_seconds} 秒）")
                output_file.seek(0)
                output = output_file.read()
                try:
                    log.write(output.decode("utf-8"))
                except UnicodeDecodeError:
                    fallback_encoding = "mbcs" if os.name == "nt" else "utf-8"
                    log.write(output.decode(fallback_encoding, errors="replace"))
            error = None if completed.returncode == 0 else f"退出码 {completed.returncode}"
            self._write_result(spec.service_id, action, completed.returncode, error)
            if error:
                raise RuntimeError(f"{spec.label} {action} 失败，{error}")
            return {"service": spec.service_id, "action": action, "exit_code": 0}
        finally:
            with self.lock:
                self.active_actions.pop(spec.service_id, None)

    def start(self, service_id: str) -> dict[str, Any]:
        with self.lock:
            spec = self._spec(service_id)
            self._ensure_action(spec, "start")
            if self._status(spec) == "running":
                return {"service": service_id, "action": "start", "already_running": True}
            if spec.service_id == "vue":
                command = spec.start_command
            else:
                log_path = self._log_path(spec.service_id)
                log = log_path.open("a", encoding="utf-8")
                log.write(f"\n--- start ---\n")
                log.flush()
                creation_flags = getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0)
                process = subprocess.Popen(
                    list(spec.start_command),
                    cwd=spec.working_dir,
                    stdout=log,
                    stderr=subprocess.STDOUT,
                    text=True,
                    creationflags=creation_flags,
                )
                self.processes[service_id] = ManagedProcess(process, log, time())
                self._write_result(service_id, "start", 0)
                return {"service": service_id, "action": "start", "pid": process.pid}

        return self._run_script(spec, "start", command)

    def stop(self, service_id: str) -> dict[str, Any]:
        with self.lock:
            spec = self._spec(service_id)
            self._ensure_action(spec, "stop")
            managed = self._managed_process(service_id)
            if spec.service_id == "vue":
                command = spec.stop_command
            elif managed is None:
                return {"service": service_id, "action": "stop", "already_stopped": True}
            else:
                return self._terminate_managed(spec, "stop")

        return self._run_script(spec, "stop", command)

    def _terminate_managed(self, spec: ServiceSpec, action: str) -> dict[str, Any]:
        managed = self._managed_process(spec.service_id)
        if managed is None:
            return {"service": spec.service_id, "action": action, "already_stopped": True}
        process = managed.process
        if os.name == "nt":
            completed = subprocess.run(
                ["taskkill", "/PID", str(process.pid), "/T", "/F"],
                capture_output=True,
                text=True,
                check=False,
            )
            exit_code = completed.returncode
        else:
            process.send_signal(signal.SIGTERM)
            exit_code = 0
        process.wait(timeout=10)
        managed.log_file.close()
        self.processes.pop(spec.service_id, None)
        error = None if exit_code == 0 else f"退出码 {exit_code}"
        self._write_result(spec.service_id, action, exit_code, error)
        if error:
            raise RuntimeError(f"{spec.label} 停止失败，{error}")
        return {"service": spec.service_id, "action": action, "exit_code": 0}

    def _start_background(self, spec: ServiceSpec, action: ActionSpec) -> dict[str, Any]:
        if self._managed_process(spec.service_id) is not None:
            return {"service": spec.service_id, "action": action.action_id, "already_running": True}
        log_path = self._log_path(spec.service_id)
        log = log_path.open("a", encoding="utf-8")
        log.write(f"\n--- {action.action_id} ---\n")
        log.flush()
        creation_flags = getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0)
        process = subprocess.Popen(
            list(action.command),
            cwd=spec.working_dir,
            stdout=log,
            stderr=subprocess.STDOUT,
            text=True,
            creationflags=creation_flags,
        )
        self.processes[spec.service_id] = ManagedProcess(process, log, time())
        self._write_result(spec.service_id, action.action_id, 0)
        return {"service": spec.service_id, "action": action.action_id, "pid": process.pid}

    def _can_action(self, action: str) -> dict[str, Any]:
        spec = self._spec("can")
        with self.can_lock:
            if action == "start" and self._status(spec) == "running":
                return {"service": spec.service_id, "action": "start", "already_running": True}
            if action == "stop":
                self._ensure_action(spec, "stop")
                return self._run_script(spec, action, spec.stop_command)
            self._ensure_action(spec, "start")
            arguments = _can_start_arguments(CAN_ROOT / "config.local.toml")
            if action == "restart":
                self._run_script(spec, "stop", spec.stop_command)
            return self._run_script(spec, action, spec.start_command + arguments, timeout_seconds=300)

    def action(self, service_id: str, action_id: str) -> dict[str, Any]:
        if service_id == "can" and action_id in ("start", "stop", "restart"):
            return self._can_action(action_id)
        if action_id == "start":
            with self.lock:
                spec = self._spec(service_id)
                if spec.service_id == "android":
                    self._ensure_action(spec, "start")
                    command = spec.start_command
                else:
                    command = None
            if command is not None:
                return self._run_script(spec, "start", command, timeout_seconds=1200)
            return self.start(service_id)
        if action_id == "stop":
            return self.stop(service_id)

        with self.lock:
            spec = self._spec(service_id)
            action = self._action_spec(spec, action_id)
            if action is None:
                raise ValueError(f"{spec.label} 不支持动作：{action_id}")
            available, reason = spec.available()
            if not available:
                raise RuntimeError(f"{spec.label} 不可用：{reason}")
            if action.background:
                return self._start_background(spec, action)
            if action.stop_background:
                return self._terminate_managed(spec, action.action_id)
            command = action.command
            timeout_seconds = action.timeout_seconds
            if spec.service_id == "stm32" and action_id in ("flash-whatif", "flash"):
                command = _stm32_flash_command(
                    ROOT / "1-STM32",
                    what_if=action_id == "flash-whatif",
                )

        return self._run_script(spec, action_id, command, timeout_seconds)

    def logs(self, service_id: str, limit: int = 120) -> dict[str, Any]:
        spec = self._spec(service_id)
        path = self._log_path(spec.service_id)
        if not path.exists():
            return {"service": service_id, "lines": [], "path": str(path)}
        lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
        return {"service": service_id, "lines": lines[-limit:], "path": str(path)}

    def close(self) -> None:
        with self.lock:
            for service_id in list(self.processes):
                try:
                    self._terminate_managed(self._spec(service_id), "close")
                except (RuntimeError, ValueError, subprocess.TimeoutExpired):
                    pass


def build_specs() -> dict[str, ServiceSpec]:
    stm32_root = ROOT / "1-STM32"
    vue_root = ROOT / "3-Vue"
    twin_root = vue_root / "twin-server"
    su03t_root = stm32_root / "local" / "uni_hb_m_solution"
    su03t_sdk_root = su03t_root / "unione_lite_app_hb_m"
    su03t_output = su03t_sdk_root / "output"
    su03t_build_script = ROOT / "tools" / "build_su03t_local.ps1"
    su03t_flash_script = ROOT / "tools" / "flash_su03t.ps1"
    android_root = ROOT / "2-HMI" / "android"
    android_build_script = ROOT / "tools" / "build_android.ps1"
    android_run_script = android_root / "run.ps1"
    android_apk = android_root / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
    powershell = _command("powershell.exe")
    uv = _command("uv")
    twin_mode = _twin_mode(twin_root / "config.local.toml")
    return {
        "stm32": ServiceSpec(
            "stm32", "STM32 固件", "embedded",
            required_paths=(
                stm32_root / "test.ps1",
                stm32_root / "build.ps1",
                stm32_root / "flash.ps1",
            ),
            required_commands=("powershell.exe",),
            actions=(
                ActionSpec(
                    "host-test",
                    "宿主测试",
                    tuple(_powershell_script(stm32_root / "test.ps1")),
                    timeout_seconds=300,
                ),
                ActionSpec(
                    "build",
                    "普通构建",
                    tuple(_powershell_script(stm32_root / "build.ps1")),
                    timeout_seconds=600,
                ),
                ActionSpec(
                    "build-bench",
                    "台架构建",
                    tuple(_powershell_script(stm32_root / "build.ps1", "-BenchCanAck")),
                    timeout_seconds=600,
                ),
                ActionSpec(
                    "flash-whatif",
                    "烧录预检查",
                    tuple(_powershell_script(stm32_root / "flash.ps1", "-WhatIf")),
                    timeout_seconds=120,
                ),
                ActionSpec(
                    "flash",
                    "烧录固件",
                    tuple(_powershell_script(stm32_root / "flash.ps1")),
                    timeout_seconds=180,
                ),
            ),
            artifact_paths=tuple(
                stm32_root / build_dir / f"mining_truck.{extension}"
                for build_dir in ("build", "build-bench")
                for extension in ("elf", "hex", "map")
            ),
            mode_label="本地构建",
            mode="local-build",
            source_label="Windows 工具链和源码",
            verification_label="只证明固件可测试/可构建，不证明已烧录",
        ),
        "can": ServiceSpec(
            "can", "CAN 模拟器", "embedded", 8765, CAN_ROOT,
            tuple(_powershell_script(CAN_ROOT / "start.ps1", "-Port", "8765")),
            tuple(_powershell_script(CAN_ROOT / "stop.ps1", "-Port", "8765")),
            required_paths=(CAN_ROOT / "start.ps1", CAN_ROOT / "stop.ps1"),
            required_commands=("powershell.exe", "uv"), capabilities=("start", "stop"),
            actions=(ActionSpec("restart", "重启"),),
            mode_label="CAN 台架",
            mode="can-bench",
            source_label="由 config.local.toml 决定虚拟或真机",
            verification_label="以卡片中的模式和回读说明为准",
        ),
        "su03t": ServiceSpec(
            "su03t", "SU-03T 语音板", "embedded",
            required_paths=(
                su03t_build_script,
                su03t_flash_script,
                su03t_sdk_root / "build.sh",
                su03t_sdk_root / "tools" / "scripts" / "custom_config.json",
                su03t_root / "image_demo" / "Hummingbird-M-Update-Tool" / "UniOneUpdateTool.exe",
            ),
            required_commands=("powershell.exe", "wsl.exe"),
            actions=(
                ActionSpec(
                    "build-release",
                    "构建 Release",
                    tuple(_powershell_script(su03t_build_script, "-Configuration", "Release")),
                    timeout_seconds=900,
                ),
                ActionSpec(
                    "build-debug",
                    "构建 Debug",
                    tuple(_powershell_script(su03t_build_script, "-Configuration", "Debug")),
                    timeout_seconds=900,
                ),
                ActionSpec(
                    "flash-whatif",
                    "烧录预检查",
                    tuple(_powershell_script(
                        su03t_flash_script,
                        "-Firmware",
                        str(su03t_output / "uni_app_release_update.bin"),
                        "-WhatIf",
                    )),
                    timeout_seconds=120,
                ),
            ),
            artifact_paths=(
                su03t_output / "uni_app_release_update.bin",
                su03t_output / "uni_app_debug_update.bin",
            ),
            mode_label="本地构建",
            mode="local-build",
            source_label="WSL 中的 SU-03T SDK 和交叉编译器",
            verification_label="只证明升级文件已生成，不证明语音板已烧录",
        ),
        "android": ServiceSpec(
            "android", "Android 车机", "mobile",
            start_command=tuple(_powershell_script(android_run_script, "-SkipBuild")),
            required_paths=(
                android_build_script,
                android_run_script,
                android_root / "gradlew.bat",
            ),
            capabilities=("start",),
            required_commands=("powershell.exe",),
            actions=(
                ActionSpec(
                    "build-debug",
                    "构建 Debug APK",
                    tuple(_powershell_script(android_build_script)),
                    timeout_seconds=1200,
                ),
                ActionSpec(
                    "debug-logcat",
                    "调试日志",
                    tuple(_powershell_script(android_run_script, "-Logcat")),
                    timeout_seconds=45,
                    background=True,
                ),
                ActionSpec(
                    "stop-app",
                    "停止车机应用",
                    tuple(_powershell_script(android_run_script, "-Stop")),
                    timeout_seconds=120,
                ),
                ActionSpec(
                    "stop-logcat",
                    "停止调试",
                    stop_background=True,
                ),
            ),
            artifact_paths=(android_apk,),
            mode_label="Android 真机",
            mode="android-device",
            source_label="adb 连接的平板或车机",
            verification_label="启动动作需要设备安装并运行 APK",
        ),
        "vue": ServiceSpec(
            "vue", "Vue 大屏", "web", 5173, vue_root,
            tuple(_powershell_script(vue_root / "start.ps1", "-Port", "5173", "-BypassLock")),
            tuple(_powershell_script(vue_root / "stop.ps1", "-Port", "5173")),
            required_paths=(vue_root / "start.ps1", vue_root / "stop.ps1"),
            required_commands=("powershell.exe",), capabilities=("start", "stop"),
            mode_label="本地网页",
            mode="local-web",
            source_label="Vite 开发服务器",
            verification_label="只证明网页进程可访问",
        ),
        "twin": ServiceSpec(
            "twin", "孪生服务", "web", 8000, twin_root,
            (uv, "run", "--locked", "twin-server", "--mode", twin_mode, "--host", "127.0.0.1", "--port", "8000"),
            required_paths=(twin_root / "pyproject.toml",),
            required_commands=("uv",), capabilities=("start", "stop"),
            mode_label="孪生 Mock",
            mode="twin-mock",
            source_label="本地内存模拟车辆",
            verification_label="只证明孪生状态机，不连接 IoTDA 或实车",
        ),
    }


class DashboardHandler(BaseHTTPRequestHandler):
    runtime: DashboardRuntime

    def log_message(self, format: str, *args: Any) -> None:
        return

    def _json(self, status: int, body: dict[str, Any]) -> None:
        payload = json.dumps(body, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def _local_origin(self) -> bool:
        origin = self.headers.get("Origin")
        return not origin or origin.startswith("http://127.0.0.1:") or origin.startswith("http://localhost:")

    def _body(self) -> dict[str, Any]:
        length = int(self.headers.get("Content-Length", "0"))
        if length <= 0 or length > MAX_BODY_BYTES:
            raise ValueError("请求体必须是 1 到 4096 字节的 JSON")
        if self.headers.get_content_type() != "application/json":
            raise ValueError("请求必须使用 application/json")
        body = json.loads(self.rfile.read(length))
        if not isinstance(body, dict):
            raise ValueError("请求体必须是 JSON 对象")
        return body

    def do_GET(self) -> None:
        path = urlparse(self.path).path
        try:
            if path == "/api/dashboard/status":
                self._json(HTTPStatus.OK, self.runtime.status())
            elif path.startswith("/api/dashboard/logs/"):
                self._json(HTTPStatus.OK, self.runtime.logs(path.rsplit("/", 1)[-1]))
            else:
                self._json(HTTPStatus.NOT_FOUND, {"error": "未知路径"})
        except (OSError, UnicodeError, ValueError, RuntimeError) as error:
            self._json(HTTPStatus.BAD_REQUEST, {"error": str(error)})

    def do_POST(self) -> None:
        if not self._local_origin():
            self._json(HTTPStatus.FORBIDDEN, {"error": "只允许本机页面调用"})
            return
        if self.path != "/api/dashboard/actions":
            self._json(HTTPStatus.NOT_FOUND, {"error": "未知路径"})
            return
        try:
            body = self._body()
            service_id = body.get("service")
            action = body.get("action")
            if not isinstance(service_id, str) or not isinstance(action, str):
                raise ValueError("service 和 action 必须是字符串")
            result = self.runtime.action(service_id, action)
            self._json(HTTPStatus.OK, result)
        except ValueError as error:
            self._json(HTTPStatus.BAD_REQUEST, {"error": str(error)})
        except (OSError, UnicodeError, RuntimeError) as error:
            self._json(HTTPStatus.CONFLICT, {"error": str(error)})


def serve(host: str, port: int) -> None:
    runtime = DashboardRuntime(build_specs())
    handler = type("BoundDashboardHandler", (DashboardHandler,), {"runtime": runtime})
    server = ThreadingHTTPServer((host, port), handler)
    print(f"Local dashboard API http://{host}:{port}", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        runtime.close()
        server.server_close()


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=5679)
    args = parser.parse_args()
    serve(args.host, args.port)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
