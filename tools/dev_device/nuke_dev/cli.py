from __future__ import annotations

import argparse
import subprocess
import sys
from pathlib import Path

from . import device, frames, server, snapshot


def _emit(data, as_json: bool) -> None:
    print(device.pretty_json(data) if as_json else device.pretty_json(data))


def _main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="nuke-dev", description="NukeApp-OSS reusable device harness")
    parser.add_argument("--serial", help="Target ADB device serial (defaults to ANDROID_SERIAL or single online device)")
    parser.add_argument("--json", action="store_true", help="Emit JSON output")
    sub = parser.add_subparsers(dest="command", required=True)

    sub.add_parser("doctor", help="Inspect device, host/module/LSPosed versions, focus, and tool readiness")

    p_lock = sub.add_parser("lock", help="Run a command while holding the exclusive device lock")
    p_lock.add_argument("--timeout", type=float, default=60.0)
    p_lock.add_argument("cmd", nargs=argparse.REMAINDER)

    p_install = sub.add_parser("install", help="Validate and install module APK with adb install -r")
    p_install.add_argument("apk", type=Path)
    p_install.add_argument("--snapshot", type=Path, required=True)

    p_snap = sub.add_parser("snapshot", help="Backup, diff, or restore host Nuke state files")
    p_snap.add_argument("action", choices=("backup", "diff", "restore"))
    p_snap.add_argument("dir", type=Path)

    p_srv = sub.add_parser("server", help="Serve local test fixtures over adb reverse with guaranteed teardown")
    p_srv.add_argument("--port", type=int, default=39315)
    p_srv.add_argument("--fixture-dir", type=Path, required=True)
    p_srv.add_argument("--max-seconds", type=float, default=180.0)

    p_watch = sub.add_parser("watch", help="Wait for a matching logcat line with bounded lifetime")
    p_watch.add_argument("--tag")
    p_watch.add_argument("--source", choices=("logcat", "lsposed"), default="logcat")
    p_watch.add_argument("--since", help="Device local ISO timestamp for an LSPosed run")
    p_watch.add_argument("--pid", type=int)
    p_watch.add_argument("--process", default=device.HOST_PACKAGE)
    p_watch.add_argument("--generation", type=int)
    p_watch.add_argument("--match", required=True)
    p_watch.add_argument("--timeout", type=float, default=15.0)

    p_ui = sub.add_parser("ui", help="Compact UIAutomator2 actions")
    ui_sub = p_ui.add_subparsers(dest="ui_action", required=True)
    ui_sub.add_parser("focus")
    p_dump = ui_sub.add_parser("dump-compact")
    p_dump.add_argument("--max-nodes", type=int, default=80)
    p_wait = ui_sub.add_parser("wait")
    p_wait.add_argument("--text")
    p_wait.add_argument("--id")
    p_wait.add_argument("--timeout", type=float, default=10.0)
    p_tap = ui_sub.add_parser("tap")
    p_tap.add_argument("--text")
    p_tap.add_argument("--id")
    p_tap.add_argument("--package", required=True)
    p_swipe = ui_sub.add_parser("swipe")
    p_swipe.add_argument("x1", type=float)
    p_swipe.add_argument("y1", type=float)
    p_swipe.add_argument("x2", type=float)
    p_swipe.add_argument("y2", type=float)
    p_swipe.add_argument("--duration", type=float, default=0.22)
    p_swipe.add_argument("--package", required=True)
    p_swipe.add_argument("--text")
    p_swipe.add_argument("--id")
    p_back = ui_sub.add_parser("back")
    p_back.add_argument("--package", required=True)

    p_frames = sub.add_parser("trace-frames", help="Capture frame timing percentiles and optional Perfetto trace")
    p_frames.add_argument("--swipes", type=int, default=10)
    p_frames.add_argument("--out", type=Path)
    p_frames.add_argument("--no-perfetto", action="store_true")
    p_frames.add_argument("--text", help="Visible scene anchor text")
    p_frames.add_argument("--id", help="Visible scene anchor resource ID")

    p_maestro = sub.add_parser("maestro", help="Run a Maestro YAML flow on the target device")
    p_maestro.add_argument("flow", type=Path)

    p_clean = sub.add_parser("cleanup", help="Remove adb reverse ports and /sdcard/NukeDev* temp dirs")
    p_clean.add_argument("--port", type=int, action="append", default=[])
    p_clean.add_argument("--temp-dir", action="append", default=[])
    p_clean.add_argument("--run-id")
    sub.add_parser("temp-dir", help="Create and register a temporary device directory")

    args = parser.parse_args(argv)
    serial = device.resolve_serial(args.serial)

    if args.command == "doctor":
        _emit(device.doctor(serial), args.json)
        return 0
    if args.command == "lock":
        cmd = args.cmd[1:] if args.cmd and args.cmd[0] == "--" else args.cmd
        if not cmd:
            parser.error("lock requires a command after --")
        with device.device_lock(serial, timeout=args.timeout, session=True) as env:
            return subprocess.run(cmd, env=env).returncode
    if args.command == "install":
        with device.device_lock(serial, timeout=60):
            _emit(device.install_apk(serial, args.apk, args.snapshot), args.json)
        return 0
    if args.command == "snapshot":
        with device.device_lock(serial, timeout=60):
            if args.action == "backup":
                _emit(snapshot.backup(serial, args.dir), args.json)
            elif args.action == "diff":
                res = snapshot.diff(serial, args.dir)
                _emit(res, args.json)
                return 0 if res["matches"] and res["apkMatches"] else 1
            else:
                _emit(snapshot.restore(serial, args.dir), args.json)
        return 0
    if args.command == "server":
        _emit(server.serve_fixtures(serial, args.port, args.fixture_dir, args.max_seconds), args.json)
        return 0
    if args.command == "watch":
        res = (device.watch_lsposed(serial, args.match, args.timeout, args.since, args.pid, args.process, args.generation)
               if args.source == "lsposed" else device.watch_logcat(serial, args.tag, args.match, args.timeout))
        _emit(res, args.json)
        return 0 if res["matched"] else 1
    if args.command == "ui":
        if args.ui_action == "focus":
            _emit({"focus": device.current_focus(serial)}, args.json)
            return 0
        if args.ui_action == "dump-compact":
            _emit({"nodes": device.dump_compact(serial, args.max_nodes)}, args.json)
            return 0
        if args.ui_action == "wait":
            if not (args.id or args.text):
                parser.error("wait requires --text or --id")
            d = device.connect_u2(serial)
            sel = d(resourceId=args.id) if args.id else d(text=args.text)
            ok = sel.wait(timeout=args.timeout)
            _emit({"found": bool(ok)}, args.json)
            return 0 if ok else 1
        with device.device_lock(serial, timeout=60):
            if args.ui_action == "tap":
                _emit(device.tap(serial, args.package, args.text, args.id), args.json)
            elif args.ui_action == "swipe":
                device.swipe(serial, args.package, args.text, args.id, (args.x1, args.y1, args.x2, args.y2), args.duration)
                _emit({"swiped": True}, args.json)
            else:
                device.require_focus(serial, args.package)
                device.connect_u2(serial).press("back")
                _emit({"back": True}, args.json)
        return 0
    if args.command == "trace-frames":
        with device.device_lock(serial, timeout=60):
            res = frames.trace_frames(serial, args.swipes, args.out, use_perfetto=not args.no_perfetto, anchor_text=args.text, anchor_id=args.id)
            _emit(res, args.json)
        return 0 if res["valid"] else 1
    if args.command == "maestro":
        with device.device_lock(serial, timeout=60):
            res = device.run_maestro(serial, args.flow)
            _emit(res, args.json)
            return res["exitCode"]
    if args.command == "cleanup":
        with device.device_lock(serial, timeout=60):
            _emit(device.cleanup(serial, args.port, args.temp_dir, args.run_id), args.json)
        return 0
    if args.command == "temp-dir":
        with device.device_lock(serial, timeout=60):
            run_id = device.resource_run_id()
            _emit({"runId": run_id, "path": device.create_temp_dir(serial, run_id)}, args.json)
        return 0
    return 1


def main(argv: list[str] | None = None) -> int:
    try:
        return _main(argv)
    except subprocess.TimeoutExpired:
        _emit({"status": "timeout", "reason": "A device or local tool exceeded its deadline"}, True)
    except subprocess.CalledProcessError as error:
        detail = str(error.stderr or "").lower()
        disconnected = any(marker in detail for marker in ("device offline", "no devices", "device not found", "device disconnected"))
        _emit({"status": "disconnected" if disconnected else "operation_failed", "exitCode": error.returncode}, True)
    except (AssertionError, RuntimeError, ValueError, OSError) as error:
        _emit({"status": "operation_failed", "type": type(error).__name__, "reason": str(error)[:300]}, True)
    return 1


if __name__ == "__main__":
    sys.exit(main())
