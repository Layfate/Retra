#!/usr/bin/env python3
"""Measure Nintendo DS gameplay on a phone: Retra against PokeDaisy (or any app).

Both apps are measured the same way, one after the other, on the same phone:

  1. Start the game in the app (same ROM, same spot, same settings: 1x speed,
     same render scale, frame skip off) and leave it running in front.
  2. Press Enter here. The script resets the app's frame statistics, waits
     --seconds of gameplay and then reads:
       - frames drawn, janky frames and frame-time percentiles (dumpsys gfxinfo),
       - CPU use of the app's process (top),
       - memory (PSS, dumpsys meminfo),
       - battery drain over the run (dumpsys battery, in mA when the phone reports it),
       - Retra only: its own DS performance overlay line (logcat tag RetraPerf)
         when the overlay is on (Settings > Advanced > Nintendo DS).
  3. Repeat for the next app. A table compares them at the end, and
     --json writes the raw numbers.

Needs adb on PATH (or --adb) and one phone attached with USB debugging. Run
each app a few times and compare medians: one run is noisy.

  python3 tools/ds-benchmark/ds_benchmark.py --seconds 60 \\
      --app retra=com.retra.emulator --app pokedaisy=com.pokedaisy.app
"""
from __future__ import annotations

import argparse
import json
import re
import shutil
import subprocess
import sys
import time


