# /// script
# requires-python = ">=3.11"
# dependencies = ["httpx==0.28.1", "huaweicloudsdkiotda==3.1.228", "mcp==2.4.1"]
# ///
"""脱敏的华为云 IoTDA MCP 服务端。

真实配置通过 IOTDA_MCP_CONFIG 或环境变量提供，不在代码中保存账号、Token、设备密钥或本机路径。
"""

import base64
import binascii
import json
import os
import re
from pathlib import Path
from typing import Any
from urllib.parse import quote, urlsplit

import httpx
import huaweicloudsdkiotda.v5 as iotda
from mcp.server.mcpserver import MCPServer

CONFIG_KEYS = {"endpoint", "project_id", "instance_id", "product_id", "token_file"}
mcp = MCPServer(
    "SmartMine Huawei Cloud IoTDA",
    instructions=(
        "Use list_apis and get_api before call_api. Queries are allowed for diagnosis. "
        "Only call mutations or device commands when the user explicitly requests them."
    ),
)


def load_config() -> dict[str, str]:
    config: dict[str, str] = {}
    config_path = os.environ.get("IOTDA_MCP_CONFIG")
    if config_path:
        path = Path(config_path).expanduser()
        config.update({str(k): str(v) for k, v in json.loads(path.read_text(encoding="utf-8")).items()})
    env_map = {
        "endpoint": "IOTDA_APP_ENDPOINT",
        "project_id": "IOTDA_PROJECT_ID",
        "instance_id": "IOTDA_INSTANCE_ID",
        "product_id": "IOTDA_PRODUCT_ID",
        "token_file": "IOTDA_TOKEN_FILE",
    }
    for key, env_name in env_map.items():
        if os.environ.get(env_name):
            config[key] = os.environ[env_name]
    missing = [key for key in ("endpoint", "project_id", "instance_id", "token_file") if not config.get(key)]
    if missing:
        raise RuntimeError("Missing IoTDA configuration: " + ", ".join(missing))
    endpoint = config["endpoint"]
    if "://" not in endpoint:
        endpoint = "https://" + endpoint
    parsed = urlsplit(endpoint)
    if (
        parsed.scheme != "https"
        or not re.fullmatch(r"[a-z0-9.-]+\.myhuaweicloud\.com", parsed.netloc)
        or parsed.path not in {"", "/"}
        or parsed.query
        or parsed.fragment
    ):
        raise RuntimeError("endpoint must be an https *.myhuaweicloud.com host without a path")
    config["endpoint"] = f"https://{parsed.netloc}"
    if not re.fullmatch(r"[0-9a-fA-F]{1,32}", config["project_id"]):
        raise RuntimeError("project_id has an invalid format")
    if not re.fullmatch(r"[0-9a-fA-F-]{1,36}", config["instance_id"]):
        raise RuntimeError("instance_id has an invalid format")
    return config


def token(config: dict[str, str]) -> str:
    value = Path(config["token_file"]).expanduser().read_text(encoding="utf-8").strip()
    if not value or any(char.isspace() for char in value):
        raise RuntimeError("token_file must contain one non-empty X-Auth-Token value")
    return value


def endpoints():
    suffix = "_http_info"
    operations = {}
    for name in dir(iotda.IoTDAClient):
        if not name.startswith("_") or not name.endswith(suffix):
            continue
        api = "".join(part.title() for part in name[1:-len(suffix)].split("_"))
        operations[api] = (getattr(iotda, api + "Request"), getattr(iotda.IoTDAClient, name))
    return operations


OPERATIONS = endpoints()


