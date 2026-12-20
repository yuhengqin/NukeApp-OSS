# nuke-dev

Development-only Android verification CLI for NukeApp-OSS. It is never shipped in either APK.

## Setup

```bash
uv sync --project tools/dev_device
uv run --project tools/dev_device python -m unittest discover -s tools/dev_device/tests
```

Use the Android SDK's `adb` and `apksigner` (SDK environment variables or the repository's local toolchain). The device must already grant ADB Shell non-interactive root in its root manager. `adb root` is unnecessary on production devices.

Optional tools: Maestro in `artifacts/toolchain/maestro` or `MAESTRO_BIN`, and the [Perfetto trace processor](https://perfetto.dev/docs/analysis/trace-processor) in `artifacts/toolchain/trace_processor` or `TRACE_PROCESSOR_BIN`.

## Recovery and deployment

```bash
uv run --project tools/dev_device nuke-dev --json doctor
uv run --project tools/dev_device nuke-dev --json snapshot backup artifacts/device-run/original
uv run --project tools/dev_device nuke-dev --json install apps/module/build/outputs/apk/debug/module-debug.apk --snapshot artifacts/device-run/original
uv run --project tools/dev_device nuke-dev --json install artifacts/device-run/original/original.apk --snapshot artifacts/device-run/original
uv run --project tools/dev_device nuke-dev --json snapshot restore artifacts/device-run/original
uv run --project tools/dev_device nuke-dev --json snapshot diff artifacts/device-run/original
```

- Use a new private local snapshot directory for each run; backup and restore force-stop the host to quiesce its main and child processes. Backups include the original signed APK, archive digest, device serial and a recursive inventory of files, directories, SHA-256, owners, modes and SELinux contexts. Keep the directory until restoration is verified.
- Development APKs use the installed version code and signing certificate. Use `-Pnuke.versionCode=<installed>` and `-Pnuke.versionName=<test-build>` when assembling. Installation checks the common module APK contract, including R8-compatible DEX definitions, and verifies the actual installed APK bytes and version. Reinstalling the original from its snapshot is also supported.
- Restore validates the archive, extracts a same-filesystem staging tree, verifies it, retains the previous tree until the final identity check and recovers interrupted transactions via `restore.json` on the same device. If further inspection is required, keep the recorded recovery copies and journal. A diff returns a failure if either the state or the installed APK differs.
- Do not reuse a pre-schema-2 snapshot for restore. The host state lives under `/data/user/0/com.ss.android.ugc.aweme/no_backup/nuke`.

## Device sessions and observations

```bash
uv run --project tools/dev_device nuke-dev lock -- sh -c 'uv run --project tools/dev_device nuke-dev --json doctor'
uv run --project tools/dev_device nuke-dev --json watch --source lsposed --match 'libxposed102_reload' --pid 12345 --generation 2 --timeout 15
uv run --project tools/dev_device nuke-dev --json ui dump-compact
uv run --project tools/dev_device nuke-dev --json ui tap --package io.github.nuke.oss --text 'Settings'
uv run --project tools/dev_device nuke-dev --json ui back --package io.github.nuke.oss
uv run --project tools/dev_device nuke-dev --json maestro tools/dev_device/flows/module_smoke.yaml
uv run --project tools/dev_device nuke-dev --json server --port 39315 --fixture-dir /tmp/fixtures --max-seconds 120
uv run --project tools/dev_device nuke-dev --json temp-dir
```

- The device session lock covers installation, consistent snapshots and UI writes. Descendant commands verify the same device and live session owner, and remain serialized. A fixture server holds the operation lock only while it sets up or removes its own port mapping. The service reports its run ID for recovery. `cleanup --run-id <id> --port <port> --temp-dir <path>` only touches resources confirmed as registered to that run; `temp-dir` creates and registers a unique device directory.
- `watch --source lsposed` reads bounded, rotated LSPosed module logs using existing root permission. `--since` accepts a device-local ISO timestamp (for example, from `adb shell date '+%Y-%m-%dT%H:%M:%S.%3N'` before installation). `--pid`, `--process` and `--generation` narrow observations. `--source logcat` remains available for standard Android logs.
- Tap selectors must identify one enabled clickable control in the foreground package. The tool checks actual text, content description, resource ID and coordinate overlap; it refuses ambiguous, changed, unidentified, social and destructive targets. Swipe requires the expected package and a visible `--id` or `--text` scene anchor and a bounded vertical gesture inside that anchor. The only bundled Maestro flow is the reviewed module smoke scene.
- A runtime `READY_FOR_VERIFICATION` event confirms registration and the framework transition. Debug also atomically records the latest main-process observation in `no_backup/nuke/dev-reload.json` for the cases where a log line is lost. Read it with the authorized root grant and check its PID, build, generation and timestamp against the current operation. Record the target business assertion and compare expected/actual feature IDs before treating a reload as successful. `PENDING_ADAPTATION`, `PARTIAL`, `REJECTED` and `RESTART_REQUIRED` are distinct results.

## Frame capture

```bash
uv run --project tools/dev_device nuke-dev --json trace-frames --id <visible-feed-container-id> --swipes 10 --out artifacts/frames.perfetto-trace
```

Use a verified host scene anchor. The tool evaluates `gfxinfo` samples by header name and reports P50/P90/P95/P99 with the fixed 16.67 ms reference. When Perfetto is enabled it also pairs actual and expected FrameTimeline slices for the observed host PID using the scheduler's per-frame deadlines and reports unmatched frames. A process change, incomplete capture or zero valid frames returns a failure. `--no-perfetto` explicitly selects the `gfxinfo` reference path.
