from __future__ import annotations

import contextlib
import functools
import http.server
import signal
import subprocess
import threading
import time
from pathlib import Path
from typing import Any

from .device import adb_cmd


class _QuietHandler(http.server.SimpleHTTPRequestHandler):
    def log_message(self, format: str, *args: Any) -> None:
        return


def serve_fixtures(serial: str, port: int, fixture_dir: Path, max_seconds: float) -> dict[str, Any]:
    if not fixture_dir.is_dir():
        raise FileNotFoundError(f"Fixture directory not found: {fixture_dir}")
    handler = functools.partial(_QuietHandler, directory=str(fixture_dir))
    httpd = http.server.ThreadingHTTPServer(("127.0.0.1", port), handler)
    stop_event = threading.Event()

    def _stop(signum: int | None = None, frame: Any = None) -> None:
        stop_event.set()
        threading.Thread(target=httpd.shutdown, daemon=True).start()

    old_sigint = signal.signal(signal.SIGINT, _stop)
    old_sigterm = signal.signal(signal.SIGTERM, _stop)
    subprocess.run(adb_cmd(serial, "reverse", f"tcp:{port}", f"tcp:{port}"), check=True, capture_output=True, text=True)
    timer = threading.Timer(max_seconds, _stop)
    timer.daemon = True
    timer.start()
    started = time.monotonic()
    try:
        httpd.serve_forever(poll_interval=0.25)
    finally:
        timer.cancel()
        httpd.server_close()
        with contextlib.suppress(Exception):
            subprocess.run(adb_cmd(serial, "reverse", "--remove", f"tcp:{port}"), check=False, capture_output=True, text=True)
        signal.signal(signal.SIGINT, old_sigint)
        signal.signal(signal.SIGTERM, old_sigterm)
    return {"port": port, "fixtureDir": str(fixture_dir), "elapsedSeconds": round(time.monotonic() - started, 2)}
