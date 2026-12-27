from __future__ import annotations

from typing import Any

from fastapi.responses import JSONResponse

ERROR_MESSAGES = {
    "VALIDATION_ERROR": "请求参数不合法",
    "UNAUTHORIZED": "IoTDA 凭据无效或已过期，请重新导入",
    "FORBIDDEN": "IoTDA 拒绝访问：IAM 身份缺少权限",
    "NOT_FOUND": "资源不存在",
    "CONFLICT": "当前状态不允许该操作",
    "VEHICLE_REJECTED": "设备拒绝执行命令",
    "VEHICLE_OFFLINE": "设备离线，命令未送达",
    "IOTDA_TIMEOUT": "IoTDA 请求超时",
    "IOTDA_ERROR": "IoTDA 请求失败",
    "INTERNAL_ERROR": "服务端内部错误",
}

ERROR_STATUS = {
    "VALIDATION_ERROR": 400,
    "UNAUTHORIZED": 401,
    "FORBIDDEN": 403,
    "NOT_FOUND": 404,
    "CONFLICT": 409,
    "VEHICLE_REJECTED": 409,
    "VEHICLE_OFFLINE": 503,
    "IOTDA_TIMEOUT": 504,
    "IOTDA_ERROR": 502,
    "INTERNAL_ERROR": 500,
}


class ApiError(Exception):
    def __init__(
        self,
        code: str,
        message: str | None = None,
        details: dict[str, Any] | None = None,
        status_code: int | None = None,
    ) -> None:
        super().__init__(message or ERROR_MESSAGES.get(code, code))
        self.code = code
        self.message = message or ERROR_MESSAGES.get(code, code)
        self.details = details
        self.status_code = status_code or ERROR_STATUS.get(code, 500)


def error_body(code: str, message: str, details: dict[str, Any] | None = None) -> dict[str, Any]:
    body: dict[str, Any] = {"code": code, "message": message}
    if details is not None:
        body["details"] = details
    return {"error": body}


def error_response(
    code: str,
    message: str | None = None,
    details: dict[str, Any] | None = None,
    status_code: int | None = None,
) -> JSONResponse:
    resolved_message = message or ERROR_MESSAGES.get(code, code)
    status = status_code or ERROR_STATUS.get(code, 500)
    return JSONResponse(
        status_code=status,
        content=error_body(code, resolved_message, details),
    )


def validation_error(field: str | None, reason: str) -> ApiError:
    details: dict[str, Any] = {}
    if field is not None:
        details["field"] = field
    details["reason"] = reason
    return ApiError("VALIDATION_ERROR", "请求参数不合法", details)
