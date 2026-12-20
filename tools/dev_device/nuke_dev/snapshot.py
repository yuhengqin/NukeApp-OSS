from __future__ import annotations

import hashlib
import json
import os
import re
import shlex
import subprocess
import tarfile
import uuid
from pathlib import Path, PurePosixPath
from typing import Any

from . import apk
from .device import HOST_PACKAGE, adb_cmd, adb_shell, adb_su

DEFAULT_STATE_DIR = f"/data/user/0/{HOST_PACKAGE}/no_backup/nuke"


def _write_json(path: Path, data: dict) -> None:
    temp = path.with_suffix(".tmp")
    with temp.open("w") as out:
        json.dump(data, out, ensure_ascii=False, indent=2)
        out.flush()
        os.fsync(out.fileno())
    temp.replace(path)


def _remote_entries(serial: str, root: str) -> dict[str, dict]:
    # NUL separators preserve whitespace in file names; links and special files cannot be restored safely.
    scan = r'''
set -eu
root=$1; shift
for path do
    [ ! -L "$path" ] || exit 1
    if [ "$path" = "$root" ]; then rel=.; else rel=${path#"$root"/}; fi
    meta=$(stat -c '%u|%g|%a|%C' "$path")
    if [ -f "$path" ]; then
        [ "$(stat -c %h "$path")" = 1 ] || exit 1
        kind=file
        digest=$(sha256sum "$path"); digest=${digest%% *}
    elif [ -d "$path" ]; then kind=dir; digest=; else exit 1; fi
    printf '%s\0%s\0%s\0%s\0' "$rel" "$kind" "$meta" "$digest"
done
'''
    quoted = shlex.quote(root)
    script = f"set -eu; if [ -e {quoted} ] || [ -L {quoted} ]; then find {quoted} -exec sh -c {shlex.quote(scan)} scan {quoted} {{}} +; fi"
    fields = adb_su(serial, script, timeout=90).stdout.split("\0")
    if fields.pop() or len(fields) % 4:
        raise RuntimeError("Incomplete remote inventory")
    entries = {}
    for name, kind, meta, digest in zip(*[iter(fields)] * 4):
        uid, gid, mode, context = meta.split("|", 3)
        if name in entries or not context.startswith("u:") or (kind == "file" and not re.fullmatch(r"[0-9a-f]{64}", digest)):
            raise RuntimeError("Invalid or duplicate remote inventory entry")
        entries[name] = {"kind": kind, "uid": int(uid), "gid": int(gid), "mode": int(mode, 8),
                         "context": context, "sha256": digest if kind == "file" else None}
    if entries and entries.get(".", {}).get("kind") != "dir":
        raise RuntimeError("Snapshot root must be a directory")
    return entries


def _remote_hashes(serial: str, remote_dir: str) -> dict[str, str]:
    return {k: v["sha256"] for k, v in _remote_entries(serial, remote_dir).items() if v["kind"] == "file"}


def _ensure_stopped(serial: str) -> None:
    # Force-stop also freezes Android's automatic relaunch of the host and its children until explicitly opened.
    adb_shell(serial, f"am force-stop {HOST_PACKAGE}")
    processes = adb_shell(serial, "ps -A -o NAME").stdout.splitlines()
    if any(name.strip() == HOST_PACKAGE or name.strip().startswith(HOST_PACKAGE + ":") for name in processes):
        raise RuntimeError("Host processes are still alive; cannot take a consistent snapshot")


