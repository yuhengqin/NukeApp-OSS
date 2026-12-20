from __future__ import annotations

import contextlib
import fcntl
import hashlib
import json
import os
import re
import subprocess
import time
import uuid
from pathlib import Path
from typing import Any, Iterator

HOST_PACKAGE = "com.ss.android.ugc.aweme"
MODULE_PACKAGE = "io.github.nuke.oss"
LSPOSED_PACKAGE = "org.lsposed.manager"
LOCK_ENV = "NUKE_DEV_SESSION"


def resolve_serial(explicit: str | None = None) -> str:
    serial = explicit or os.environ.get("ANDROID_SERIAL", "").strip()
    if serial:
        return serial
    out = subprocess.check_output(["adb", "devices"], text=True)
    devices = [
        line.split()[0]
        for line in out.splitlines()[1:]
        if line.strip() and line.split()[1] == "device"
    ]
    if len(devices) != 1:
        raise RuntimeError(f"Expected 1 online adb device, found {devices}; pass --serial or ANDROID_SERIAL")
    return devices[0]


def adb_cmd(serial: str, *args: str) -> list[str]:
    return ["adb", "-s", serial, *args]


def adb_shell(serial: str, script: str, check: bool = True, timeout: int = 30) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        adb_cmd(serial, "shell", script),
        capture_output=True,
        text=True,
        check=check,
        timeout=timeout,
    )


def adb_su(serial: str, script: str, check: bool = True, timeout: int = 30) -> subprocess.CompletedProcess[str]:
    escaped = script.replace("'", "'\"'\"'")
    return adb_shell(serial, f"su -c '{escaped}'", check=check, timeout=timeout)


@contextlib.contextmanager
def _flock(path: Path, deadline: float):
    fh = path.open("a+")
    try:
        while True:
            try:
                fcntl.flock(fh, fcntl.LOCK_EX | fcntl.LOCK_NB)
                break
            except BlockingIOError:
                if time.monotonic() >= deadline:
                    raise RuntimeError(f"Device lock busy: {path}")
                time.sleep(min(0.1, max(0, deadline - time.monotonic())))
        yield fh
    finally:
        with contextlib.suppress(OSError):
            fcntl.flock(fh, fcntl.LOCK_UN)
        fh.close()


def _ancestor(pid: int) -> bool:
    current = os.getppid()
    while current > 1:
        if current == pid:
            return True
        result = subprocess.run(["ps", "-o", "ppid=", "-p", str(current)], capture_output=True, text=True)
        if result.returncode or not result.stdout.strip().isdigit():
            return False
        parent = int(result.stdout.strip())
        if parent == current:
            return False
        current = parent
    return False


