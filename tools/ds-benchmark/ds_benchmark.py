#!/usr/bin/env python3
"""Measure Nintendo DS gameplay on a phone: Retra's DS renderers against each other
and against PokeDaisy or melonDS Android at the same settings.

Primary metric: when frames of the *gameplay surface* really reached the display,
read from SurfaceFlinger (`dumpsys SurfaceFlinger --latency <layer>`, the present
fence of every frame of the game's SurfaceView). From those it reports the
presentation rate, p50/p95/p99 frame intervals, the longest gap and the number of
long gaps (an interval over 1.5x the typical one: a hitch you can see).
`dumpsys gfxinfo` only covers the app's UI windows, not the game surface; it is
kept as a secondary UI number (ui_* columns).

For Retra it also reads the DS performance overlay (Settings > Advanced >
Nintendo DS > Performance overlay must be on), which logs a `kv` line under the
logcat tag RetraPerf every 5 s: emulation speed, frame cost (core / submit),
rewind capture peak, EGL display-present p95/p99, long gaps by cause (rewind
capture, a slow emulated frame, or other = presentation), audio underruns, and a
software estimate of input latency (touch event to the first frame that reads
it, to its GL draw, to its display present). The input numbers are estimates:
the game itself reacts a frame or more after it reads the input.

Workflow, same phone, same ROM, same spot:
  1. Pick the renderer in Retra (in-game Settings: DS renderer melonDS Native 1x /
     HD 2x, or the DS core DSperate), start the game, go to the scene.
  2. Run, for example:
       python tools/ds-benchmark/ds_benchmark.py --label melonDS-HD2x --scene 2D-overworld
     Press Enter when the scene runs; the script waits --warmup seconds (CPU clocks,
     shader caches, JIT) and then measures --seconds, --repeat times.
  3. Repeat with the other renderers / scenes (2D-heavy and 3D-heavy), then other
     apps with --app pokedaisy=<package>. Results append to --json (default
     ds-benchmark.json); --report prints the comparison of everything collected.

Needs adb on PATH (or --adb) and one phone with USB debugging.
"""
from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import statistics
import subprocess
import sys
import time

INT64_MAX = 9223372036854775807


def adb(args: argparse.Namespace, *cmd: str, check: bool = True) -> str:
    proc = subprocess.run([args.adb, *(["-s", args.serial] if args.serial else []), *cmd],
                          text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                          encoding="utf-8", errors="replace")
    if check and proc.returncode:
        sys.stderr.write(proc.stderr)
        raise SystemExit(f"adb {' '.join(cmd)} failed")
    return proc.stdout


def pid_of(args: argparse.Namespace, package: str) -> str:
    return adb(args, "shell", "pidof", package, check=False).strip().split(" ")[0]


