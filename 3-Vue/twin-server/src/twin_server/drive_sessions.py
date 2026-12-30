"""Short-lived browser login. Drive authority stays scoped to the requesting panel."""

from dataclasses import replace
from secrets import compare_digest, token_hex, token_urlsafe
from time import monotonic
from uuid import UUID, uuid4

from fastapi import Request
from fastapi.responses import JSONResponse

from .config import BenchLogin, DriveOperator
from .drive import DriveController, TRUCK_ID
from .errors import ApiError, validation_error

COOKIE = "__Secure-drive"
COOKIE_PATH = f"/api/v1/trucks/{TRUCK_ID}/"
SESSION_SECONDS = 8 * 60 * 60


class LoginLimit:
    def __init__(self):
        self.failures: list[float] = []

    def verify(self, request: Request, expected: str, message: str) -> None:
        now = monotonic()
        self.failures = [at for at in self.failures if now - at < 60]
        if len(self.failures) >= 5:
            raise ApiError("RATE_LIMITED", "连续输错 5 次，请一分钟后重试", status_code=429)
        scheme, _, value = request.headers.get("authorization", "").partition(" ")
        if scheme.lower() != "bearer" or not value.isascii() or not compare_digest(value, expected):
            self.failures.append(now)
            raise ApiError("UNAUTHORIZED", message)
        self.failures.clear()


class DriveSessions:
    """Accessed on the FastAPI event loop, before dispatching blocking vehicle work."""

    def __init__(self, drive: DriveController | None):
        self.drive = drive
        self.sessions: dict[str, tuple[float, DriveOperator]] = {}
        self.tablets: dict[str, tuple[float, DriveOperator]] = {}
        self.password_limit = LoginLimit()
        self.pin_limit = LoginLimit()

    def bench(self, request: Request) -> BenchLogin | None:
        loopback = ("127.0.0.1", "::1")
        if (not self.drive or request.url.scheme not in ("http", "https") or not request.client
                or request.client.host not in loopback
                or request.url.hostname not in (*loopback, "localhost")):
            return None
        return self.drive.config.bench

    def _require_bench(self, truck_id: str, request: Request) -> BenchLogin:
        self._check(truck_id, request)
        bench = self.bench(request)
        if not bench:
            raise ApiError("NOT_FOUND", "该车未开启驾驶码")
        return bench

    def read_pin(self, truck_id: str, request: Request) -> JSONResponse:
        bench = self._require_bench(truck_id, request)
        if "authorization" in request.headers or request.cookies.get(COOKIE):
            operator = self.authenticate(truck_id, request)
        else:
            operator = replace(bench.dispatcher, panel=self._panel(request))
        if operator.role != "dispatcher" or operator.name != bench.dispatcher.name:
            raise ApiError("FORBIDDEN", "仅本车管理员可查看驾驶码")
        return JSONResponse({"pin": bench.pin}, headers={"Cache-Control": "no-store"})

    def pair(self, truck_id: str, request: Request) -> JSONResponse:
        bench = self._require_bench(truck_id, request)
        self.pin_limit.verify(request, bench.pin, "平板驾驶码错误，请在大屏查看本车的四位驾驶码")
        now = monotonic()
        self.tablets = {key: value for key, value in self.tablets.items() if value[0] > now}
        key = token_hex(32)
        self.tablets[key] = (now + SESSION_SECONDS, replace(bench.driver, panel=str(uuid4())))
        return JSONResponse({"token": key, "expires_in": SESSION_SECONDS},
                            headers={"Cache-Control": "no-store"})

    def _check(self, truck_id: str, request: Request) -> DriveController:
        if self.drive is None or truck_id != TRUCK_ID:
            raise ApiError("NOT_FOUND", "该车未启用实车接管")
        if (request.url.scheme not in ("http", "https") or not request.client
                or request.client.host not in ("127.0.0.1", "::1")
                or request.url.hostname not in ("127.0.0.1", "::1", "localhost")):
            raise ApiError("FORBIDDEN", "实车接管仅允许本机连接")
        return self.drive

    def login(self, truck_id: str, request: Request) -> JSONResponse:
        drive = self._check(truck_id, request)
        authorization = request.headers.get("authorization", "")
        bench = self.bench(request)
        if bench and len(authorization.partition(" ")[2]) < 32:
            self.password_limit.verify(request, bench.password, "大屏驾控凭据错误")
            operator = bench.dispatcher
        else:
            operator = drive.authenticate(truck_id, authorization, secure=True)
        if operator.role == "local":
            raise ApiError("FORBIDDEN", "现场驾驶员请在平板输入驾驶码")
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
            authorization = request.headers["authorization"]
            scheme, _, key = authorization.partition(" ")
            if scheme.lower() == "bearer" and key in self.tablets:
                expiry, operator = self.tablets[key]
                if expiry <= monotonic():
                    del self.tablets[key]
                    raise ApiError("UNAUTHORIZED", "缺少有效的驾控凭据")
                self._require_bench(truck_id, request)
                return replace(operator, panel=f"{operator.panel}:{self._panel(request)}")
            operator = drive.authenticate(truck_id, authorization, secure=True)
            if "x-drive-panel" not in request.headers:
                return operator
            return replace(operator, panel=self._panel(request))

        # The local twin page is the dispatcher console. In bench mode it does
        # not need a second administrator password. The four-digit drive code
        # is the only code entered on the tablet.
        bench = self.bench(request)
        if bench:
            return replace(bench.dispatcher, panel=self._panel(request))

        return self._browser(request)

    def _browser(self, request: Request) -> DriveOperator:
        key = request.cookies.get(COOKIE, "")
        session = self.sessions.get(key)
        if session is None or session[0] <= monotonic():
            self.sessions.pop(key, None)
            raise ApiError("UNAUTHORIZED", "请先输入驾驶码")
        return replace(session[1], panel=f"{session[1].panel}:{self._panel(request)}")
