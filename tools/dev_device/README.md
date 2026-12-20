# nuke-dev-device

Development-only Android verification CLI for NukeApp-OSS (never packaged into any APK).

## Setup

```bash
uv sync --project tools/dev_device
```

Optional Maestro CLI (kept inside ignored `artifacts/toolchain/maestro`, no global install required):

```bash
# Download cli-2.14.0 archive from mobile-dev-inc/Maestro releases and unpack to artifacts/toolchain/maestro
# Override with MAESTRO_BIN=/path/to/maestro if installed elsewhere.
```

## Commands

```bash
uv run --project tools/dev_device nuke-dev --json doctor
uv run --project tools/dev_device nuke-dev snapshot backup /tmp/nuke-state
uv run --project tools/dev_device nuke-dev snapshot diff /tmp/nuke-state
uv run --project tools/dev_device nuke-dev install apps/module/build/outputs/apk/debug/module-debug.apk
uv run --project tools/dev_device nuke-dev watch --tag NukeApp-OSS --match "runtime_ready" --timeout 15
uv run --project tools/dev_device nuke-dev server --port 39315 --fixture-dir /tmp/fixtures --max-seconds 120
uv run --project tools/dev_device nuke-dev ui dump-compact
uv run --project tools/dev_device nuke-dev trace-frames --swipes 10 --out artifacts/frames.perfetto-trace
uv run --project tools/dev_device nuke-dev maestro tools/dev_device/flows/module_smoke.yaml
uv run --project tools/dev_device nuke-dev cleanup --port 39315 --temp-dir /sdcard/NukeDevTest
```

## Notes

- All destructive and social UI labels are blocked unless `--allow-social` is explicitly passed.
- `watch` redacts raw URLs and bounds process lifetime so no orphan `adb logcat` remains.
- `server` tears down `adb reverse` and shuts down cleanly on `SIGINT`, `SIGTERM`, or `--max-seconds`.
- `snapshot` backs up `no_backup/nuke/` via `su -c` and verifies SHA-256 on restore.
- `trace-frames` prefers `/system/bin/perfetto` for frame timeline traces (readable in Perfetto UI or `trace_processor`) and also records `dumpsys gfxinfo framestats` percentiles (P50/P90/P95/P99).