def _validate_archive(archive: Path, entries: dict[str, dict]) -> None:
    if not isinstance(entries, dict) or (entries and entries.get(".", {}).get("kind") != "dir"):
        raise ValueError("Invalid snapshot inventory root")
    for name, metadata in entries.items():
        path = PurePosixPath(name)
        if path.is_absolute() or ".." in path.parts or path.as_posix() != name or (name != "." and entries.get(path.parent.as_posix(), {}).get("kind") != "dir"):
            raise ValueError("Invalid snapshot inventory path")
        if (not isinstance(metadata, dict) or metadata.get("kind") not in ("file", "dir") or
                any(type(metadata.get(key)) is not int or metadata[key] < 0 for key in ("uid", "gid", "mode")) or
                metadata["mode"] > 0o7777 or not re.fullmatch(r"u:[\w:,.]+", str(metadata.get("context"))) or
                (metadata["kind"] == "file" and not re.fullmatch(r"[0-9a-f]{64}", str(metadata.get("sha256")))) or
                (metadata["kind"] == "dir" and metadata.get("sha256") is not None)):
            raise ValueError("Invalid snapshot inventory metadata")
    seen = set()
    with tarfile.open(archive, "r:gz") as source:
        for entry in source:
            path = PurePosixPath(entry.name)
            if path.is_absolute() or ".." in path.parts or not path.parts or path.parts[0] != "nuke":
                raise ValueError("Archive contains a path outside the snapshot root")
            name = PurePosixPath(*path.parts[1:]).as_posix()
            expected = entries.get(name)
            kind = "dir" if entry.isdir() else "file" if entry.isfile() else None
            if kind is None or name in seen or expected is None or expected["kind"] != kind:
                raise ValueError("Archive entry does not match the snapshot inventory")
            if (entry.uid, entry.gid, entry.mode & 0o7777) != (expected["uid"], expected["gid"], expected["mode"]):
                raise ValueError("Archive ownership or mode differs from the inventory")
            if kind == "file":
                data = source.extractfile(entry)
                if data is None or hashlib.file_digest(data, "sha256").hexdigest() != expected["sha256"]:
                    raise ValueError("Archive file hash differs from the inventory")
            seen.add(name)
    if seen != set(entries):
        raise ValueError("Archive does not contain the complete inventory")


def read_backup(serial: str, directory: Path) -> dict:
    manifest = json.loads((directory / "manifest.json").read_text())
    if manifest.get("schema") != 2 or manifest.get("serial") != serial or manifest.get("remoteDir") != DEFAULT_STATE_DIR:
        raise ValueError("Snapshot belongs to another device or state directory, or uses an unsupported format")
    archive = directory / "state.tar.gz"
    original = directory / "original.apk"
    if apk.sha256(archive) != manifest["archiveSha256"] or apk.identity(original) != manifest["originalApk"]:
        raise ValueError("Snapshot archive or original APK failed integrity verification")
    _validate_archive(archive, manifest["entries"])
    return manifest


def backup(serial: str, destination: Path) -> dict[str, Any]:
    destination.mkdir(mode=0o700, parents=True, exist_ok=True)
    if any(destination.iterdir()):
        raise FileExistsError("Snapshot destination must be empty")
    _ensure_stopped(serial)
    entries = _remote_entries(serial, DEFAULT_STATE_DIR)
    original = apk.pull_installed(serial, destination / "original.apk")
    archive = destination / "state.tar.gz"
    if entries:
        remote = f"/data/local/tmp/nuke-dev-{uuid.uuid4().hex}.tar.gz"
        pending = destination / "backup-pending.json"
        _write_json(pending, {"serial": serial, "remoteArchive": remote})
        q = shlex.quote
        try:
            adb_su(serial, f"set -eu; umask 077; tar --numeric-owner -czf {q(remote)} -C {q(str(PurePosixPath(DEFAULT_STATE_DIR).parent))} nuke; chown 2000:2000 {q(remote)}", timeout=120)
            subprocess.run(adb_cmd(serial, "pull", remote, str(archive)), capture_output=True, check=True, timeout=120)
        finally:
            _remove_transaction(serial, (remote,))
            pending.unlink()
    else:
        with tarfile.open(archive, "w:gz"):
            pass
    _validate_archive(archive, entries)
    if _remote_entries(serial, DEFAULT_STATE_DIR) != entries:
        raise RuntimeError("Host state changed during backup")
    manifest = {"schema": 2, "serial": serial, "remoteDir": DEFAULT_STATE_DIR, "entries": entries,
                "archiveSha256": apk.sha256(archive), "originalApk": original}
    _write_json(destination / "manifest.json", manifest)
    return {"backupDir": str(destination), "fileCount": sum(e["kind"] == "file" for e in entries.values()),
            "originalApk": original, "archiveSha256": manifest["archiveSha256"]}


