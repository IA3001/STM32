from __future__ import annotations

from datetime import datetime
from typing import Any

from fastapi import FastAPI, Request

from . import VERSION
from .clock import Clock, RealClock, format_iso
from .errors import ApiError, error_response


def create_app(
    *,
    clock: Clock | None = None,
    tick_interval: float = 0.25,
    broadcast_interval: float = 0.5,
    **_: Any,
) -> FastAPI:
    clock = clock or RealClock()
    started_at = clock.now()

    app = FastAPI(title="SmartMine Co-Pilot Twin Server", version=VERSION)

    @app.exception_handler(ApiError)
    async def handle_api_error(_: Request, error: ApiError):
        return error_response(error.code, error.message, error.details, error.status_code)

    @app.get("/api/v1/health")
    def health():
        return {
            "status": "ok",
            "mode": "mock",
            "version": VERSION,
            "started_at": format_iso(started_at),
            "server_time": format_iso(clock.now()),
            "iotda_configured": False,
        }

    app.state.tick_interval = tick_interval
    app.state.broadcast_interval = broadcast_interval
    return app