def _validate_session(path: Path, serial: str, token: dict) -> None:
    if token.get("serial") != serial or not _ancestor(token.get("pid", -1)):
        raise RuntimeError("Device session belongs to another device or has no live owner ancestor")
    with path.open("r") as fh:
        if json.load(fh) != token:
            raise RuntimeError("Device session metadata no longer matches the active lock")
        try:
            fcntl.flock(fh, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return
        fcntl.flock(fh, fcntl.LOCK_UN)
    raise RuntimeError("Device session owner no longer holds its lock")


@contextlib.contextmanager
def device_lock(serial: str, timeout: float = 0.0, *, session: bool = False) -> Iterator[dict[str, str]]:
    digest = hashlib.sha256(serial.encode()).hexdigest()[:12]
    path = Path(f"/tmp/nukeapp-device-{digest}.lock")
    operation = path.with_suffix(".operation")
    deadline = time.monotonic() + timeout
    inherited = os.environ.get(LOCK_ENV)
    if inherited:
        token = json.loads(inherited)
        _validate_session(path, serial, token)
        if session:
            yield dict(os.environ)
        else:
            with _flock(operation, deadline):
                _validate_session(path, serial, token)
                yield dict(os.environ)
        return
    with _flock(path, deadline) as fh:
        token = {"serial": serial, "pid": os.getpid(), "nonce": uuid.uuid4().hex}
        fh.seek(0)
        fh.truncate()
        json.dump(token, fh)
        fh.flush()
        env = {**os.environ, LOCK_ENV: json.dumps(token)}
        if session:
            yield env
        else:
            with _flock(operation, deadline):
                yield env


def _package_version(serial: str, package: str) -> dict[str, Any]:
    res = adb_shell(serial, f"dumpsys package {package} | grep -E 'versionName|versionCode' | head -n 4", check=False)
    info: dict[str, Any] = {"installed": False, "versionCode": None, "versionName": None}
    for line in res.stdout.splitlines():
        m_code = re.search(r"versionCode=(\d+)", line)
        m_name = re.search(r"versionName=([^\s]+)", line)
        if m_code:
            info["versionCode"] = int(m_code.group(1))
            info["installed"] = True
        if m_name:
            info["versionName"] = m_name.group(1)
            info["installed"] = True
    return info


def current_focus(serial: str) -> str:
    res = adb_shell(serial, "dumpsys window | grep -m1 -E 'mCurrentFocus|mFocusedApp'", check=False)
    return res.stdout.strip()


def doctor(serial: str) -> dict[str, Any]:
    props = adb_shell(
        serial,
        "getprop ro.product.model; getprop ro.build.version.release; getprop ro.build.version.sdk; pidof " + HOST_PACKAGE + " || true",
    ).stdout.splitlines()
    model = props[0].strip() if len(props) > 0 else ""
    release = props[1].strip() if len(props) > 1 else ""
    sdk = int(props[2].strip()) if len(props) > 2 and props[2].strip().isdigit() else None
    host_pid = props[3].strip() if len(props) > 3 else ""
    reverses = subprocess.run(adb_cmd(serial, "reverse", "--list"), capture_output=True, text=True, check=False).stdout.strip()
    u2_ok = False
    try:
        import uiautomator2  # noqa: F401
        u2_ok = True
    except ImportError:
        u2_ok = False
    return {
        "serial": serial,
        "model": model,
        "androidRelease": release,
        "sdk": sdk,
        "host": {**_package_version(serial, HOST_PACKAGE), "pid": host_pid or None},
        "module": _package_version(serial, MODULE_PACKAGE),
        "lsposed": _package_version(serial, LSPOSED_PACKAGE),
        "focus": current_focus(serial),
        "reverse": reverses.splitlines() if reverses else [],
        "uiautomator2Installed": u2_ok,
    }


def verify_apk_before_install(path: Path) -> dict[str, Any]:
    from .apk import identity

    return identity(path, contract=True)


def install_apk(serial: str, path: Path, backup_dir: Path) -> dict[str, Any]:
    from . import apk, snapshot

    original = snapshot.read_backup(serial, backup_dir)["originalApk"]
    # The exact original APK may predate the current project contracts; only its verified snapshot authorizes restoration.
    checked = apk.identity(path) if apk.sha256(path) == original["sha256"] else verify_apk_before_install(path)
    installed = apk.installed_hash(serial)
    if checked["certificates"] != original["certificates"]:
        raise ValueError("APK signing certificate differs from the recoverable original")
    if checked["versionCode"] != original["versionCode"]:
        raise ValueError("Use the installed versionCode for development builds so the original can be reinstalled with adb install -r")
    # Compare the actual currently installed certificate as well, including when several test builds have been installed.
    from tempfile import TemporaryDirectory
    if installed != original["sha256"]:
        with TemporaryDirectory(prefix="nuke-installed-") as temporary:
            current = apk.pull_installed(serial, Path(temporary) / "installed.apk")
        if current["certificates"] != checked["certificates"] or current["versionCode"] != original["versionCode"]:
            raise RuntimeError("Current installation no longer matches the snapshot's recovery contract")
    started = time.monotonic()
    res = subprocess.run(adb_cmd(serial, "install", "-r", str(path)), capture_output=True, text=True, timeout=120)
    if res.returncode != 0 or "Success" not in res.stdout:
        raise RuntimeError(f"adb install -r failed ({res.returncode}): {(res.stdout + res.stderr).strip()}")
    actual = _package_version(serial, MODULE_PACKAGE)
    if (actual["versionCode"], actual["versionName"], apk.installed_hash(serial)) != (
        checked["versionCode"], checked["versionName"], checked["sha256"],
    ):
        raise RuntimeError("Installed package identity differs from the verified APK")
    return {"checked": checked, "installed": actual, "installSeconds": round(time.monotonic() - started, 3)}


def connect_u2(serial: str):
    import uiautomator2 as u2
    return u2.connect(serial)


def dump_compact(serial: str, max_nodes: int = 80) -> list[dict[str, Any]]:
    import xml.etree.ElementTree as ET
    d = connect_u2(serial)
    xml_text = d.dump_hierarchy(compressed=False)
    root = ET.fromstring(xml_text)
    nodes: list[dict[str, Any]] = []
    for elem in root.iter("node"):
        if elem.attrib.get("visible-to-user") == "false":
            continue
        text = (elem.attrib.get("text") or "").strip()
        desc = (elem.attrib.get("content-desc") or "").strip()
        rid = (elem.attrib.get("resource-id") or "").strip()
        clickable = elem.attrib.get("clickable") == "true"
        if not (text or desc or (clickable and rid)):
            continue
        nodes.append({
            "id": rid,
            "text": text[:60],
            "desc": desc[:60],
            "class": elem.attrib.get("class", "").rsplit(".", 1)[-1],
            "bounds": elem.attrib.get("bounds", ""),
            "clickable": clickable,
        })
        if len(nodes) >= max_nodes:
            break
    return nodes


BLOCKED_LABELS = ("点赞", "关注", "发送", "移除", "删除", "like", "follow", "send", "remove", "delete", "digg")


def check_safe_label(label: str | None) -> None:
    if label and any(blocked in label.casefold() for blocked in BLOCKED_LABELS):
        raise PermissionError("Refusing a potentially social or destructive control")


def require_focus(serial: str, package: str) -> str:
    if package not in (MODULE_PACKAGE, HOST_PACKAGE, LSPOSED_PACKAGE, "com.android.documentsui", "com.google.android.documentsui"):
        raise ValueError("UI operation is outside the supported applications")
    focus = current_focus(serial)
    if not re.search(r"(?:^|\s)" + re.escape(package) + r"/[^}\s]+", focus):
        raise RuntimeError("Expected application is not in the foreground")
    return focus


def _target(xml: str, package: str, text: str | None, resource_id: str | None, *, clickable: bool, scrollable: bool = False) -> dict[str, str]:
    import xml.etree.ElementTree as ET

    if not text and not resource_id:
        raise ValueError("Provide a text or resource ID selector")
    root = ET.fromstring(xml)
    parents = {child: parent for parent in root.iter() for child in parent}
    nodes = [node for node in root.iter("node") if node.get("package") == package
             and node.get("visible-to-user") != "false"
             and (not resource_id or node.get("resource-id") == resource_id)
             and (not text or text in (node.get("text"), node.get("content-desc")))]
    if len(nodes) != 1:
        raise RuntimeError(f"Expected a unique visible control, found {len(nodes)}")
    node = nodes[0]
    target = node
    if scrollable:
        ancestor = node
        while ancestor.get("scrollable") != "true" and ancestor in parents:
            ancestor = parents[ancestor]
        if ancestor.get("scrollable") == "true" and ancestor.get("package") == package:
            target = ancestor
    if clickable:
        while target.get("clickable") != "true" and target in parents:
            target = parents[target]
        if target.get("clickable") != "true" or target.get("enabled") != "true" or target.get("package") != package:
            raise RuntimeError("Selected control is not an enabled, clickable target")
        labels = []
        for child in target.iter("node"):
            for key in ("text", "content-desc", "resource-id"):
                check_safe_label(child.get(key))
            labels.extend(child.get(key, "").strip() for key in ("text", "content-desc"))
        if not any(labels):
            raise RuntimeError("Clickable target has no identifiable text or content description")
        x1, y1, x2, y2 = _bounds(target.get("bounds", ""))
        x, y = (x1+x2)//2, (y1+y2)//2
        related = set(target.iter())
        ancestor = target
        overlap_root = root
        while ancestor in parents:
            ancestor = parents[ancestor]
            related.add(ancestor)
            if package in ("com.android.documentsui", "com.google.android.documentsui") and ancestor.get("resource-id", "").endswith(":id/drawer_roots"):
                # DocumentsUI's modal storage-root drawer covers the underlying file list.
                overlap_root = ancestor
        for other in overlap_root.iter("node"):
            if other in related or other.get("clickable") != "true" or other.get("visible-to-user") == "false":
                continue
            try:
                a, b, c, e = _bounds(other.get("bounds", ""))
            except RuntimeError:
                continue
            if a <= x < c and b <= y < e:
                raise RuntimeError("Another clickable control overlaps the target coordinate")
    return {"bounds": target.get("bounds", ""), "text": node.get("text", ""),
            "desc": node.get("content-desc", ""), "id": node.get("resource-id", ""),
            "class": target.get("class", ""), "clickable": target.get("clickable", "")}


def _bounds(value: str) -> tuple[int, int, int, int]:
    match = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", value)
    if not match:
        raise RuntimeError("Invalid visible control bounds")
    x1, y1, x2, y2 = map(int, match.groups())
    if x2 <= x1 or y2 <= y1:
        raise RuntimeError("Control is outside the visible area")
    return x1, y1, x2, y2


def checked_target(serial: str, d, package: str, text: str | None, resource_id: str | None, *, clickable: bool, scrollable: bool = False) -> dict:
    focus = require_focus(serial, package)
    first = _target(d.dump_hierarchy(compressed=False), package, text, resource_id, clickable=clickable, scrollable=scrollable)
    second = _target(d.dump_hierarchy(compressed=False), package, text, resource_id, clickable=clickable, scrollable=scrollable)
    if first != second or require_focus(serial, package) != focus:
        raise RuntimeError("The foreground window or selected control changed before the operation")
    return second


def tap(serial: str, package: str, text: str | None, resource_id: str | None) -> dict:
    d = connect_u2(serial)
    target = checked_target(serial, d, package, text, resource_id, clickable=True)
    x1, y1, x2, y2 = _bounds(target["bounds"])
    d.click((x1+x2)//2, (y1+y2)//2)
    return {"tapped": True, "class": target["class"], "id": target["id"]}


def swipe(serial: str, package: str, text: str | None, resource_id: str | None,
          coordinates: tuple[float, float, float, float], duration: float) -> None:
    d = connect_u2(serial)
    target = checked_target(serial, d, package, text, resource_id, clickable=False, scrollable=True)
    x1, y1, x2, y2 = _bounds(target["bounds"])
    a, b, c, e = coordinates
    if not (x1 <= a < x2 and x1 <= c < x2 and y1 <= b < y2 and y1 <= e < y2 and abs(b-e) >= 80 and abs(a-c) <= 30):
        raise RuntimeError("Swipe must be a vertical gesture within the verified scene anchor")
    _check_gesture_endpoints(d.dump_hierarchy(compressed=False), (a, b), (c, e))
    require_focus(serial, package)
    d.swipe(a, b, c, e, duration=duration)


def _check_gesture_endpoints(xml: str, *points: tuple[float, float]) -> None:
    import xml.etree.ElementTree as ET
    for node in ET.fromstring(xml).iter("node"):
        if node.get("clickable") != "true" or node.get("visible-to-user") == "false":
            continue
        try:
            x1, y1, x2, y2 = _bounds(node.get("bounds", ""))
        except RuntimeError:
            continue
        if any(x1 <= x < x2 and y1 <= y < y2 for x, y in points):
            for key in ("text", "content-desc", "resource-id"):
                check_safe_label(node.get(key))


def watch_logcat(serial: str, tag: str | None, pattern: str, timeout: float, max_lines: int = 200) -> dict[str, Any]:
    rx = re.compile(pattern)
    cmd = adb_cmd(serial, "logcat", "-v", "epoch", "-T", "1")
    if tag:
        cmd.extend(["-s", tag])
    proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    matched: list[str] = []
    seen = 0
    started = time.monotonic()
    try:
        assert proc.stdout is not None
        import selectors
        sel = selectors.DefaultSelector()
        sel.register(proc.stdout, selectors.EVENT_READ)
        try:
            while time.monotonic() - started < timeout:
                remaining = max(0.05, timeout - (time.monotonic() - started))
                events = sel.select(timeout=remaining)
                if not events:
                    continue
                line = proc.stdout.readline()
                if not line:
                    break
                seen += 1
                clean = line.rstrip("\n")
                # Redact raw URLs and long query strings to avoid leaking private links in logs.
                clean = re.sub(r"https?://\S+", "<url>", clean)
                if rx.search(clean):
                    matched.append(clean[:300])
                    if len(matched) >= max_lines:
                        break
                    return {
                        "matched": True,
                        "status": "matched",
                        "elapsedSeconds": round(time.monotonic() - started, 3),
                        "linesSeen": seen,
                        "matches": matched,
                    }
        finally:
            sel.close()
    finally:
        proc.terminate()
        with contextlib.suppress(subprocess.TimeoutExpired):
            proc.wait(timeout=3)
        if proc.poll() is None:
            proc.kill()
            proc.wait(timeout=2)
    return {
        "matched": False,
        "status": "timeout" if time.monotonic() - started >= timeout else "operation_failed",
        "elapsedSeconds": round(time.monotonic() - started, 3),
        "linesSeen": seen,
        "matches": matched,
    }


LSPOSED_LINE = re.compile(r"^\[\s*(\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d+)\s+\d+:\s*(\d+):\s*\d+ [^\]]+\]\s*\(([^)]+)\)\[io\.github\.nuke\.oss,NukeApp-OSS,[^\]]+\]\s*(.*)$")


def device_timestamp(serial: str) -> str:
    return adb_shell(serial, "date '+%Y-%m-%dT%H:%M:%S.%3N'").stdout.strip()


def _lsposed_matches(lines: str, pattern: re.Pattern, since: str, pid: int | None,
                     process: str | None, generation: int | None) -> list[dict]:
    matches = []
    for line in lines.splitlines():
        parsed = LSPOSED_LINE.match(line)
        if not parsed:
            continue
        stamp, actual_pid, actual_process, message = parsed.groups()
        if stamp < since or (pid is not None and int(actual_pid) != pid) or (process and actual_process != process):
            continue
        if generation is not None and not re.search(rf"(?:^|\s)gen={generation}(?:\s|$)", message):
            continue
        if pattern.search(message):
            message = re.sub(r"https?://\S+", "<url>", message)
            matches.append({"time": stamp, "pid": int(actual_pid), "process": actual_process, "message": message[:1600]})
    return sorted(matches, key=lambda match: match["time"])


def watch_lsposed(serial: str, pattern: str, timeout: float, since: str | None = None,
                  pid: int | None = None, process: str | None = HOST_PACKAGE, generation: int | None = None) -> dict:
    since = since or device_timestamp(serial)
    if not re.fullmatch(r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d+)?", since):
        raise ValueError("--since must use the device's ISO local timestamp")
    rx = re.compile(pattern)
    start = time.monotonic()
    seen = False
    while time.monotonic() - start < timeout:
        try:
            # Copy a bounded tail of the most recent rotated files. Timestamp and PID checks apply across the rotation.
            output = adb_su(serial, "set -eu; for f in $(ls -t /data/adb/lspd/log/modules_*.log 2>/dev/null | head -n 4); do tail -n 1000 \"$f\"; done",
                            timeout=max(1, min(5, int(timeout - (time.monotonic() - start)) + 1))).stdout
        except (subprocess.SubprocessError, OSError):
            online = subprocess.run(adb_cmd(serial, "get-state"), capture_output=True, text=True, timeout=5)
            return {"matched": False, "status": "disconnected" if online.returncode else "operation_failed"}
        matches = _lsposed_matches(output, rx, since, pid, process, generation)
        seen = seen or any(LSPOSED_LINE.match(line) for line in output.splitlines())
        if matches:
            return {"matched": True, "status": "matched", "elapsedSeconds": round(time.monotonic() - start, 3), "matches": matches}
        time.sleep(min(0.4, max(0, timeout - (time.monotonic() - start))))
    return {"matched": False, "status": "timeout" if seen else "no_samples", "matches": [],
            "elapsedSeconds": round(time.monotonic() - start, 3)}


def maestro_bin() -> str:
    env_bin = os.environ.get("MAESTRO_BIN", "").strip()
    if env_bin and Path(env_bin).is_file():
        return env_bin
    repo_root = Path(__file__).resolve().parents[3]
    local = repo_root / "artifacts/toolchain/maestro/bin/maestro"
    if local.is_file():
        return str(local)
    return "maestro"


def run_maestro(serial: str, flow: Path) -> dict[str, Any]:
    if not flow.is_file():
        raise FileNotFoundError(f"Maestro flow not found: {flow}")
    repo_root = Path(__file__).resolve().parents[3]
    smoke = repo_root / "tools/dev_device/flows/module_smoke.yaml"
    if flow.resolve() != smoke or flow.read_text().strip() != 'appId: io.github.nuke.oss\n---\n- launchApp\n- assertVisible:\n    text: "NukeApp-OSS"':
        raise PermissionError("Maestro flow is outside the reviewed module smoke scene")
    cmd = [maestro_bin(), "--device", serial, "test", str(flow)]
    env = dict(os.environ)
    env["MAESTRO_CLI_NO_ANALYTICS"] = "1"
    env["MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED"] = "true"
    local_jdk = repo_root / "artifacts/toolchain/jdk/Contents/Home"
    if not env.get("JAVA_HOME") and local_jdk.is_dir():
        env["JAVA_HOME"] = str(local_jdk)
        env["PATH"] = f"{local_jdk / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    res = subprocess.run(cmd, env=env, capture_output=True, text=True, check=False, timeout=180)
    return {
        "exitCode": res.returncode,
        "command": cmd,
        "tail": (res.stdout + "\n" + res.stderr).splitlines()[-40:],
    }


def resource_run_id() -> str:
    token = os.environ.get(LOCK_ENV)
    return json.loads(token)["nonce"] if token else uuid.uuid4().hex


def _ledger(serial: str) -> tuple[Path, dict]:
    digest = hashlib.sha256(serial.encode()).hexdigest()[:12]
    path = Path(f"/tmp/nukeapp-device-{digest}.resources.json")
    data = json.loads(path.read_text()) if path.exists() else {"ports": {}, "dirs": {}}
    return path, data


def _save_ledger(path: Path, data: dict) -> None:
    temp = path.with_suffix(".tmp")
    temp.write_text(json.dumps(data) + "\n")
    temp.replace(path)


def _reverses(serial: str) -> dict[str, str]:
    output = subprocess.run(adb_cmd(serial, "reverse", "--list"), capture_output=True, text=True, check=True, timeout=10).stdout
    return {line.split()[-2]: line.split()[-1] for line in output.splitlines() if len(line.split()) >= 2}


def register_reverse(serial: str, port: int, run_id: str) -> None:
    if not 1024 <= port <= 65535:
        raise ValueError("Invalid fixture port")
    endpoint = f"tcp:{port}"
    path, ledger = _ledger(serial)
    if endpoint in _reverses(serial) or str(port) in ledger["ports"]:
        raise RuntimeError("Fixture port is already mapped or retained by an earlier run")
    ledger["ports"][str(port)] = {"runId": run_id, "confirmed": False}
    _save_ledger(path, ledger)
    subprocess.run(adb_cmd(serial, "reverse", "--no-rebind", endpoint, endpoint), check=True, capture_output=True, timeout=15)
    if _reverses(serial).get(endpoint) != endpoint:
        raise RuntimeError("Fixture port mapping was not established")
    ledger["ports"][str(port)]["confirmed"] = True
    _save_ledger(path, ledger)


def create_temp_dir(serial: str, run_id: str) -> str:
    if not re.fullmatch(r"[a-f0-9]{32}", run_id):
        raise ValueError("Invalid run ID")
    directory = f"/sdcard/NukeDev-{run_id}-{uuid.uuid4().hex[:8]}"
    path, ledger = _ledger(serial)
    adb_shell(serial, f"mkdir '{directory}'")
    ledger["dirs"][directory] = run_id
    _save_ledger(path, ledger)
    return directory


def cleanup(serial: str, ports: list[int], temp_dirs: list[str], run_id: str | None) -> dict[str, Any]:
    if run_id is None and os.environ.get(LOCK_ENV):
        run_id = resource_run_id()
    if not run_id or not re.fullmatch(r"[a-f0-9]{32}", run_id):
        raise ValueError("Cleanup requires the registered run ID or its live device session")
    path, ledger = _ledger(serial)
    if any(ledger["ports"].get(str(port)) != {"runId": run_id, "confirmed": True} for port in ports) or any(ledger["dirs"].get(directory) != run_id for directory in temp_dirs):
        raise PermissionError("Cleanup target is not registered to this run")
    if any(not re.fullmatch(r"/sdcard/NukeDev-[a-f0-9]{32}-[a-f0-9]{8}", directory) for directory in temp_dirs):
        raise ValueError("Invalid registered temporary directory")
    for port in ports:
        endpoint = f"tcp:{port}"
        mapping = _reverses(serial).get(endpoint)
        if mapping is not None:
            if mapping != endpoint:
                raise RuntimeError("Fixture mapping has changed; refusing cleanup")
            subprocess.run(adb_cmd(serial, "reverse", "--remove", endpoint), check=True, capture_output=True, timeout=15)
        if endpoint in _reverses(serial):
            raise RuntimeError("Fixture port remains mapped after cleanup")
        del ledger["ports"][str(port)]
        _save_ledger(path, ledger)
    for directory in temp_dirs:
        adb_shell(serial, f"rm -rf '{directory}' && test ! -e '{directory}'")
        del ledger["dirs"][directory]
        _save_ledger(path, ledger)
    return {"removedPorts": ports, "removedDirs": temp_dirs, "remainingReverse": _reverses(serial)}


def pretty_json(data: Any) -> str:
    return json.dumps(data, ensure_ascii=False, indent=2)
