"""Short-lived browser login. Drive authority stays scoped to the requesting panel."""

from dataclasses import replace
from secrets import token_urlsafe
from time import monotonic
from uuid import UUID, uuid4

from fastapi import Request
from fastapi.responses import JSONResponse

from .config import DriveOperator
from .drive import DriveController, TRUCK_ID
from .errors import ApiError, validation_error

COOKIE = "__Secure-drive"
COOKIE_PATH = f"/api/v1/trucks/{TRUCK_ID}/"
SESSION_SECONDS = 8 * 60 * 60


class DriveSessions:
    """Accessed on the FastAPI event loop, before dispatching blocking vehicle work."""

    def __init__(self, drive: DriveController | None):
        self.drive = drive
        self.sessions: dict[str, tuple[float, DriveOperator]] = {}

    def _check(self, truck_id: str, request: Request) -> DriveController:
        if self.drive is None or truck_id != TRUCK_ID:
            raise ApiError("NOT_FOUND", "该车未启用实车接管")
        if request.url.scheme != "https":
            raise ApiError("FORBIDDEN", "实车接管需要 HTTPS")
        return self.drive

    def login(self, truck_id: str, request: Request) -> JSONResponse:
        drive = self._check(truck_id, request)
        operator = drive.authenticate(truck_id, request.headers.get("authorization", ""), secure=True)
        if operator.role == "local":
            raise ApiError("FORBIDDEN", "现场驾驶员请在车机登录")
        now = monotonic()
        previous = request.cookies.get(COOKIE)
        self.sessions = {
            key: value for key, value in self.sessions.items()
            if value[0] > now and key != previous
        }
        key = token_urlsafe(32)
        self.sessions[key] = (now + SESSION_SECONDS, replace(operator, panel=str(uuid4())))
        response = JSONResponse({"operator": operator.name, "role": operator.role},
                                headers={"Cache-Control": "no-store"})
        response.set_cookie(COOKIE, key, path=COOKIE_PATH, max_age=SESSION_SECONDS,
                            secure=True, httponly=True, samesite="strict")
        return response

    def logout(self, truck_id: str, request: Request) -> JSONResponse:
        self._check(truck_id, request)
        self._panel(request)
        self.sessions.pop(request.cookies.get(COOKIE, ""), None)
        response = JSONResponse({"signed_out": True}, headers={"Cache-Control": "no-store"})
        response.delete_cookie(COOKIE, path=COOKIE_PATH, secure=True, httponly=True, samesite="strict")
        return response

    @staticmethod
    def _panel(request: Request) -> str:
        panel = request.headers.get("x-drive-panel", "")
        try:
            return str(UUID(panel))
        except ValueError:
            raise validation_error("X-Drive-Panel", "请重新打开驾驶面板") from None

    def authenticate(self, truck_id: str, request: Request) -> DriveOperator:
        drive = self._check(truck_id, request)
        if "authorization" in request.headers:
            operator = drive.authenticate(truck_id, request.headers["authorization"], secure=True)
            if "x-drive-panel" not in request.headers:
                return operator
            return replace(operator, panel=self._panel(request))

        key = request.cookies.get(COOKIE, "")
        session = self.sessions.get(key)
        if session is None or session[0] <= monotonic():
            self.sessions.pop(key, None)
            raise ApiError("UNAUTHORIZED", "请登录驾控")
        return replace(session[1], panel=f"{session[1].panel}:{self._panel(request)}")
