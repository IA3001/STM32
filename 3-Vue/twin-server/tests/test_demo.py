from fastapi.testclient import TestClient

from twin_server import demo


def test_demo_ignores_local_credentials_and_keeps_api_routes(tmp_path, monkeypatch):
    (tmp_path / "fleet.html").write_text("SmartMine", encoding="utf-8")
    (tmp_path / "index.html").write_text("World", encoding="utf-8")
    config = tmp_path / "unusable.toml"
    config.write_text("invalid TOML", encoding="utf-8")
    monkeypatch.setenv("TWIN_CONFIG", str(config))
    monkeypatch.setattr(demo, "DIST", tmp_path)
    with TestClient(demo.demo_app()) as client:
        assert client.get("/").text == "World"
        assert client.get("/fleet.html").text == "SmartMine"
        health = client.get("/api/v1/health").json()
        assert health["mode"] == "mock"
        assert health["iotda_configured"] is False
        with client.websocket_connect("/api/v1/ws") as socket:
            hello = socket.receive_json()["data"]
            assert hello["mode"] == "mock"
            assert [car["truck_id"] for car in hello["trucks"]] == ["DEMO-01", "SIM-02"]
        assert client.get("/api/v1/fleet").json()["mode"] == "mock"
