# /// script
# requires-python = ">=3.11"
# dependencies = ["httpx==0.28.1", "pywin32==311"]
# ///
"""Get an IAM token from process environment and store it with Windows DPAPI."""

from __future__ import annotations

import argparse
import os
import tempfile
from pathlib import Path

import httpx
import win32crypt


def required(name: str) -> str:
    value = os.environ.get(name, "").strip()
    if not value:
        raise SystemExit(f"Missing environment value: {name}")
    return value


def request_token() -> str:
    account = required("HUAWEI_CLOUD_ACCOUNT")
    username = required("HUAWEI_IAM_USERNAME")
    password = required("HUAWEI_IAM_PASSWORD")
    region = os.environ.get("HUAWEI_IAM_REGION", "cn-north-4").strip() or "cn-north-4"
    project_id = os.environ.get("IOTDA_PROJECT_ID", "").strip()
    project_name = os.environ.get("HUAWEI_IAM_PROJECT_NAME", "").strip() or region
    scope = {"project": {"id": project_id}} if project_id else {"project": {"name": project_name}}
    body = {
        "auth": {
            "identity": {
                "methods": ["password"],
                "password": {
                    "user": {"domain": {"name": account}, "name": username, "password": password}
                },
            },
            "scope": scope,
        }
    }
    endpoint = f"https://iam.{region}.myhuaweicloud.com/v3/auth/tokens"
    try:
        response = httpx.post(endpoint, params={"nocatalog": "true"}, json=body, timeout=20)
    except httpx.RequestError:
        raise SystemExit("Could not reach Huawei Cloud IAM.") from None
    if response.status_code != 201:
        raise SystemExit(f"Huawei Cloud IAM rejected the login (HTTP {response.status_code}).")
    token = response.headers.get("X-Subject-Token", "").strip()
    if not token or any(character.isspace() for character in token):
        raise SystemExit("Huawei Cloud IAM did not return a valid X-Subject-Token.")
    return token


def save_token(token: str, target: Path) -> None:
    encrypted = win32crypt.CryptProtectData(
        token.encode("utf-8"), "Codex Huawei Cloud ROMA IoTDA", None, None, None, 1
    )
    target.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=target.parent, delete=False) as file:
        temporary = Path(file.name)
    try:
        temporary.write_bytes(encrypted)
        os.replace(temporary, target)
    finally:
        temporary.unlink(missing_ok=True)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--token-file", type=Path, required=True)
    options = parser.parse_args()
    save_token(request_token(), options.token_file)
    print("IAM token saved for this Windows user.")


if __name__ == "__main__":
    main()