def adb(args: argparse.Namespace, *cmd: str, check: bool = True) -> str:
    proc = subprocess.run([args.adb, *(["-s", args.serial] if args.serial else []), *cmd],
                          text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if check and proc.returncode:
        sys.stderr.write(proc.stderr)
        raise SystemExit(f"adb {' '.join(cmd)} failed")
    return proc.stdout


def pid_of(args: argparse.Namespace, package: str) -> str:
    return adb(args, "shell", "pidof", package, check=False).strip().split(" ")[0]


def battery_current_ua(args: argparse.Namespace) -> int | None:
    raw = adb(args, "shell", "cat", "/sys/class/power_supply/battery/current_now", check=False).strip()
    try:
        return abs(int(raw))
    except ValueError:
        return None


def battery_level(args: argparse.Namespace) -> int | None:
    match = re.search(r"level: (\d+)", adb(args, "shell", "dumpsys", "battery"))
    return int(match.group(1)) if match else None


def gfxinfo(args: argparse.Namespace, package: str) -> dict[str, float]:
    text = adb(args, "shell", "dumpsys", "gfxinfo", package)
    out: dict[str, float] = {}
    for key, pattern in {
        "frames": r"Total frames rendered: (\d+)",
        "janky": r"Janky frames: (\d+)",
        "p50_ms": r"50th percentile: (\d+)ms",
        "p90_ms": r"90th percentile: (\d+)ms",
        "p95_ms": r"95th percentile: (\d+)ms",
        "p99_ms": r"99th percentile: (\d+)ms",
        "slow_ui": r"Number Slow UI thread: (\d+)",
        "slow_draw": r"Number Slow issue draw commands: (\d+)",
        "missed_vsync": r"Number Missed Vsync: (\d+)",
    }.items():
        match = re.search(pattern, text)
        if match:
            out[key] = float(match.group(1))
    return out


def cpu_percent(args: argparse.Namespace, pid: str) -> float | None:
    if not pid:
        return None
    text = adb(args, "shell", "top", "-b", "-n", "1", "-p", pid, check=False)
    for line in text.splitlines():
        cols = line.split()
        if cols and cols[0] == pid:
            # toybox top: PID USER PR NI VIRT RES SHR S %CPU %MEM TIME+ ARGS
            try:
                return float(cols[8])
            except (IndexError, ValueError):
                return None
    return None


def pss_mb(args: argparse.Namespace, package: str) -> float | None:
    match = re.search(r"TOTAL PSS:\s+(\d+)|TOTAL\s+(\d+)", adb(args, "shell", "dumpsys", "meminfo", package))
    if not match:
        return None
    return int(match.group(1) or match.group(2)) / 1024.0


def measure(args: argparse.Namespace, name: str, package: str) -> dict[str, object]:
    input(f"\n[{name}] Start a DS game in {package}, leave it running in front, then press Enter...")
    pid = pid_of(args, package)
    if not pid:
        raise SystemExit(f"{package} is not running")
    adb(args, "shell", "dumpsys", "gfxinfo", package, "reset")
    adb(args, "logcat", "-c", check=False)
    level_before = battery_level(args)
    currents: list[int] = []
    cpu: list[float] = []
    started = time.time()
    while time.time() - started < args.seconds:
        current = battery_current_ua(args)
        if current is not None:
            currents.append(current)
        value = cpu_percent(args, pid)
        if value is not None:
            cpu.append(value)
        time.sleep(min(5.0, max(1.0, args.seconds / 12)))
    result: dict[str, object] = {"app": name, "package": package, "seconds": args.seconds}
    result.update(gfxinfo(args, package))
    frames = float(result.get("frames", 0) or 0)
    result["fps"] = round(frames / args.seconds, 1) if frames else None
    if frames:
        result["janky_pct"] = round(100.0 * float(result.get("janky", 0)) / frames, 2)
    result["cpu_pct_avg"] = round(sum(cpu) / len(cpu), 1) if cpu else None
    result["pss_mb"] = pss_mb(args, package)
    result["battery_ma_avg"] = round(sum(currents) / len(currents) / 1000.0, 1) if currents else None
    level_after = battery_level(args)
    if level_before is not None and level_after is not None:
        result["battery_level_drop"] = level_before - level_after
    perf = [line for line in adb(args, "logcat", "-d", "-s", "RetraPerf", check=False).splitlines() if "RetraPerf" in line]
    if perf:
        result["retra_perf_last"] = perf[-1].split("RetraPerf", 1)[1].lstrip(": ").strip()
    return result


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--app", action="append", default=[],
                        help="name=package to measure (repeat); default: Retra and PokeDaisy")
    parser.add_argument("--seconds", type=int, default=60, help="gameplay seconds per app (default 60)")
    parser.add_argument("--adb", default=shutil.which("adb") or "adb")
    parser.add_argument("--serial", help="device serial when several are attached")
    parser.add_argument("--json", help="write the results to this file")
    args = parser.parse_args()

    if not shutil.which(args.adb):
        raise SystemExit(f"adb not found ({args.adb}); put it on PATH or pass --adb <path to adb>")
    apps = [a.split("=", 1) for a in args.app] or [["retra", "com.retra.emulator"], ["pokedaisy", "com.pokedaisy.app"]]
    devices = [l for l in adb(args, "devices").splitlines()[1:] if l.strip().endswith("device")]
    if not devices:
        raise SystemExit("No device attached (adb devices lists none). Connect a phone with USB debugging.")
    model = adb(args, "shell", "getprop", "ro.product.model").strip()
    print(f"Device: {model}; {args.seconds} s per app")

    results = [measure(args, name, package) for name, package in apps]
    keys = ["fps", "janky_pct", "p50_ms", "p90_ms", "p95_ms", "p99_ms", "missed_vsync", "cpu_pct_avg", "pss_mb",
            "battery_ma_avg", "battery_level_drop"]
    print("\n" + "metric".ljust(20) + "".join(str(r["app"]).rjust(14) for r in results))
    for key in keys:
        print(key.ljust(20) + "".join(str(r.get(key, "-")).rjust(14) for r in results))
    for r in results:
        if "retra_perf_last" in r:
            print(f"{r['app']} overlay: {r['retra_perf_last']}")
    if args.json:
        with open(args.json, "w", encoding="utf-8") as f:
            json.dump({"device": model, "results": results}, f, indent=2)
        print(f"Wrote {args.json}")


if __name__ == "__main__":
    main()
