#!/usr/bin/env python3
"""Validate the checked-in SU-03T command-feedback export structure."""

import json
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
CONFIG_PATH = ROOT / "docs" / "语音板开发SU03T" / "智慧矿卡车载命令结果反馈.json"
EXPECTED_EVENTS = [
    ("motor_lock", "动力已锁定"),
    ("motor_unlock", "动力已解锁"),
    ("ambient_on", "氛围灯已开启"),
    ("ambient_off", "氛围灯已关闭"),
    ("load_start", "装料动作已开始"),
    ("dump_start", "卸料动作已开始"),
    ("actuator_stop", "装卸动作已停止"),
    ("policy_updated", "车辆策略已更新"),
    ("buzzer_on", "蜂鸣器已开启"),
    ("buzzer_off", "蜂鸣器已关闭"),
    ("drive_applied", "控制权操作已执行"),
    ("cmd_rejected", "车辆拒绝执行命令"),
    ("safe_hold_on", "安全联锁已触发，车辆已停车"),
    ("safe_hold_off", "安全联锁已解除，动力仍保持锁定"),
]
SENSITIVE_MARKERS = ("appkey", "secret", "token", "password", "credential", "download_url")


def decode_section(version, name):
    value = version[name]
    return json.loads(value) if isinstance(value, str) else value


def validate_no_credentials(value, path="root"):
    if isinstance(value, dict):
        for key, item in value.items():
            normalized_key = key.lower()
            is_sensitive = any(marker in normalized_key for marker in SENSITIVE_MARKERS)
            is_sensitive = is_sensitive or normalized_key == "sign" or normalized_key.endswith("_sign")
            if is_sensitive and item not in ("", None):
                raise ValueError(f"credential-like field at {path}.{key} must be empty")
            validate_no_credentials(item, f"{path}.{key}")
    elif isinstance(value, list):
        for index, item in enumerate(value):
            validate_no_credentials(item, f"{path}[{index}]")
    elif isinstance(value, str) and value[:1] in ("{", "["):
        try:
            validate_no_credentials(json.loads(value), f"{path}[json-string]")
        except json.JSONDecodeError:
            pass


def main():
    config = json.loads(CONFIG_PATH.read_text(encoding="utf-8"))
    if config.get("_module_name_") != "SU-03T":
        raise ValueError("configuration module must be SU-03T")
    if len(config.get("_ver_list", [])) != 1:
        raise ValueError("configuration must contain one feedback version")

    version = config["_ver_list"][0]
    commands = decode_section(version, "cmd").get("cmdWord", [])
    actions = decode_section(version, "action_config")
    if len(commands) != len(EXPECTED_EVENTS) or len(actions) != len(EXPECTED_EVENTS):
        raise ValueError("command and action counts must match the feedback map")

    for message_number, ((name, phrase), command, action) in enumerate(
        zip(EXPECTED_EVENTS, commands, actions), start=1
    ):
        if command.get("action") != name or action.get("action") != name:
            raise ValueError(f"message {message_number} command/action names do not match")
        if command.get("isCMD") is not False or command.get("trigger") != ["uart_in"]:
            raise ValueError(f"message {message_number} must only be UART-triggered")

        trigger = action.get("trigger_items", [{}])[0]
        uart = trigger.get("params", {}).get("uart_in", {})
        if trigger.get("triggerType") != "uart_in" or uart.get("portName") != "UART1_RX":
            raise ValueError(f"message {message_number} must use UART1_RX")
        if uart.get("msgno") != message_number or uart.get("param") != []:
            raise ValueError(f"message {message_number} must match its no-parameter message number")

        controls = action.get("ctrl_items", [])
        if len(controls) != 1 or controls[0].get("actionType") != "play":
            raise ValueError(f"message {message_number} must only play a response")
        content = controls[0].get("voice_content", [])
        if content != [{"type": "text", "value": phrase, "textTips": ""}]:
            raise ValueError(f"message {message_number} has unexpected speech content")

    pins = decode_section(version, "pin_config")
    uart_rx = next((pin for pin in pins if pin.get("function") == "UART1_RX"), None)
    uart_tx = next((pin for pin in pins if pin.get("function") == "UART1_TX"), None)
    if uart_rx is None or uart_tx is None:
        raise ValueError("UART1_RX and UART1_TX must both be configured")
    if uart_rx.get("params", {}).get("rx_head") != "AA 55":
        raise ValueError("UART1_RX header must be AA 55")
    if uart_rx.get("params", {}).get("rx_foot") != "55 AA":
        raise ValueError("UART1_RX footer must be 55 AA")
    tx_params = uart_tx.get("params", {})
    if (tx_params.get("baud_rate"), tx_params.get("data_bits"), tx_params.get("stop_bits"),
            tx_params.get("parity_bits")) != (9600, 8, 1, "none"):
        raise ValueError("SU-03T UART must be configured for 9600 8N1")

    validate_no_credentials(config)
    print(f"SU-03T feedback export valid: {len(EXPECTED_EVENTS)} UART messages, 9600 8N1, no credentials")


if __name__ == "__main__":
    main()
