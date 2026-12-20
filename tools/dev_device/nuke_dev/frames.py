from __future__ import annotations

import math
import csv
import io
import os
import shutil
import uuid
import subprocess
import time
from pathlib import Path
from typing import Any

from .device import HOST_PACKAGE, adb_cmd, adb_shell, connect_u2, checked_target, _bounds, require_focus, _check_gesture_endpoints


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
        "valid": bool(durations_ms),
        "jankOver16_67ms": jank_16,
        "referenceOver16_67Percent": round(jank_16 * 100.0 / len(durations_ms), 2) if durations_ms else None,
        "p50Ms": _percentile(durations_ms, 50),
        "p90Ms": _percentile(durations_ms, 90),
        "p95Ms": _percentile(durations_ms, 95),
        "p99Ms": _percentile(durations_ms, 99),
    }


def _frame_timeline(trace: Path, host_pid: int) -> dict[str, Any]:
    local = Path(__file__).resolve().parents[3] / "artifacts/toolchain/trace_processor"
    binary = os.environ.get("TRACE_PROCESSOR_BIN") or shutil.which("trace_processor_shell") or (str(local) if local.is_file() else None)
    if not binary:
        return {"valid": False, "reason": "trace_processor_unavailable"}
    # Compare each app surface-frame token with the corresponding scheduler prediction. Grouping tokens avoids
    # counting one frame once per layer; the expected budget varies with the actual frame timeline.
    query = f"""
    WITH expected AS (
      SELECT upid, surface_frame_token AS token, max(ts+dur) AS deadline, max(dur) AS budget
      FROM expected_frame_timeline_slice WHERE dur > 0 AND surface_frame_token IS NOT NULL GROUP BY upid, token
    ), actual AS (
      SELECT a.upid, a.surface_frame_token AS token, max(a.ts+a.dur) AS finished, max(a.dur) AS duration
      FROM actual_frame_timeline_slice a JOIN process p USING(upid)
      WHERE p.pid = {host_pid} AND a.dur > 0 AND a.surface_frame_token IS NOT NULL GROUP BY a.upid, token
    )
    SELECT duration / 1000000.0 AS duration_ms, budget / 1000000.0 AS budget_ms,
           CASE WHEN finished > deadline THEN 1 ELSE 0 END AS missed
    FROM actual LEFT JOIN expected USING(upid,token)
    """
    result = subprocess.run([binary, "query", "--format", "csv", str(trace), query], capture_output=True, text=True, timeout=60)
    if result.returncode:
        return {"valid": False, "reason": "trace_processor_failed", "exitCode": result.returncode}
    actual = list(csv.DictReader(io.StringIO(result.stdout)))
    rows = [row for row in actual if row["budget_ms"] not in ("", "[NULL]", None)]
    if not rows:
        return {"valid": False, "reason": "no_timeline_samples", "frames": 0, "unmatchedFrames": len(actual)}
    durations = sorted(float(row["duration_ms"]) for row in rows)
    budgets = sorted(float(row["budget_ms"]) for row in rows)
    missed = sum(int(row["missed"]) for row in rows)
    return {"valid": True, "frames": len(rows), "unmatchedFrames": len(actual) - len(rows), "deadlineMisses": missed,
            "deadlineMissPercent": round(100 * missed / len(rows), 2),
            "p50Ms": _percentile(durations, 50), "p90Ms": _percentile(durations, 90),
            "p95Ms": _percentile(durations, 95), "p99Ms": _percentile(durations, 99),
            "budgetMinMs": round(budgets[0], 2), "budgetMaxMs": round(budgets[-1], 2),
            "budgetP50Ms": _percentile(budgets, 50)}


