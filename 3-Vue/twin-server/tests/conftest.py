from __future__ import annotations

from datetime import datetime, timedelta, timezone

import pytest
from fastapi.testclient import TestClient


class FakeClock:
    """可手动推进的 UTC 时钟，供定时器与采样测试使用。"""

    def __init__(self, start: datetime | None = None) -> None:
        self._now = start or datetime(2026, 12, 26, 12, 0, 0, tzinfo=timezone.utc)

    def now(self) -> datetime:
        return self._now

    def advance(self, seconds: float) -> None:
        self._now = self._now + timedelta(seconds=seconds)


class Harness:
    def __init__(self, client: TestClient, clock: FakeClock, app) -> None:
        self.client = client
        self.clock = clock
        self.app = app

    def get(self, path: str, **kwargs):
        return self.client.get(path, **kwargs)

    def post(self, path: str, **kwargs):
        return self.client.post(path, **kwargs)


@pytest.fixture
def twin():
    from twin_server.app import create_app

    clock = FakeClock()
    # 测试里手动调用 service.tick() 驱动定时逻辑，避免后台线程与假时钟竞争
    app = create_app(clock=clock, tick_interval=3600.0, broadcast_interval=3600.0)
    with TestClient(app) as client:
        yield Harness(client, clock, app)
