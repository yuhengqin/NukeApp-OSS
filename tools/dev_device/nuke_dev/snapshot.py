from __future__ import annotations

import json
from pathlib import Path
from typing import Any

from .device import HOST_PACKAGE, adb_su

DEFAULT_STATE_DIR = f"/data/user/0/{HOST_PACKAGE}/no_backup/nuke"


def _remote_hashes(serial: str, remote_dir: str) -> dict[str, str]:
    script = (
        f"if [ -d '{remote_dir}' ]; then "
        f"find '{remote_dir}' -maxdepth 2 -type f | sort | xargs -r sha256sum; "
        "fi"
    )
    res = adb_su(serial, script, check=True)
    result: dict[str, str] = {}
    for line in res.stdout.splitlines():
        parts = line.strip().split(None, 1)
        if len(parts) == 2:
            result[parts[1]] = parts[0]
    return result


def backup(serial: str, destination: Path, remote_dir: str = DEFAULT_STATE_DIR) -> dict[str, Any]:
    destination.mkdir(parents=True, exist_ok=True)
    hashes = _remote_hashes(serial, remote_dir)
    manifest = {"serial": serial, "remoteDir": remote_dir, "files": hashes}
    archive = destination / "state.tar.gz"
    if hashes:
        cmd = f"tar -czf - -C '{remote_dir}' ."
        import subprocess
        from .device import adb_cmd
        with archive.open("wb") as out:
            proc = subprocess.run(adb_cmd(serial, "exec-out", f"su -c \"{cmd}\""), stdout=out, stderr=subprocess.PIPE, check=False)
        if proc.returncode != 0:
            raise RuntimeError(f"Backup tar failed ({proc.returncode}): {proc.stderr.decode(errors='replace')}")
    manifest_path = destination / "manifest.json"
    manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n")
    return {"backupDir": str(destination), "fileCount": len(hashes), "archiveExists": archive.is_file()}


def diff(serial: str, backup_dir: Path) -> dict[str, Any]:
    manifest = json.loads((backup_dir / "manifest.json").read_text())
    expected: dict[str, str] = manifest["files"]
    actual = _remote_hashes(serial, manifest["remoteDir"])
    missing = sorted(set(expected) - set(actual))
    extra = sorted(set(actual) - set(expected))
    changed = sorted(k for k in set(expected) & set(actual) if expected[k] != actual[k])
    return {
        "matches": not (missing or extra or changed),
        "expectedCount": len(expected),
        "actualCount": len(actual),
        "missing": missing,
        "extra": extra,
        "changed": changed,
    }


def restore(serial: str, backup_dir: Path) -> dict[str, Any]:
    manifest = json.loads((backup_dir / "manifest.json").read_text())
    remote_dir = manifest["remoteDir"]
    archive = backup_dir / "state.tar.gz"
    if not archive.is_file():
        return {"restored": False, "reason": "Empty snapshot; nothing to restore"}
    stage = "/data/local/tmp/nuke_dev_restore.tar.gz"
    import subprocess
    from .device import adb_cmd
    try:
        subprocess.run(adb_cmd(serial, "push", str(archive), stage), check=True, capture_output=True, text=True)
        # Preserve host app ownership/context by extracting into the existing directory.
        script = (
            f"owner=$(stat -c '%u:%g' '{remote_dir}'); "
            f"rm -rf '{remote_dir}'/* && tar -xzf '{stage}' -C '{remote_dir}' && "
            f"chown -R \"$owner\" '{remote_dir}' && restorecon -R '{remote_dir}' 2>/dev/null || true"
        )
        adb_su(serial, script, check=True)
    finally:
        adb_su(serial, f"rm -f '{stage}'", check=False)
    verified = diff(serial, backup_dir)
    if not verified["matches"]:
        raise RuntimeError(f"Snapshot restore verification failed: {verified}")
    return {"restored": True, **verified}
