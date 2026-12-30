"""契约 7.2 末段与配置模板：mock 下 SIM-02 自动循环，默认配置零凭据可用。"""

from twin_server.config import ConfigError, load_config, parse_config, project_dir


def _task(twin, truck_id="SIM-02"):
    tasks = twin.get("/api/v1/tasks", params={"truck_id": truck_id}).json()["tasks"]
    return tasks[0]


def test_sim02_auto_cycles_through_stages_and_redispatch_after_reset_delay(twin):
    twin.app.state.service.tick()
    first = _task(twin)
    assert first["task_id"] == "t-20261226-0001"
    assert first["status"] == "TO_LOAD"
    assert first["history"] == [
        {"status": "TO_LOAD", "at": "2026-12-26T12:00:00.000Z", "event": "auto dispatch"}
    ]

    expected = [
        (2.0, "LOADING", "sim enter LOAD_ZONE"),
        (3.0, "HAULING", "sim loading done"),
        (5.0, "DUMPING", "sim enter DUMP_ZONE"),
        (3.0, "COMPLETED", "sim dumping done"),
    ]
    elapsed = 0.0
    for wait, status, event in expected:
        twin.clock.advance(wait)
        twin.app.state.service.tick()
        elapsed += wait
        current = _task(twin)
        assert current["task_id"] == first["task_id"]
        assert current["status"] == status
        assert current["history"][-1]["event"] == event

    # COMPLETED 后 5 s 自动复位并重新派车
    twin.clock.advance(4.0)
    twin.app.state.service.tick()
    assert _task(twin)["task_id"] == first["task_id"]
    twin.clock.advance(1.0)
    twin.app.state.service.tick()
    second = _task(twin)
    assert second["task_id"] != first["task_id"]
    assert second["status"] == "TO_LOAD"


def test_default_config_is_mock_on_localhost_port_8000_without_credentials(tmp_path):
    config = load_config(tmp_path / "missing-config.local.toml")
    assert config.mode == "mock"
    assert config.server.host == "127.0.0.1"
    assert config.server.port == 8000
    assert config.iotda is not None
    assert config.iotda.complete is False


def test_example_config_template_is_empty_and_ignored_by_default():
    example = project_dir() / "config.example.toml"
    config = load_config(example)
    assert config.mode == "mock"
    assert config.iotda is not None
    assert config.iotda.ak == ""
    assert config.iotda.sk == ""
    assert config.iotda.security_token == ""
    assert config.iotda.device_id == ""
    assert config.iotda.project_id == ""


def test_config_rejects_bad_mode_port_and_non_huaweicloud_endpoint():
    for bad in (
        {"mode": "test"},
        {"server": {"port": 0}},
        {"iotda": {"endpoint": "https://iotda.example.com"}},
    ):
        try:
            parse_config(bad)
        except ConfigError:
            pass
        else:
            raise AssertionError(f"expected ConfigError for {bad}")
