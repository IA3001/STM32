"""Single-process, loopback-only demo of the built dashboard and simulated trucks."""
import argparse
import asyncio
import socket
import webbrowser
from pathlib import Path

import uvicorn
from fastapi.staticfiles import StaticFiles

from twin_server.app import create_app
from twin_server.config import parse_config

DIST = Path(__file__).resolve().parents[3] / "dist"


def demo_app():
    if not (DIST / "fleet.html").is_file():
        raise RuntimeError("Run npm run build in 3-Vue before starting the demo")
    # Never load the operator's TWIN_CONFIG, local credentials or drive settings.
    app = create_app(config=parse_config({"mode": "mock"}))
    app.mount("/", StaticFiles(directory=DIST, html=True), name="dashboard")
    return app


async def serve(port: int, open_browser: bool):
    server = uvicorn.Server(uvicorn.Config(demo_app(), host="127.0.0.1", port=port))
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", port))
        url = f"http://127.0.0.1:{listener.getsockname()[1]}/fleet.html"
        task = asyncio.create_task(server.serve(sockets=[listener]))
        while not server.started and not task.done():
            await asyncio.sleep(0.05)
        if server.started:
            print(f"SmartMine | Mock | {url} | Ctrl+C to stop", flush=True)
            if open_browser:
                await asyncio.to_thread(webbrowser.open, url)
        await task


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=5189, help="0 selects an available port")
    parser.add_argument("--no-browser", action="store_true")
    args = parser.parse_args()
    try:
        asyncio.run(serve(args.port, not args.no_browser))
    except KeyboardInterrupt:
        pass
    except OSError as exc:
        parser.exit(1, f"Could not bind to port {args.port}: {exc}. Try --port 0.\n")
