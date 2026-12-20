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

## Device Prerequisites

- Grant ADB Shell (`uid=2000`) non-interactive root in your root manager (for example, KernelSU or Magisk). On production builds `adb root` is unavailable; keep that shell grant enabled so tools can invoke root access non-interactively via `su -c`.
- Perfetto recording in `trace-frames` only requires `shell` to belong to the `readtracefs` group (standard on modern Android debuggable/user builds with tracefs access).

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
- `watch` reads standard `adb logcat` only, redacts raw URLs, and bounds process lifetime so no orphan `adb logcat` remains.
- `libxposed` `log()` output is written to `/data/adb/lspd/log/modules_*.log` (root-only), not standard `adb logcat`. Until `watch` adds LSPosed log support, read the latest `modules_*.log` via the authorized non-interactive `su -c` grant with a bounded command (such as `tail -n ...` or `timeout`), never an unbounded `tail -F`.
- `server` tears down `adb reverse` and shuts down cleanly on `SIGINT`, `SIGTERM`, or `--max-seconds`.
- `snapshot` backs up `no_backup/nuke/` internally using the authorized non-interactive `su -c` grant and verifies SHA-256 on restore.
- `trace-frames` prefers `/system/bin/perfetto` for frame timeline traces (readable in Perfetto UI or `trace_processor`) and also records `dumpsys gfxinfo framestats` percentiles (P50/P90/P95/P99).
