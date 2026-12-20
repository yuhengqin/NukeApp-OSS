from __future__ import annotations

import functools
import http.server
import signal
import threading
import time
from pathlib import Path
from typing import Any

from . import device


class _QuietHandler(http.server.SimpleHTTPRequestHandler):
    def log_message(self, format: str, *args: Any) -> None:
        return


def serve_fixtures(serial: str, port: int, fixture_dir: Path, max_seconds: float) -> dict[str, Any]:
    if not fixture_dir.is_dir():
        raise FileNotFoundError(f"Fixture directory not found: {fixture_dir}")
    handler = functools.partial(_QuietHandler, directory=str(fixture_dir))
    httpd = http.server.ThreadingHTTPServer(("127.0.0.1", port), handler)
    def _stop(signum: int | None = None, frame: Any = None) -> None:
        threading.Thread(target=httpd.shutdown, daemon=True).start()

    old_sigint = signal.signal(signal.SIGINT, _stop)
    old_sigterm = signal.signal(signal.SIGTERM, _stop)
    run_id = device.resource_run_id()
    timer = threading.Timer(max_seconds, _stop)
    timer.daemon = True
    started = time.monotonic()
    registered = False
    try:
        with device.device_lock(serial, timeout=60):
            device.register_reverse(serial, port, run_id)
            registered = True
        timer.start()
        httpd.serve_forever(poll_interval=0.25)
    finally:
        timer.cancel()
        httpd.server_close()
        signal.signal(signal.SIGINT, old_sigint)
        signal.signal(signal.SIGTERM, old_sigterm)
        if registered:
            with device.device_lock(serial, timeout=60):
                device.cleanup(serial, [port], [], run_id)
    return {"port": port, "runId": run_id, "elapsedSeconds": round(time.monotonic() - started, 2)}
