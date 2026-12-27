import re

TIMESTAMP = re.compile(r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z$")


def test_health_reports_mock_mode_without_credentials(twin):
    response = twin.get("/api/v1/health")

    assert response.status_code == 200
    body = response.json()
    assert set(body) == {
        "status",
        "mode",
        "version",
        "started_at",
        "server_time",
        "iotda_configured",
    }
    assert body["status"] == "ok"
    assert body["mode"] == "mock"
    assert body["version"] == "0.2.0"
    assert body["iotda_configured"] is False
    assert TIMESTAMP.match(body["started_at"])
    assert TIMESTAMP.match(body["server_time"])
