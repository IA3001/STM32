from __future__ import annotations

import tempfile
import threading
import time
from pathlib import Path
import sys
import unittest
from unittest.mock import patch


sys.path.insert(0, str(Path(__file__).parent))
from dev_dashboard import ActionSpec, DashboardRuntime, ServiceSpec, build_specs  # noqa: E402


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
        status = self.runtime.status()
        self.assertEqual(
            {service["id"] for service in status["services"]},
            {"stm32", "can", "su03t", "android", "vue", "twin"},
        )

    def test_unsupported_module_cannot_run_an_action(self) -> None:
        with self.assertRaises(ValueError):
            self.runtime.action("stm32", "missing")

    def test_stm32_actions_expose_build_and_whatif_entries(self) -> None:
        service = next(item for item in self.runtime.status()["services"] if item["id"] == "stm32")
        self.assertEqual(
            [action["id"] for action in service["actions"]],
            ["host-test", "build", "build-bench", "flash-whatif"],
        )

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