def percentile(values: list[float], pct: float) -> float | None:
    if not values:
        return None
    ordered = sorted(values)
    index = max(0, min(len(ordered) - 1, int(-(-len(ordered) * pct // 100)) - 1))
    return ordered[index]


# ---------------------------------------------------------------- SurfaceFlinger

def sf_layers(args: argparse.Namespace, package: str) -> list[str]:
    text = adb(args, "shell", "dumpsys", "SurfaceFlinger", "--list", check=False)
    names = [line.strip() for line in text.splitlines() if package in line]
    # The game's frames are on its SurfaceView (on Android 12+ the BLAST child).
    surface_views = [n for n in names if "SurfaceView" in n and "Background" not in n]
    return surface_views or names


def sf_latency(args: argparse.Namespace, layer: str) -> tuple[int, list[int]]:
    """(refresh period ns, actual present times ns) of the last ~128 frames of [layer]."""
    text = adb(args, "shell", "dumpsys", "SurfaceFlinger", "--latency", f"'{layer}'", check=False)
    lines = text.strip().splitlines()
    if not lines:
        return 0, []
    try:
        period = int(lines[0].strip())
    except ValueError:
        return 0, []
    presents = []
    for line in lines[1:]:
        cols = line.split()
        if len(cols) < 3:
            continue
        try:
            actual = int(cols[1])
        except ValueError:
            continue
        if 0 < actual < INT64_MAX:
            presents.append(actual)
    return period, sorted(presents)


def pick_layer(args: argparse.Namespace, package: str) -> str | None:
    if args.layer:
        return args.layer
    best, best_count = None, 0
    for name in sf_layers(args, package):
        _, presents = sf_latency(args, name)
        if len(presents) > best_count:
            best, best_count = name, len(presents)
    return best


class PresentCollector:
    """Polls SurfaceFlinger often enough to see every frame; skips intervals over polling holes."""

    def __init__(self) -> None:
        self.segments: list[list[int]] = []
        self.period_ns = 0

    def add(self, period: int, presents: list[int]) -> None:
        if period:
            self.period_ns = period
        if not presents:
            return
        if self.segments and presents[0] <= self.segments[-1][-1]:
            last = self.segments[-1][-1]
            self.segments[-1].extend(p for p in presents if p > last)
        else:
            # No overlap with what was collected: frames in between were missed.
            self.segments.append(list(presents))

    def trim(self, start_ns: int) -> None:
        self.segments = [[p for p in s if p >= start_ns] for s in self.segments]
        self.segments = [s for s in self.segments if s]

    def result(self) -> dict[str, object]:
        intervals = [(b - a) / 1e6 for s in self.segments for a, b in zip(s, s[1:])]
        if not intervals:
            return {}
        typical = statistics.median(intervals)
        span_ms = sum((s[-1] - s[0]) / 1e6 for s in self.segments)
        return {
            "present_fps": round(len(intervals) / span_ms * 1000.0, 2) if span_ms else None,
            "present_p50_ms": round(typical, 2),
            "present_p95_ms": round(percentile(intervals, 95), 2),
            "present_p99_ms": round(percentile(intervals, 99), 2),
            "present_max_ms": round(max(intervals), 2),
            "long_gaps": sum(1 for i in intervals if i > typical * 1.5),
            "gaps_over_50ms": sum(1 for i in intervals if i > 50.0),
            "present_frames": len(intervals) + len(self.segments),
            "poll_holes": len(self.segments) - 1,
            "refresh_hz": round(1e9 / self.period_ns, 2) if self.period_ns else None,
        }


# ---------------------------------------------------------------- other sources

def gfxinfo(args: argparse.Namespace, package: str) -> dict[str, float]:
    text = adb(args, "shell", "dumpsys", "gfxinfo", package)
    out: dict[str, float] = {}
    for key, pattern in {
        "ui_frames": r"Total frames rendered: (\d+)",
        "ui_janky": r"Janky frames: (\d+)",
        "ui_p95_ms": r"95th percentile: (\d+)ms",
        "ui_p99_ms": r"99th percentile: (\d+)ms",
    }.items():
        match = re.search(pattern, text)
        if match:
            out[key] = float(match.group(1))
    return out


def cpu_percent(args: argparse.Namespace, pid: str) -> float | None:
    if not pid:
        return None
    for line in adb(args, "shell", "top", "-b", "-n", "1", "-p", pid, check=False).splitlines():
        cols = line.split()
        if cols and cols[0] == pid:
            try:
                return float(cols[8])  # toybox top: PID USER PR NI VIRT RES SHR S %CPU ...
            except (IndexError, ValueError):
                return None
    return None


def retra_kv(args: argparse.Namespace) -> list[dict[str, str]]:
    lines = adb(args, "logcat", "-d", "-s", "RetraPerf", check=False).splitlines()
    out = []
    for line in lines:
        if " kv " not in line and not line.rstrip().endswith(" kv"):
            continue
        body = line.split(" kv ", 1)[1]
        out.append(dict(pair.split("=", 1) for pair in body.split() if "=" in pair))
    return out


def summarize_kv(rows: list[dict[str, str]]) -> dict[str, object]:
    if not rows:
        return {}

    def nums(key: str) -> list[float]:
        values = []
        for row in rows:
            try:
                values.append(float(row[key]))
            except (KeyError, ValueError):
                pass
        return values

    out: dict[str, object] = {"retra_renderer": rows[-1].get("renderer", "?")}
    for key in ["speed", "work_avg_ms", "work_p95_ms", "core_ms", "submit_ms", "display_fps",
                "display_p95_ms", "display_p99_ms", "audio_ms", "input_frame_ms", "input_draw_ms",
                "input_display_ms", "input_display_p95_ms"]:
        values = nums(key)
        if values:
            out[f"retra_{key}"] = round(statistics.median(values), 2)
    for key in ["work_peak_ms", "display_max_ms", "rewind_peak_ms"]:
        values = nums(key)
        if values:
            out[f"retra_{key}"] = round(max(values), 2)
    # Counters since the game started: the run's share is last minus first.
    for key in ["underruns", "lost_time", "gaps_rewind", "gaps_slow_frame", "gaps_other", "input_samples"]:
        values = nums(key)
        if len(values) >= 2:
            out[f"retra_{key}"] = int(values[-1] - values[0])
    catchup = nums("catchup")
    if catchup:
        out["retra_catchup_per_0.5s"] = round(statistics.mean(catchup), 2)
    return out


# ---------------------------------------------------------------- one run

def measure(args: argparse.Namespace, app: str, package: str, run: int) -> dict[str, object]:
    pid = pid_of(args, package)
    if not pid:
        raise SystemExit(f"{package} is not running")
    layer = pick_layer(args, package)
    if not layer:
        print(f"  ! no SurfaceFlinger layer with frames for {package}; pass --layer (see dumpsys SurfaceFlinger --list)")
    warmup = args.warmup if run == 1 else 0
    print(f"  run {run}: warm-up {warmup} s, then {args.seconds} s" + (f" (layer {layer})" if layer else ""))
    time.sleep(warmup)

    adb(args, "shell", "dumpsys", "gfxinfo", package, "reset", check=False)
    adb(args, "logcat", "-c", check=False)
    collector = PresentCollector()
    if layer:
        adb(args, "shell", "dumpsys", "SurfaceFlinger", "--latency-clear", f"'{layer}'", check=False)
    cpu: list[float] = []
    started = time.time()
    start_ns: int | None = None
    next_cpu = started
    while time.time() - started < args.seconds:
        if layer:
            period, presents = sf_latency(args, layer)
            if start_ns is None and presents:
                start_ns = presents[-1]
            collector.add(period, presents)
        if time.time() >= next_cpu:
            value = cpu_percent(args, pid)
            if value is not None:
                cpu.append(value)
            next_cpu = time.time() + 5.0
        time.sleep(args.poll)
    if start_ns is not None:
        collector.trim(start_ns)

    result: dict[str, object] = {"app": app, "package": package, "label": args.label, "scene": args.scene,
                                 "run": run, "seconds": args.seconds, "layer": layer}
    result.update(collector.result())
    result.update(gfxinfo(args, package))
    result["cpu_pct_avg"] = round(sum(cpu) / len(cpu), 1) if cpu else None
    result.update(summarize_kv(retra_kv(args)))
    return result


# ---------------------------------------------------------------- report

COLUMNS = [
    "present_fps", "present_p50_ms", "present_p95_ms", "present_p99_ms", "present_max_ms", "long_gaps",
    "gaps_over_50ms", "poll_holes", "retra_speed", "retra_work_p95_ms", "retra_core_ms", "retra_submit_ms",
    "retra_rewind_peak_ms", "retra_gaps_rewind", "retra_gaps_slow_frame", "retra_gaps_other",
    "retra_underruns", "retra_input_frame_ms", "retra_input_display_ms", "cpu_pct_avg", "ui_p95_ms",
]


def report(results: list[dict[str, object]]) -> None:
    groups: dict[tuple, list[dict[str, object]]] = {}
    for r in results:
        groups.setdefault((r.get("app"), r.get("label"), r.get("scene")), []).append(r)
    names = [f"{a}/{l or '-'}/{s or '-'}" for a, l, s in groups]
    width = max(14, *(len(n) + 2 for n in names)) if names else 14
    print("\nMedians over runs (counts: median per run)")
    print("metric".ljust(24) + "".join(n.rjust(width) for n in names))
    for key in COLUMNS:
        cells = []
        for runs in groups.values():
            values = [float(r[key]) for r in runs if isinstance(r.get(key), (int, float))]
            cells.append(f"{statistics.median(values):.2f}" if values else "-")
        if any(c != "-" for c in cells):
            print(key.ljust(24) + "".join(c.rjust(width) for c in cells))
    print("runs".ljust(24) + "".join(str(len(r)).rjust(width) for r in groups.values()))
    print("\nlong_gaps / present_*: SurfaceFlinger present times of the game surface.")
    print("retra_gaps_*: Retra's own EGL long gaps by cause (rewind ~12% by chance alone).")
    print("retra_input_*: software estimate, touch event -> first frame / display present.")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--app", action="append", default=[],
                        help="name=package to measure (repeat); default retra=com.retra.emulator")
    parser.add_argument("--label", default="", help="renderer/settings label, e.g. melonDS-HD2x, DSperate")
    parser.add_argument("--scene", default="", help="scene label, e.g. 2D-overworld, 3D-battle")
    parser.add_argument("--seconds", type=int, default=45, help="measured gameplay seconds per run (default 45)")
    parser.add_argument("--warmup", type=int, default=20, help="seconds to wait before measuring (default 20)")
    parser.add_argument("--repeat", type=int, default=3, help="runs per app (default 3)")
    parser.add_argument("--poll", type=float, default=0.5, help="SurfaceFlinger poll interval in s (default 0.5)")
    parser.add_argument("--layer", help="SurfaceFlinger layer name (default: the app's SurfaceView with frames)")
    parser.add_argument("--adb", default=shutil.which("adb") or "adb")
    parser.add_argument("--serial", help="device serial when several are attached")
    parser.add_argument("--json", default="ds-benchmark.json", help="results file; runs are appended")
    parser.add_argument("--report", action="store_true", help="only print the comparison of --json")
    args = parser.parse_args()

    stored: dict[str, object] = {"device": None, "results": []}
    if os.path.exists(args.json):
        with open(args.json, encoding="utf-8") as f:
            stored = json.load(f)
    if args.report:
        report(stored.get("results", []))
        return

    if not shutil.which(args.adb):
        raise SystemExit(f"adb not found ({args.adb}); put it on PATH or pass --adb <path to adb>")
    apps = [a.split("=", 1) for a in args.app] or [["retra", "com.retra.emulator"]]
    devices = [l for l in adb(args, "devices").splitlines()[1:] if l.strip().endswith("device")]
    if not devices:
        raise SystemExit("No device attached (adb devices lists none). Connect a phone with USB debugging.")
    model = adb(args, "shell", "getprop", "ro.product.model").strip()
    if stored.get("device") not in (None, model):
        print(f"! {args.json} holds results from {stored['device']}; compare only runs from one phone")
    stored["device"] = model
    print(f"Device: {model}; warm-up {args.warmup} s, {args.seconds} s x {args.repeat} per app")

    for name, package in apps:
        input(f"\n[{name} {args.label} {args.scene}] Start the game in {package} at the scene, "
              f"leave it in front, then press Enter...")
        for run in range(1, args.repeat + 1):
            result = measure(args, name, package, run)
            stored.setdefault("results", []).append(result)
            with open(args.json, "w", encoding="utf-8") as f:
                json.dump(stored, f, indent=2)
            shown = {k: result[k] for k in COLUMNS if k in result}
            print("   ", json.dumps(shown))
    report(stored["results"])
    print(f"\nWrote {args.json}")


if __name__ == "__main__":
    main()
