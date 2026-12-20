from __future__ import annotations

import hashlib
import os
import re
import subprocess
import sys
from pathlib import Path
from typing import Any
from zipfile import ZipFile

from .device import MODULE_PACKAGE, adb_cmd, adb_shell, adb_su


ROOT = Path(__file__).resolve().parents[3]


def sha256(path: Path) -> str:
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def _checker():
    # Use the same binary manifest and DEX reader as the repository's APK gate.
    sys.path.insert(0, str(ROOT / "tools"))
    import check_apks
    return check_apks


def _signer(path: Path) -> list[str]:
    from shutil import which

    env = dict(os.environ)
    sdk = Path(env.get("ANDROID_HOME") or env.get("ANDROID_SDK_ROOT") or ROOT / "artifacts/toolchain/sdk")
    candidates = sorted((sdk / "build-tools").glob("*/apksigner"), reverse=True)
    signer = which("apksigner") or (str(candidates[0]) if candidates else None)
    if signer is None:
        raise RuntimeError("Android SDK apksigner is required to verify APK signatures")
    jdk = ROOT / "artifacts/toolchain/jdk/Contents/Home"
    if not env.get("JAVA_HOME") and jdk.is_dir():
        env["JAVA_HOME"] = str(jdk)
    result = subprocess.run([signer, "verify", "--print-certs", str(path)], env=env,
                            capture_output=True, text=True, check=True, timeout=60)
    digests = re.findall(r"(?m)^.*Signer(?: #\d+)?:? certificate SHA-256 digest:\s*([0-9a-fA-F]{64})", result.stdout)
    if not digests:
        raise ValueError("APK has no verified signing certificate")
    return sorted({digest.lower() for digest in digests})


def identity(path: Path, *, contract: bool = False) -> dict[str, Any]:
    if not __debug__:
        raise RuntimeError("APK checks require Python assertions to be enabled")
    if not path.is_file():
        raise FileNotFoundError(path)
    checker = _checker()
    if contract:
        checked = checker.check_module_apk(path)
        code, name, props = checked["versionCode"], checked["versionName"], checked["xposedProps"]
    else:
        with ZipFile(path) as archive:
            manifest = next(attrs for tag, attrs in checker.manifest_elements(archive.read("AndroidManifest.xml"))
                            if tag == "manifest")
        if manifest["package"] != (3, MODULE_PACKAGE):
            raise ValueError("APK does not belong to the module package")
        code, name, props = manifest["versionCode"][1], manifest["versionName"][1], None
    return {"package": MODULE_PACKAGE, "versionCode": code, "versionName": name,
            "certificates": _signer(path), "sha256": sha256(path), "xposedProps": props}


def installed_path(serial: str) -> str:
    paths = adb_shell(serial, f"pm path {MODULE_PACKAGE}").stdout.splitlines()
    if len(paths) != 1 or not paths[0].startswith("package:/data/app/") or not paths[0].endswith("/base.apk"):
        raise RuntimeError("Expected one installed, recoverable module APK")
    return paths[0].removeprefix("package:")


def installed_hash(serial: str) -> str:
    import shlex

    remote = installed_path(serial)
    output = adb_su(serial, f"sha256sum {shlex.quote(remote)}").stdout.strip()
    digest = output.split()[0]
    if not re.fullmatch(r"[0-9a-f]{64}", digest):
        raise RuntimeError("Cannot read installed APK digest")
    return digest


def pull_installed(serial: str, path: Path) -> dict[str, Any]:
    remote = installed_path(serial)
    before = installed_hash(serial)
    subprocess.run(adb_cmd(serial, "pull", remote, str(path)), capture_output=True, check=True, timeout=90)
    info = identity(path)
    if info["sha256"] != before or installed_hash(serial) != before:
        raise RuntimeError("Installed APK changed while it was being backed up")
    return info