def _difference(expected: dict, actual: dict) -> dict[str, Any]:
    missing = sorted(expected.keys() - actual.keys())
    extra = sorted(actual.keys() - expected.keys())
    changed = sorted(k for k in expected.keys() & actual.keys() if expected[k] != actual[k])
    return {"matches": not (missing or extra or changed), "expectedCount": len(expected), "actualCount": len(actual),
            "missing": missing, "extra": extra, "changed": changed}


def diff(serial: str, backup_dir: Path) -> dict[str, Any]:
    manifest = read_backup(serial, backup_dir)
    result = _difference(manifest["entries"], _remote_entries(serial, DEFAULT_STATE_DIR))
    result["apkMatches"] = apk.installed_hash(serial) == manifest["originalApk"]["sha256"]
    return result


def _paths(token: str) -> tuple[str, str, str]:
    if not re.fullmatch(r"[a-f0-9]{32}", token):
        raise ValueError("Invalid restore transaction token")
    base = str(PurePosixPath(DEFAULT_STATE_DIR).parent / f".nuke-dev-{token}")
    return base + ".stage", base + ".previous", f"/data/local/tmp/nuke-dev-{token}.tar.gz"


def _exists(serial: str, path: str) -> bool:
    value = adb_su(serial, f"if [ -e {shlex.quote(path)} ]; then echo yes; else echo no; fi").stdout.strip()
    if value not in ("yes", "no"):
        raise RuntimeError("Uncertain remote transaction state")
    return value == "yes"


def _remove_transaction(serial: str, paths: tuple[str, ...]) -> None:
    for path in paths:
        adb_su(serial, f"rm -rf {shlex.quote(path)}")
        if _exists(serial, path):
            raise RuntimeError("Transaction cleanup failed")


def _restore_labels(serial: str, root: str, expected: dict) -> None:
    # The staging path may have a different Android package-data category until the tree is placed at its real path.
    current = _remote_entries(serial, root)
    commands = []
    for name, metadata in expected.items():
        if name in current and current[name]["context"] != metadata["context"]:
            commands.append(f"chcon {shlex.quote(metadata['context'])} {shlex.quote(root + '/' + name)}")
    if commands:
        adb_su(serial, "set -eu; " + "; ".join(commands), timeout=90)


def _recover(serial: str, journal: Path, manifest: dict) -> bool:
    # Never overwrite a directory whose identity is unknown. The journal survives a host crash or USB loss.
    record = json.loads(journal.read_text())
    if record["serial"] != serial or record["archiveSha256"] != manifest["archiveSha256"]:
        raise RuntimeError("Restore journal does not belong to the selected snapshot")
    if "preservedFailedTree" in record:
        raise RuntimeError("Restore journal retains an unexpected tree requiring inspection")
    stage, previous, remote_archive = _paths(record["token"])
    current = _remote_entries(serial, DEFAULT_STATE_DIR)
    before = record["before"]
    saved = _remote_entries(serial, previous)
    if saved and saved != before:
        raise RuntimeError("Previous directory changed; recovery copies retained")
    if current == manifest["entries"]:
        if apk.installed_hash(serial) != manifest["originalApk"]["sha256"] or _remote_entries(serial, DEFAULT_STATE_DIR) != current:
            raise RuntimeError("Final APK or state verification failed; recovery copies retained")
        _remove_transaction(serial, (stage, previous, remote_archive))
        journal.unlink()
        return True
    if saved == before and saved and not current:
        adb_su(serial, f"mv {shlex.quote(previous)} {shlex.quote(DEFAULT_STATE_DIR)}")
    elif saved and current != before:
        # Preserve the failed new tree beside the original until rollback has been verified.
        failed = stage + ".failed"
        if _exists(serial, failed):
            raise RuntimeError("Unexpected recovery collision; both directories retained")
        record["preservedFailedTree"] = failed
        _write_json(journal, record)
        adb_su(serial, f"mv {shlex.quote(DEFAULT_STATE_DIR)} {shlex.quote(failed)} && mv {shlex.quote(previous)} {shlex.quote(DEFAULT_STATE_DIR)}")
        if _remote_entries(serial, DEFAULT_STATE_DIR) != before:
            raise RuntimeError("Rollback verification failed; recovery copies retained")
        _remove_transaction(serial, (stage, remote_archive))
        raise RuntimeError(f"Rollback retained an unexpected tree at {failed}; inspect it before continuing")
    elif current != before:
        raise RuntimeError("Original directory is unavailable; recovery copies retained")
    if _remote_entries(serial, DEFAULT_STATE_DIR) != before:
        raise RuntimeError("Rollback verification failed; recovery copies retained")
    _remove_transaction(serial, (stage, previous, remote_archive))
    journal.unlink()
    return False


