import json
from pathlib import Path
import subprocess
import sys

import pytest


@pytest.mark.parametrize(("args", "can_id", "data"), [
    (("ambient", "off"), "1ABCDE01", "00"),
    (("ambient", "on"), "1ABCDE01", "01"),
    (("motion", "armed", "-60", "-50", "3"), "1ABCDE02", "01C4CE03"),
    (("motion", "locked", "0", "0", "1"), "1ABCDE02", "00000001"),
    (("actuator", "ALARM", "on", "40"), "1ABCDE03", "030128"),
    (("buzzer", "on"), "1ABCDE04", "01"),
    (("buzzer", "off"), "1ABCDE04", "00"),
])
def test_cli_encodes_same_frames_as_http(args, can_id, data):
    completed = run_cli(*args)
    assert completed.returncode == 0, completed.stderr
    result = json.loads(completed.stdout)
    assert result["status"] == "simulated"
    assert (result["frame"]["id"], result["frame"]["data"]) == (can_id, data)


def test_cli_invalid_command_is_usage_error():
    completed = run_cli("motion", "locked", "0", "0", "0")
    assert completed.returncode == 2
    assert not completed.stdout


def run_cli(*args):
    script = Path(__file__).resolve().parents[1] / "src" / "can_tool.py"
    return subprocess.run([sys.executable, "-E", str(script), *args], capture_output=True, text=True)