def trace_frames(
    serial: str,
    swipes: int = 10,
    output_trace: Path | None = None,
    use_perfetto: bool = True,
    anchor_text: str | None = None,
    anchor_id: str | None = None,
) -> dict[str, Any]:
    if swipes <= 0 or (use_perfetto and output_trace is None):
        raise ValueError("Provide positive swipes and an output trace when Perfetto is enabled")
    d = connect_u2(serial)
    checked_target(serial, d, HOST_PACKAGE, anchor_text, anchor_id, clickable=False)
    host_pid = int(adb_shell(serial, f"pidof {HOST_PACKAGE}").stdout.strip())
    adb_shell(serial, f"dumpsys gfxinfo {HOST_PACKAGE} reset")
    perfetto_proc = None
    remote_trace = f"/data/misc/perfetto-traces/nuke-dev-{uuid.uuid4().hex}.perfetto-trace"
    summary: dict[str, Any] = {"swipes": swipes, "pid": host_pid}
    if use_perfetto and output_trace is not None:
        # Each gesture includes multiple hierarchy reads and a focus check; allow for those checks
        # as well as the movement itself. If the capture ends early, the scene is incomplete.
        dur_ms = swipes * 8000 + 5000
        cfg = (
            "buffers { size_kb: 32768 fill_policy: RING_BUFFER }\n"
            "buffers { size_kb: 4096 fill_policy: RING_BUFFER }\n"
            f"duration_ms: {dur_ms}\n"
            "data_sources { config { name: \"linux.ftrace\" ftrace_config { "
            "ftrace_events: \"sched/sched_switch\" "
            "atrace_categories: \"gfx\" "
            "atrace_categories: \"view\" "
            "atrace_categories: \"wm\" "
            f"atrace_apps: \"{HOST_PACKAGE}\" "
            "} } }\n"
            "data_sources { config { name: \"android.surfaceflinger.frametimeline\" target_buffer: 1 } }\n"
            "data_sources { config { name: \"linux.process_stats\" target_buffer: 1 "
            "process_stats_config { scan_all_processes_on_start: true } } }\n"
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
        perfetto_proc.stdin = None
        time.sleep(0.5)
    try:
        for _ in range(swipes):
            anchor = checked_target(serial, d, HOST_PACKAGE, anchor_text, anchor_id, clickable=False)
            x1, y1, x2, y2 = _bounds(anchor["bounds"])
            if y2-y1 < 200:
                raise RuntimeError("Frame scene anchor is too short for a safe vertical swipe")
            start = ((x1+x2)//2, int(y1+(y2-y1)*0.72))
            end = ((x1+x2)//2, int(y1+(y2-y1)*0.24))
            _check_gesture_endpoints(d.dump_hierarchy(compressed=False), start, end)
            require_focus(serial, HOST_PACKAGE)
            d.swipe(*start, *end, duration=0.22)
            time.sleep(0.9)
        require_focus(serial, HOST_PACKAGE)
        if adb_shell(serial, f"pidof {HOST_PACKAGE}").stdout.strip() != str(host_pid):
            raise RuntimeError("Host process changed during the frame capture")
        capture_ended_early = perfetto_proc is not None and perfetto_proc.poll() is not None
        summary["gfxinfo"] = _parse_gfxinfo(adb_shell(serial, f"dumpsys gfxinfo {HOST_PACKAGE} framestats").stdout)
        if perfetto_proc is not None and output_trace is not None:
            _, _ = perfetto_proc.communicate(timeout=dur_ms / 1000 + 10)
            if perfetto_proc.returncode:
                summary["frameTimeline"] = {"valid": False, "reason": "capture_failed"}
            else:
                output_trace.parent.mkdir(parents=True, exist_ok=True)
                subprocess.run(adb_cmd(serial, "pull", remote_trace, str(output_trace)), check=True, capture_output=True, text=True, timeout=60)
                summary["perfettoTrace"] = str(output_trace)
                summary["perfettoBytes"] = output_trace.stat().st_size
                summary["frameTimeline"] = (
                    {"valid": False, "reason": "capture_ended_before_scene_completed"}
                    if capture_ended_early else _frame_timeline(output_trace, host_pid)
                )
    finally:
        if perfetto_proc is not None:
            if perfetto_proc.poll() is None:
                perfetto_proc.terminate()
                try: perfetto_proc.wait(timeout=3)
                except subprocess.TimeoutExpired: perfetto_proc.kill(); perfetto_proc.wait()
            adb_shell(serial, f"rm -f {remote_trace} && test ! -e {remote_trace}")
    summary["valid"] = summary["gfxinfo"]["valid"] and (not use_perfetto or summary.get("frameTimeline", {}).get("valid", False))
    summary["status"] = "valid" if summary["valid"] else "no_samples_or_capture_failed"
    return summary
