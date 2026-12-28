from __future__ import annotations

import tempfile
import threading
import time
from pathlib import Path
import sys
import unittest
from unittest.mock import patch


sys.path.insert(0, str(Path(__file__).parent))
from dev_dashboard import (  # noqa: E402
    ActionSpec,
    DashboardRuntime,
    ServiceSpec,
    _can_start_arguments,
    _stm32_flash_build_dir,
    build_specs,
)


class DashboardRuntimeTests(unittest.TestCase):
    def setUp(self) -> None:
        self.temp_dir = tempfile.TemporaryDirectory()
        self.log_root = Path(self.temp_dir.name)
        self.runtime = DashboardRuntime(build_specs())
        self.log_patch = patch("dev_dashboard.LOG_ROOT", self.log_root)
        self.log_patch.start()

    def tearDown(self) -> None:
        self.runtime.close()
        self.log_patch.stop()
        self.temp_dir.cleanup()

    def test_status_exposes_all_dashboard_modules(self) -> None:
        with patch("dev_dashboard.CAN_ROOT", self.log_root):
            status = self.runtime.status()
        self.assertEqual(
            {service["id"] for service in status["services"]},
            {"stm32", "can", "su03t", "android", "vue", "twin"},
        )
        services = {service["id"]: service for service in status["services"]}
        self.assertEqual(services["can"]["mode"], "virtual")
        self.assertIn("不证明真实硬件", services["can"]["verification_label"])
        self.assertIn(services["twin"]["mode"], ("twin-mock", "twin-live"))
        self.assertIn("实车", services["twin"]["verification_label"])

    def test_unsupported_module_cannot_run_an_action(self) -> None:
        with self.assertRaises(ValueError):
            self.runtime.action("stm32", "missing")

    def test_stm32_actions_expose_build_whatif_and_flash_entries(self) -> None:
        service = next(item for item in self.runtime.status()["services"] if item["id"] == "stm32")
        self.assertEqual(
            [action["id"] for action in service["actions"]],
            ["host-test", "build", "build-bench", "flash-whatif", "flash"],
        )

    def test_stm32_flash_target_prefers_bench_and_falls_back_to_build(self) -> None:
        stm32_root = self.log_root / "1-STM32"
        bench_hex = stm32_root / "build-bench" / "mining_truck.hex"
        normal_hex = stm32_root / "build" / "mining_truck.hex"
        normal_hex.parent.mkdir(parents=True)
        normal_hex.touch()
        self.assertEqual(_stm32_flash_build_dir(stm32_root), normal_hex.parent)
        bench_hex.parent.mkdir(parents=True)
        bench_hex.touch()
        self.assertEqual(_stm32_flash_build_dir(stm32_root), bench_hex.parent)

    def test_stm32_flash_actions_use_expected_script_arguments(self) -> None:
        spec = self.runtime.specs["stm32"]
        with (
            patch("dev_dashboard.shutil.which", side_effect=lambda command: command),
            patch.object(self.runtime, "_run_script") as run_script,
        ):
            self.runtime.action("stm32", "flash-whatif")
            precheck_command = run_script.call_args.args[2]
            self.assertIn("flash.ps1", str(precheck_command))
            self.assertIn("-WhatIf", precheck_command)
            run_script.reset_mock()
            self.runtime.action("stm32", "flash")
            flash_command = run_script.call_args.args[2]
            self.assertIn("flash.ps1", str(flash_command))
            self.assertNotIn("-WhatIf", flash_command)
            self.assertEqual(run_script.call_args.args[0], spec)

    def test_stm32_flash_can_pass_optional_probe_serial_from_environment(self) -> None:
        with (
            patch.dict("dev_dashboard.os.environ", {"STM32_PROBE_SERIAL": "STLINK_123"}, clear=False),
            patch("dev_dashboard.shutil.which", side_effect=lambda command: command),
            patch.object(self.runtime, "_run_script") as run_script,
        ):
            self.runtime.action("stm32", "flash")
        command = run_script.call_args.args[2]
        self.assertIn(("-ProbeSerial", "STLINK_123"), tuple(zip(command, command[1:])))

    def test_stm32_flash_status_is_derived_from_active_action_and_result(self) -> None:
        service = self.runtime.status()["services"]
        stm32 = next(item for item in service if item["id"] == "stm32")
        self.assertIsNone(stm32["flash_status"])
        self.runtime.active_actions["stm32"] = "flash"
        burning = next(item for item in self.runtime.status()["services"] if item["id"] == "stm32")
        self.assertEqual(burning["flash_status"], "burning")
        self.runtime.active_actions["stm32"] = "flash-whatif"
        prechecking = next(item for item in self.runtime.status()["services"] if item["id"] == "stm32")
        self.assertEqual(prechecking["flash_status"], "prechecking")
        self.runtime.active_actions.clear()
        self.runtime.last_results["stm32"] = {"action": "flash", "exit_code": 0}
        succeeded = next(item for item in self.runtime.status()["services"] if item["id"] == "stm32")
        self.assertEqual(succeeded["flash_status"], "success")
        self.runtime.last_results["stm32"] = {"action": "flash-whatif", "exit_code": 1}
        failed_precheck = next(item for item in self.runtime.status()["services"] if item["id"] == "stm32")
        self.assertEqual(failed_precheck["flash_status"], "precheck-failed")

    def test_can_starts_virtual_without_local_config(self) -> None:
        spec = self.runtime.specs["can"]
        with (
            patch("dev_dashboard.CAN_ROOT", self.log_root),
            patch("dev_dashboard.shutil.which", side_effect=lambda command: command),
            patch.object(self.runtime, "_status", return_value="stopped"),
            patch.object(self.runtime, "_run_script") as run_script,
        ):
            self.runtime.action("can", "start")
        self.assertIn("start.ps1", str(spec.start_command))
        run_script.assert_called_once_with(spec, "start", spec.start_command, timeout_seconds=300)

    def test_can_restart_reads_hardware_config_before_stopping(self) -> None:
        spec = self.runtime.specs["can"]
        driver_dir = self.log_root / "USB CAN"
        driver_dir.mkdir()
        driver = driver_dir / "ControlCAN.dll"
        driver.touch()
        config_path = self.log_root / "config.local.toml"
        config_path.write_text('mode = "hardware"\ndll = "USB CAN/ControlCAN.dll"\nverify_port = "com12"\n')

        with (
            patch("dev_dashboard.CAN_ROOT", self.log_root),
            patch("dev_dashboard.shutil.which", side_effect=lambda command: command),
            patch.object(self.runtime, "_run_script") as run_script,
        ):
            self.runtime.action("can", "restart")
            self.assertEqual(run_script.call_count, 2)
            self.assertEqual(run_script.call_args_list[0].args, (spec, "stop", spec.stop_command))
            hardware_command = spec.start_command + ("-Hardware", "-Dll", str(driver), "-VerifyPort", "COM12")
            self.assertEqual(run_script.call_args.args, (spec, "restart", hardware_command))

            run_script.reset_mock()
            config_path.write_text('mode = "hardware"\ndll = "absent.dll"\n')
            with self.assertRaisesRegex(ValueError, "absent.dll"):
                self.runtime.action("can", "restart")
            run_script.assert_not_called()

    def test_can_accepts_automatic_serial_port_detection(self) -> None:
        driver = self.log_root / "ControlCAN.dll"
        driver.touch()
        config_path = self.log_root / "config.local.toml"
        config_path.write_text('mode = "hardware"\ndll = "ControlCAN.dll"\nverify_port = "auto"\n')
        with patch("dev_dashboard.CAN_ROOT", self.log_root):
            arguments = _can_start_arguments(config_path)
        self.assertEqual(arguments[-1], "AUTO")

    def test_su03t_actions_expose_build_and_whatif_entries(self) -> None:
        service = next(item for item in self.runtime.status()["services"] if item["id"] == "su03t")
        self.assertEqual(
            [action["id"] for action in service["actions"]],
            ["build-release", "build-debug", "flash-whatif"],
        )

    def test_android_actions_expose_start_build_and_logcat_entries(self) -> None:
        service = next(item for item in self.runtime.status()["services"] if item["id"] == "android")
        self.assertEqual(
            [action["id"] for action in service["actions"]],
            ["build-debug", "debug-logcat", "stop-app", "stop-logcat"],
        )
        self.assertEqual(service["capabilities"], ["start"])

    def test_android_start_uses_existing_apk_without_rebuilding(self) -> None:
        spec = build_specs()["android"]
        self.assertIn("-SkipBuild", spec.start_command)
        self.assertEqual(spec.start_command[-1], "-SkipBuild")

    def test_background_action_can_be_stopped(self) -> None:
        background_spec = ServiceSpec(
            "test-background",
            "后台测试",
            "test",
            actions=(
                ActionSpec(
                    "debug",
                    "开始后台测试",
                    (sys.executable, "-c", "import time; time.sleep(30)"),
                    background=True,
                ),
                ActionSpec("stop-debug", "停止后台测试", stop_background=True),
            ),
        )
        runtime = DashboardRuntime({"test-background": background_spec})
        try:
            started = runtime.action("test-background", "debug")
            self.assertGreater(started["pid"], 0)
            self.assertEqual(runtime.status()["services"][0]["status"], "running")
            stopped = runtime.action("test-background", "stop-debug")
            self.assertEqual(stopped["exit_code"], 0)
        finally:
            runtime.close()

    def test_foreground_action_does_not_block_status_refresh(self) -> None:
        slow_spec = ServiceSpec(
            "slow-action",
            "慢动作",
            "test",
            actions=(
                ActionSpec(
                    "slow",
                    "慢动作",
                    (sys.executable, "-c", "import time; time.sleep(1)"),
                    timeout_seconds=5,
                ),
            ),
        )
        runtime = DashboardRuntime({"slow-action": slow_spec})
        result: list[dict[str, object]] = []
        worker = threading.Thread(
            target=lambda: result.append(runtime.action("slow-action", "slow")),
        )
        try:
            worker.start()
            time.sleep(0.1)
            started = time.perf_counter()
            status = runtime.status()
            elapsed = time.perf_counter() - started
            self.assertEqual(status["services"][0]["id"], "slow-action")
            self.assertLess(elapsed, 0.5)
            worker.join(timeout=3)
            self.assertFalse(worker.is_alive())
            self.assertEqual(result[0]["exit_code"], 0)
        finally:
            runtime.close()

    def test_logs_return_only_the_tail(self) -> None:
        path = self.log_root / "vue.log"
        path.write_text("\n".join(f"line-{index}" for index in range(5)), encoding="utf-8")
        result = self.runtime.logs("vue", limit=2)
        self.assertEqual(result["lines"], ["line-3", "line-4"])


if __name__ == "__main__":
    unittest.main()
