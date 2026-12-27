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


def require_command_confirmation(outcome: Any, truck_id: str, command_name: str) -> None:
    if outcome.status in ("applied", "confirmed") and type(outcome.result_code) is int and outcome.result_code == 0:
        return
    if outcome.status == "rejected":
        raise ApiError(
            "VEHICLE_REJECTED",
            details={
                "command_name": command_name,
                "result_code": outcome.result_code,
                "response": outcome.response_paras,
            },
        )
    if outcome.status == "failed":
        raise _upstream_error(outcome, truck_id, command_name)
    raise ApiError("IOTDA_ERROR", "没有收到已确认的设备回执", {"command_name": command_name})


def _upstream_error(outcome: Any, truck_id: str, command_name: str) -> ApiError:
    code = outcome.error_code or "IOTDA_ERROR"
    if code == "VEHICLE_OFFLINE":
        return ApiError(
            "VEHICLE_OFFLINE",
            "设备离线，命令未送达",
            {
                "truck_id": truck_id,
                "device_id": outcome.device_id,
                "iotda_error_code": outcome.iotda_code,
            },
        )
    if code == "IOTDA_TIMEOUT":
        details: dict[str, Any] = {"command_name": command_name}
        if outcome.iotda_code:
            details["iotda_error_code"] = outcome.iotda_code
        if outcome.cause:
            details["cause"] = outcome.cause
        return ApiError("IOTDA_TIMEOUT", "设备在 20 秒内没有回执" if outcome.iotda_code else "IoTDA 请求超时", details)
    if code == "UNAUTHORIZED":
        return ApiError(
            "UNAUTHORIZED",
            "IoTDA 凭据无效或已过期，请重新导入",
            {"http_status": 401, "operation": outcome.operation},
        )
    if code == "FORBIDDEN":
        return ApiError(
            "FORBIDDEN",
            "IoTDA 拒绝访问：IAM 身份缺少命令下发权限",
            {"http_status": 403, "operation": outcome.operation},
        )
    if code == "NOT_FOUND":
        return ApiError(
            "NOT_FOUND",
            "IoTDA 设备 ID 不存在",
            {"http_status": 404, "operation": outcome.operation},
        )
    details: dict[str, Any] = {"operation": outcome.operation, "cause": outcome.cause or outcome.iotda_code or code}
    if outcome.http_status is not None:
        details["http_status"] = outcome.http_status
    if outcome.iotda_code:
        details["iotda_error_code"] = outcome.iotda_code
    return ApiError("IOTDA_ERROR", "IoTDA 请求失败", details)
