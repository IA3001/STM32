import pytest


def test_invalid_json_returns_contract_error_envelope(twin):
    response = twin.client.post(
        "/api/v1/tasks",
        content=b"{not json",
        headers={"Content-Type": "application/json"},
    )

    assert response.status_code == 400
    body = response.json()
    assert body["error"]["code"] == "VALIDATION_ERROR"
    assert set(body) == {"error"}
    assert set(body["error"]) == {"code", "message", "details"}
    assert "message" in body["error"]


def test_request_body_validation_uses_400_instead_of_422(twin):
    response = twin.post("/api/v1/tasks", json={"truck_id": "DEMO-01", "task_type": "BOOM"})

    assert response.status_code == 400
    body = response.json()
    assert body["error"]["code"] == "VALIDATION_ERROR"
    assert body["error"]["details"]["field"] == "task_type"


def test_unknown_route_uses_contract_not_found_envelope(twin):
    response = twin.get("/api/v1/does-not-exist")

    assert response.status_code == 404
    body = response.json()
    assert body["error"]["code"] == "NOT_FOUND"
    assert body["error"]["details"]["path"] == "/api/v1/does-not-exist"


def test_unknown_task_returns_not_found_with_details(twin):
    response = twin.post("/api/v1/tasks/t-20261226-9999/reset", json={"operator": "dispatcher-01"})

    assert response.status_code == 404
    body = response.json()
    assert body["error"]["code"] == "NOT_FOUND"
    assert body["error"]["details"] == {"task_id": "t-20261226-9999"}


def test_unknown_truck_returns_validation_error(twin):
    response = twin.post("/api/v1/tasks", json={"truck_id": "NOPE-99", "task_type": "HAUL"})

    assert response.status_code == 400
    body = response.json()
    assert body["error"]["code"] == "VALIDATION_ERROR"
    assert body["error"]["details"]["field"] == "truck_id"