def prepare_request(api: str, params: dict[str, Any], project: str, instance: str):
    if api not in OPERATIONS:
        raise ValueError(f"IoTDA API {api} was not found. Use list_apis first.")
    model, build = OPERATIONS[api]
    arguments = {field: params[name] for field, name in model.attribute_map.items() if name in params}
    arguments.update({field: params[field] for field in model.openapi_types if field in params})
    allowed = model.openapi_types.keys() | set(model.attribute_map.values()) | {"project_id"}
    unknown = params.keys() - allowed
    if unknown:
        raise ValueError(f"Unknown parameters for {api}: {', '.join(sorted(unknown))}")
    if "instance_id" in model.openapi_types:
        arguments["instance_id"] = instance
    for field, value in arguments.items():
        expected = {"str": str, "int": int, "bool": bool}.get(model.openapi_types[field])
        if expected and value is not None and type(value) is not expected:
            raise ValueError(f"{field} expects {expected.__name__}")
    request = build(model(**arguments))
    resource = request["resource_path"]
    if not resource.startswith("/v5/iot/{project_id}/"):
        raise ValueError(f"{api} requires a different IoTDA endpoint")
    path_values = {**request["path_params"], "project_id": project}
    for name in re.findall(r"\{([^}]+)\}", resource):
        value = path_values.get(name)
        if not isinstance(value, str) or not value or re.search(r"[/\\\x00-\x1f]", value) or value in {".", ".."}:
            raise ValueError(f"Expected a resource identifier for {name}")
        path_values[name] = quote(value, safe="")
    path = resource.format_map(path_values)
    headers = {name: str(value) for name, value in request["header_params"].items() if value is not None}
    query = [(name, value) for name, value in request["query_params"] if value is not None]
    body = request["body"]
    files = None
    if headers.get("Content-Type") == "multipart/form-data":
        upload = body.get("file") if isinstance(body, dict) else None
        if not isinstance(upload, dict) or not isinstance(upload.get("name"), str) or not isinstance(upload.get("base64"), str):
            raise ValueError("Pass body.file with name and base64 fields")
        try:
            data = base64.b64decode(upload["base64"], validate=True)
        except (ValueError, binascii.Error):
            raise ValueError("Invalid base64 for body.file") from None
        files = {"file": (upload["name"], data, "application/octet-stream")}
        del headers["Content-Type"]
        body = None
    return request["method"], path, query, body, headers, files


@mcp.tool()
def list_apis(search: str | None = None, limit: int = 30, offset: int = 0) -> dict[str, Any]:
    """Search the installed IoTDA SDK API catalog by English name."""
    needle = (search or "").casefold()
    items = []
    for name, (model, build) in OPERATIONS.items():
        if needle in name.casefold():
            items.append({"name": name, "method": build(model())[
                "method"], "summary": "IoTDA SDK operation"})
    limit = max(1, min(limit, 100))
    offset = max(offset, 0)
    return {"total": len(items), "offset": offset, "limit": limit, "apis": items[offset:offset + limit]}


@mcp.tool()
def get_api(api: str) -> dict[str, Any]:
    """Read one IoTDA operation and its top-level request fields."""
    if api not in OPERATIONS:
        return {"ok": False, "reason": "Use list_apis to find the SDK API name."}
    model, build = OPERATIONS[api]
    request = build(model())
    fields = [{"name": model.attribute_map[field], "type": kind}
              for field, kind in model.openapi_types.items() if field != "instance_id"]
    return {"ok": True, "api": api, "method": request["method"],
            "path": request["resource_path"], "parameters": fields}


@mcp.tool()
def call_api(api: str, params: dict[str, Any] | None = None) -> dict[str, Any]:
    """Call an IoTDA API using local configuration and token."""
    config = load_config()
    method, path, query, body, headers, files = prepare_request(
        api, params or {}, config["project_id"], config["instance_id"]
    )
    headers["X-Auth-Token"] = token(config)
    headers["Instance-Id"] = config["instance_id"]
    try:
        with httpx.Client(base_url=config["endpoint"], headers=headers, timeout=20) as client:
            response = client.request(method, path, params=query, json=body, files=files)
    except httpx.RequestError as exc:
        raise RuntimeError(f"IoTDA request failed: {exc.__class__.__name__}") from None
    try:
        payload = response.json()
    except ValueError:
        payload = {"text": response.text[:2000]}
    return {"status_code": response.status_code, "ok": response.is_success, "response": payload}


if __name__ == "__main__":
    mcp.run(transport="stdio")\n