from __future__ import annotations

import contextlib
import fcntl
import hashlib
import json
import os
import re
import subprocess
import time
import zipfile
from pathlib import Path
from typing import Any, Iterator

HOST_PACKAGE = "com.ss.android.ugc.aweme"
MODULE_PACKAGE = "io.github.nuke.oss"
LSPOSED_PACKAGE = "org.lsposed.manager"
REQUIRED_APK_ENTRIES = (
    "META-INF/xposed/java_init.list",
    "META-INF/xposed/module.prop",
    "META-INF/xposed/scope.list",
)
# Guard against accidentally triggering destructive or social actions on real accounts.
BLOCKED_LABELS = ("点赞", "关注", "发送", "移除表情", "删除", "取消关注", "Like", "Follow", "Send")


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
def device_lock(serial: str, timeout: float = 0.0) -> Iterator[Path]:
    digest = hashlib.sha256(serial.encode()).hexdigest()[:12]
    lock_path = Path(f"/tmp/nukeapp-device-{digest}.lock")
    lock_path.touch(exist_ok=True)
    fh = lock_path.open("a+")
    deadline = time.monotonic() + timeout
    try:
        while True:
            try:
                fcntl.flock(fh, fcntl.LOCK_EX | fcntl.LOCK_NB)
                break
            except BlockingIOError:
                if timeout <= 0 or time.monotonic() >= deadline:
                    raise RuntimeError(f"Device lock busy: {lock_path}")
                time.sleep(0.25)
        fh.seek(0)
        fh.truncate()
        fh.write(f"pid={os.getpid()} serial={serial} ts={int(time.time())}\n")
        fh.flush()
        yield lock_path
    finally:
        with contextlib.suppress(OSError):
            fcntl.flock(fh, fcntl.LOCK_UN)
        fh.close()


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


def verify_apk_before_install(apk: Path) -> dict[str, Any]:
    if not apk.is_file():
        raise FileNotFoundError(f"APK not found: {apk}")
    with zipfile.ZipFile(apk) as zf:
        names = set(zf.namelist())
        missing = [entry for entry in REQUIRED_APK_ENTRIES if entry not in names]
        if missing:
            raise ValueError(f"APK missing required metadata entries: {missing}")
        module_prop = zf.read("META-INF/xposed/module.prop").decode("utf-8", errors="replace")
        dex_bytes = b"".join(zf.read(n) for n in sorted(names) if re.fullmatch(r"classes\d*\.dex", n))
        if b"Lio/github/nuke/oss/loader/libxposed102/Libxposed102Entry;" not in dex_bytes:
            raise ValueError("APK missing Libxposed102Entry DEX definition")
        if b"GeneratedHookEntriesKt" not in dex_bytes:
            raise ValueError("APK missing GeneratedHookEntriesKt DEX definition")
    props = {}
    for line in module_prop.splitlines():
        if "=" in line and not line.strip().startswith("#"):
            k, v = line.split("=", 1)
            props[k.strip()] = v.strip()
    return {"apk": str(apk), "size": apk.stat().st_size, "xposedProps": props}


def install_apk(serial: str, apk: Path) -> dict[str, Any]:
    checked = verify_apk_before_install(apk)
    res = subprocess.run(
        adb_cmd(serial, "install", "-r", str(apk)),
        capture_output=True,
        text=True,
        check=False,
        timeout=120,
    )
    if res.returncode != 0:
        raise RuntimeError(f"adb install -r failed ({res.returncode}): {(res.stdout + res.stderr).strip()}")
    return {**checked, "installed": _package_version(serial, MODULE_PACKAGE), "output": res.stdout.strip()}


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


def check_safe_label(label: str | None, allow_social: bool) -> None:
    if allow_social or not label:
        return
    for blocked in BLOCKED_LABELS:
        if blocked in label:
            raise PermissionError(f"Refusing action targeting '{label}' without --allow-social")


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
        "elapsedSeconds": round(time.monotonic() - started, 3),
        "linesSeen": seen,
        "matches": matched,
    }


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
    cmd = [maestro_bin(), "--device", serial, "test", str(flow)]
    env = dict(os.environ)
    env["MAESTRO_CLI_NO_ANALYTICS"] = "1"
    env["MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED"] = "true"
    repo_root = Path(__file__).resolve().parents[3]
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


def cleanup(serial: str, ports: list[int], temp_dirs: list[str]) -> dict[str, Any]:
    removed_ports: list[int] = []
    for port in ports:
        res = subprocess.run(adb_cmd(serial, "reverse", "--remove", f"tcp:{port}"), capture_output=True, text=True, check=False)
        if res.returncode == 0:
            removed_ports.append(port)
    removed_dirs: list[str] = []
    for path in temp_dirs:
        if not path.startswith("/sdcard/NukeDev"):
            raise ValueError(f"Refusing to delete path outside /sdcard/NukeDev*: {path}")
        adb_shell(serial, f"rm -rf '{path}'", check=False)
        removed_dirs.append(path)
    reverses = subprocess.run(adb_cmd(serial, "reverse", "--list"), capture_output=True, text=True, check=False).stdout.strip()
    return {
        "removedPorts": removed_ports,
        "removedDirs": removed_dirs,
        "remainingReverse": reverses.splitlines() if reverses else [],
    }


def pretty_json(data: Any) -> str:
    return json.dumps(data, ensure_ascii=False, indent=2)
