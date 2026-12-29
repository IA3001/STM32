"""矿卡 CAN 模拟器的命令行和本地网页入口。"""

import argparse
from functools import partial
from http import HTTPStatus
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import sys

from hardware import find_stm32_port
from simulator import ACTUATOR_MODES, Truck


WEB_DIST = Path(__file__).resolve().parents[3] / "3-Vue" / "dist"
HOLD_API = "/api/can/hold/"


class TruckPage(SimpleHTTPRequestHandler):
    extensions_map = {**SimpleHTTPRequestHandler.extensions_map, ".js": "text/javascript"}

    def __init__(self, *args, trucks, **kwargs):
        self.trucks = trucks
        super().__init__(*args, directory=str(WEB_DIST), **kwargs)

    def send_json(self, code, body):
        payload = json.dumps(body).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def allow_local_api(self, *, require_origin):
        port = self.server.server_port
        host = self.headers.get("Host")
        origin = self.headers.get("Origin")
        if host in (f"127.0.0.1:{port}", f"localhost:{port}") and (
            origin == f"http://{host}" or (not require_origin and origin is None)
        ):
            return True
        self.send_json(HTTPStatus.FORBIDDEN, {"error": "Open the local simulator page to use the CAN API."})
        return False

    def do_GET(self):
        if self.path == "/api/can/status":
            if not self.allow_local_api(require_origin=False):
                return
            self.send_json(HTTPStatus.OK, {
                "virtual": self.trucks["virtual"].status(),
                "hardware": self.trucks["hardware"].status() if "hardware" in self.trucks else None,
            })
        else:
            if self.path == "/":
                self.path = "/can.html"
            super().do_GET()

    def do_POST(self):
        hold_action = self.path.removeprefix(HOLD_API) if self.path.startswith(HOLD_API) else None
        if (self.path not in ("/api/can/ambient", "/api/can/motion", "/api/can/actuator", "/api/can/buzzer")
                and hold_action not in ("start", "renew", "release", "status")):
            self.send_json(HTTPStatus.NOT_FOUND, {"error": "Unknown command endpoint."})
            return

        if not self.allow_local_api(require_origin=True):
            return

        try:
            length = int(self.headers.get("Content-Length", "0"))
            if self.headers.get_content_type() != "application/json" or not 0 < length <= 256:
                raise ValueError("Expected a short JSON command.")
            command = json.loads(self.rfile.read(length))
            if not isinstance(command, dict):
                raise ValueError("Expected a JSON object.")
            mode = command.get("mode", "virtual")
            if mode not in ("virtual", "hardware"):
                raise ValueError("Expected a virtual or hardware command.")
            if mode not in self.trucks:
                self.send_json(HTTPStatus.SERVICE_UNAVAILABLE, {"error": "The local service has no hardware configuration."})
                return
            truck = self.trucks[mode]
            if hold_action:
                if hold_action == "start":
                    hold = truck.start_hold(command.get("throttle"), command.get("steer"))
                else:
                    hold = truck.update_hold(hold_action, command.get("id"))
                self.send_json(HTTPStatus.OK, hold)
                return
            if self.path == "/api/can/ambient":
                result = truck.set_ambient(command.get("state"))
            elif self.path == "/api/can/motion":
                result = truck.set_motion(*(command.get(field) for field in (
                    "armed", "throttle", "steer", "ttl_100ms",
                )))
            elif self.path == "/api/can/buzzer":
                result = truck.set_buzzer(command.get("enabled"))
            else:
                result = truck.set_actuator(*(command.get(field) for field in (
                    "actuator_mode", "alarm", "speed_limit_pct",
                )))
        except ValueError as error:
            self.send_json(HTTPStatus.BAD_REQUEST, {"error": str(error)})
            return
        except RuntimeError as error:
            self.send_json(HTTPStatus.CONFLICT, {"error": str(error)})
            return

        self.send_json(HTTPStatus.OK if result["ok"] else HTTPStatus.SERVICE_UNAVAILABLE, result)


