from __future__ import annotations

import math
import subprocess
import time
from pathlib import Path
from typing import Any

from .device import HOST_PACKAGE, adb_cmd, adb_shell, connect_u2


def _percentile(sorted_vals: list[float], pct: float) -> float | None:
    if not sorted_vals:
        return None
    idx = min(len(sorted_vals) - 1, max(0, math.ceil((pct / 100.0) * len(sorted_vals)) - 1))
    return round(sorted_vals[idx], 2)


def _parse_gfxinfo(text: str) -> dict[str, Any]:
    durations_ms: list[float] = []
    in_profile = False
    intended_idx: int | None = None
    completed_idx: int | None = None
    for line in text.splitlines():
        s = line.strip()
        if s.startswith("---PROFILEDATA---"):
            in_profile = not in_profile
            intended_idx = None
            completed_idx = None
            continue
        if not in_profile:
            continue
        cols = [c.strip() for c in s.split(",")]
        if s.startswith("Flags,"):
            # Resolve columns by header name because Android 12+ added FrameTimelineVsyncId.
            intended_idx = cols.index("IntendedVsync") if "IntendedVsync" in cols else None
            completed_idx = cols.index("FrameCompleted") if "FrameCompleted" in cols else None
            continue
        if intended_idx is None or completed_idx is None:
            continue
        if len(cols) > max(intended_idx, completed_idx) and cols[0] == "0":
            try:
                intended = int(cols[intended_idx])
                completed = int(cols[completed_idx])
                if completed > intended > 0:
                    durations_ms.append((completed - intended) / 1_000_000.0)
            except ValueError:
                continue
    durations_ms.sort()
    jank_16 = sum(1 for v in durations_ms if v > 16.67)
    return {
        "frames": len(durations_ms),
        "jankOver16_67ms": jank_16,
        "jankPercent": round(jank_16 * 100.0 / len(durations_ms), 2) if durations_ms else None,
        "p50Ms": _percentile(durations_ms, 50),
        "p90Ms": _percentile(durations_ms, 90),
        "p95Ms": _percentile(durations_ms, 95),
        "p99Ms": _percentile(durations_ms, 99),
    }


def trace_frames(
    serial: str,
    swipes: int = 10,
    output_trace: Path | None = None,
    use_perfetto: bool = True,
) -> dict[str, Any]:
    # Reset gfxinfo stats as a lightweight numeric baseline alongside optional Perfetto trace capture.
    adb_shell(serial, f"dumpsys gfxinfo {HOST_PACKAGE} reset", check=False)
    perfetto_proc = None
    remote_trace = "/data/misc/perfetto-traces/nuke_dev_frames.perfetto-trace"
    perfetto_error = None
    if use_perfetto and output_trace is not None:
        dur_ms = max(6000, swipes * 1500 + 3000)
        cfg = (
            "buffers { size_kb: 32768 fill_policy: RING_BUFFER }\n"
            f"duration_ms: {dur_ms}\n"
            "data_sources { config { name: \"linux.ftrace\" ftrace_config { "
            "ftrace_events: \"sched/sched_switch\" "
            "atrace_categories: \"gfx\" "
            "atrace_categories: \"view\" "
            "atrace_categories: \"wm\" "
            f"atrace_apps: \"{HOST_PACKAGE}\" "
            "} } }\n"
            "data_sources { config { name: \"android.surfaceflinger.frametimeline\" } }\n"
        )
        perfetto_proc = subprocess.Popen(
            adb_cmd(serial, "shell", "perfetto", "--txt", "-c", "-", "-o", remote_trace),
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
        )
        assert perfetto_proc.stdin is not None
        perfetto_proc.stdin.write(cfg)
        perfetto_proc.stdin.close()
        time.sleep(0.5)

    d = connect_u2(serial)
    w, h = d.window_size()
    for _ in range(swipes):
        d.swipe(w // 2, int(h * 0.72), w // 2, int(h * 0.24), duration=0.22)
        time.sleep(0.9)

    gfx_text = adb_shell(serial, f"dumpsys gfxinfo {HOST_PACKAGE} framestats", check=False).stdout
    summary: dict[str, Any] = {"swipes": swipes, "gfxinfo": _parse_gfxinfo(gfx_text)}

    if perfetto_proc is not None and output_trace is not None:
        try:
            out, err = perfetto_proc.communicate(timeout=20)
            if perfetto_proc.returncode == 0:
                output_trace.parent.mkdir(parents=True, exist_ok=True)
                subprocess.run(adb_cmd(serial, "pull", remote_trace, str(output_trace)), check=True, capture_output=True, text=True)
                summary["perfettoTrace"] = str(output_trace)
                summary["perfettoBytes"] = output_trace.stat().st_size
            else:
                perfetto_error = (err or out).strip()[-300:]
        finally:
            adb_shell(serial, f"rm -f {remote_trace}", check=False)
        if perfetto_error:
            summary["perfettoError"] = perfetto_error
    return summary