def restore(serial: str, backup_dir: Path) -> dict[str, Any]:
    manifest = read_backup(serial, backup_dir)
    if apk.installed_hash(serial) != manifest["originalApk"]["sha256"]:
        raise RuntimeError("Reinstall the snapshot's original APK before restoring host state")
    _ensure_stopped(serial)
    def verified_result(**extra) -> dict:
        result = diff(serial, backup_dir)
        if not result["matches"] or not result["apkMatches"]:
            raise RuntimeError("Restored state or installed APK no longer matches the snapshot")
        return {"restored": True, **extra, **result}
    journal = backup_dir / "restore.json"
    if journal.exists() and _recover(serial, journal, manifest):
        return verified_result(recoveredTransaction=True)
    before = _remote_entries(serial, DEFAULT_STATE_DIR)
    if before == manifest["entries"]:
        return verified_result()
    token = uuid.uuid4().hex
    stage, previous, remote_archive = _paths(token)
    _write_json(journal, {"serial": serial, "archiveSha256": manifest["archiveSha256"], "token": token, "before": before})
    q = shlex.quote
    staged_root = stage + "/nuke"
    try:
        adb_su(serial, f"mkdir -m 700 {q(stage)}")
        if manifest["entries"]:
            subprocess.run(adb_cmd(serial, "push", str(backup_dir / "state.tar.gz"), remote_archive),
                           capture_output=True, check=True, timeout=120)
            adb_su(serial, f"set -eu; tar --numeric-owner -xzf {q(remote_archive)} -C {q(stage)}; restorecon -R {q(staged_root)}", timeout=120)
            _restore_labels(serial, staged_root, manifest["entries"])
            if _remote_entries(serial, staged_root) != manifest["entries"]:
                raise RuntimeError("Staged state failed hash, owner, mode or SELinux verification")
        if _remote_entries(serial, DEFAULT_STATE_DIR) != before:
            raise RuntimeError("Live state changed while preparing the restore")
        if before:
            adb_su(serial, f"mv {q(DEFAULT_STATE_DIR)} {q(previous)}")
        if manifest["entries"]:
            adb_su(serial, f"mv {q(staged_root)} {q(DEFAULT_STATE_DIR)} && restorecon -R {q(DEFAULT_STATE_DIR)}")
            _restore_labels(serial, DEFAULT_STATE_DIR, manifest["entries"])
        if _remote_entries(serial, DEFAULT_STATE_DIR) != manifest["entries"]:
            raise RuntimeError("Restored state failed verification")
    except BaseException as failure:
        try:
            if _recover(serial, journal, manifest):
                return verified_result(recoveredTransaction=True)
        except BaseException as recovery:
            raise RuntimeError(f"Restore interrupted; keep {journal} and reconnect the same device to recover") from recovery
        raise failure
    if not _recover(serial, journal, manifest):
        raise RuntimeError("Restore rolled back")
    return verified_result()