def add_hardware_options(command):
    command.add_argument("--mode", choices=("virtual", "hardware"), default="virtual")
    command.add_argument("--dll", type=Path, help="Path to ControlCAN.dll (or use CAN_CONTROL_DLL).")
    command.add_argument("--verify-port", help="Require STM32 confirmation over this serial port.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    ambient = commands.add_parser("ambient", help="Run an ambient-light command and print JSON.")
    ambient.add_argument("state", choices=("on", "off"))
    add_hardware_options(ambient)
    motion = commands.add_parser("motion", help="Run a motor command and print JSON.")
    motion.add_argument("armed", choices=("armed", "locked"))
    motion.add_argument("throttle", type=int, help="-100..100 percent")
    motion.add_argument("steer", type=int, help="-100..100 percent")
    motion.add_argument("ttl_100ms", type=int, help="1..20 units of 100 ms")
    add_hardware_options(motion)
    actuator = commands.add_parser("actuator", help="Run an actuator command and print JSON.")
    actuator.add_argument("actuator_mode", choices=ACTUATOR_MODES)
    actuator.add_argument("alarm", choices=("on", "off"))
    actuator.add_argument("speed_limit_pct", type=int, help="20..100 percent")
    add_hardware_options(actuator)
    buzzer = commands.add_parser("buzzer", help="Set the manual buzzer request and print JSON.")
    buzzer.add_argument("state", choices=("on", "off"))
    add_hardware_options(buzzer)
    commands.add_parser("demo", help="Run off/on against one virtual truck and print JSON.")
    commands.add_parser("find-port", help="Find a serial port that emits an STM32 heartbeat.")
    serve = commands.add_parser("serve", help="Serve the built Vue page on localhost.")
    serve.add_argument("--port", type=int, default=8765)
    add_hardware_options(serve)
    args = parser.parse_args()

    if args.command == "find-port":
        port = find_stm32_port()
        if port is None:
            print(json.dumps({"ok": False, "error": "No STM32 heartbeat found."}))
            return 1
        print(json.dumps({"ok": True, "port": port}))
        return 0

    if args.command == "demo":
        truck = Truck()
        steps = [truck.set_ambient("off"), truck.set_ambient("on")]
        print(json.dumps({"ok": True, "steps": steps, "final": truck.status()}))
        return 0

    dll = None
    if args.mode == "hardware":
        configured = args.dll or os.environ.get("CAN_CONTROL_DLL")
        if not configured:
            parser.error("hardware mode requires --dll or CAN_CONTROL_DLL")
        dll = Path(configured)
    elif args.dll or args.verify_port:
        parser.error("--dll and --verify-port require explicit --mode hardware")
    truck = Truck(dll, args.verify_port)

    if args.command != "serve":
        try:
            if args.command == "ambient":
                result = truck.set_ambient(args.state)
            elif args.command == "motion":
                result = truck.set_motion(args.armed == "armed", args.throttle, args.steer, args.ttl_100ms)
            elif args.command == "buzzer":
                result = truck.set_buzzer(args.state == "on")
            else:
                result = truck.set_actuator(args.actuator_mode, args.alarm == "on", args.speed_limit_pct)
        except ValueError as error:
            parser.error(str(error))
        print(json.dumps(result))
        return 0 if result["ok"] else 1

    try:
        if not (WEB_DIST / "can.html").is_file():
            raise RuntimeError("Run npm run build in 3-Vue before starting the web page.")
        trucks = {"virtual": Truck()}
        if dll is not None:
            trucks["hardware"] = truck
        with ThreadingHTTPServer(("127.0.0.1", args.port), partial(TruckPage, trucks=trucks)) as server:
            print(f"CAN simulator ({', '.join(trucks)}) http://127.0.0.1:{server.server_port}/", flush=True)
            server.serve_forever()
    except KeyboardInterrupt:
        return 0
    except (OSError, RuntimeError, OverflowError) as error:
        print(json.dumps({"ok": False, "error": str(error)}), file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
