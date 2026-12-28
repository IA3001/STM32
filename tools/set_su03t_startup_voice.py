"""Generate a new SU-03T product export with a custom startup announcement."""

from __future__ import annotations

import argparse
import copy
import json
import time
from pathlib import Path


NESTED_JSON_FIELDS = (
    "signal",
    "wakeup",
    "cmd",
    "acoustic_mode",
    "custom_voice",
    "other_config",
    "action_config",
    "pin_config",
    "optimize_config",
    "var_config",
    "study_config",
    "audio_config",
    "help_config",
    "ext_config",
    "pin_config_ext",
    "comm_config",
)


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Add a SU-03T startup voice version to an exported product file."
    )
    parser.add_argument("--base", required=True, type=Path, help="Base SU-03T export JSON")
    parser.add_argument("--patch", required=True, type=Path, help="Startup voice patch JSON")
    parser.add_argument("--output", required=True, type=Path, help="Generated export JSON")
    return parser.parse_args()


def load_json(path: Path) -> dict:
    with path.open("r", encoding="utf-8") as stream:
        value = json.load(stream)
    if not isinstance(value, dict):
        raise ValueError(f"{path} must contain a JSON object")
    return value


def validate_export(product: dict) -> None:
    if product.get("_module_name_") != "SU-03T":
        raise ValueError("the export is not a SU-03T product")

    versions = product.get("_ver_list")
    if not isinstance(versions, list) or not versions:
        raise ValueError("the export has no product versions")

    for index, version in enumerate(versions):
        if not isinstance(version, dict):
            raise ValueError(f"version {index} is not an object")
        for field in NESTED_JSON_FIELDS:
            value = version.get(field)
            if isinstance(value, str) and value:
                try:
                    json.loads(value)
                except json.JSONDecodeError as error:
                    raise ValueError(
                        f"version {index} field {field} is not nested JSON"
                    ) from error


def generate(base: dict, patch: dict) -> dict:
    validate_export(base)

    versions = base["_ver_list"]
    base_version = versions[0]
    base_version_name = base_version.get("version")
    if patch.get("base_version") != base_version_name:
        raise ValueError(
            "patch base_version does not match the newest export version "
            f"({base_version_name})"
        )

    version_name = patch.get("version")
    version_description = patch.get("version_describe")
    startup_voice = patch.get("startup_voice")
    if not isinstance(version_name, str) or not version_name:
        raise ValueError("patch version must be a non-empty string")
    if any(version.get("version") == version_name for version in versions):
        raise ValueError(f"version {version_name} already exists")
    if not isinstance(version_description, str) or not version_description:
        raise ValueError("patch version_describe must be a non-empty string")
    if not isinstance(startup_voice, dict):
        raise ValueError("patch startup_voice must be an object")

    text = startup_voice.get("text")
    if startup_voice.get("welcome") != "custom" or not isinstance(text, str) or not text:
        raise ValueError("startup_voice must define welcome=custom and a non-empty text")

    generated = copy.deepcopy(base)
    new_version = copy.deepcopy(base_version)
    new_version["id"] = 0
    new_version["version"] = version_name
    new_version["version_describe"] = version_description
    new_version["base_id"] = base_version.get("id")
    new_version["create_time"] = int(time.time())

    other_config = json.loads(new_version.get("other_config", "{}"))
    other_config["welcome"] = "custom"
    other_config["text"] = text
    new_version["other_config"] = json.dumps(
        other_config, ensure_ascii=False, separators=(",", ":")
    )

    generated["_ver_list"].insert(0, new_version)
    validate_export(generated)
    return generated


def main() -> None:
    args = parse_args()
    base = load_json(args.base)
    patch = load_json(args.patch)
    generated = generate(base, patch)

    args.output.parent.mkdir(parents=True, exist_ok=True)
    temporary_output = args.output.with_suffix(args.output.suffix + ".tmp")
    with temporary_output.open("w", encoding="utf-8", newline="") as stream:
        json.dump(generated, stream, ensure_ascii=False, separators=(",", ":"))
        stream.write("\n")
    temporary_output.replace(args.output)

    print(f"generated {args.output}")
    print(f"version {generated['_ver_list'][0]['version']}")
    print(f"startup voice {json.loads(generated['_ver_list'][0]['other_config'])['text']}")


if __name__ == "__main__":
    main()
