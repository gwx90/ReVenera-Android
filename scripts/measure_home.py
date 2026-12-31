#!/usr/bin/env python3
"""Compare release splits or measure a cold start of the installed app on a test device."""
import argparse
import json
from pathlib import Path
import re
from statistics import median
import subprocess
import time
from zipfile import ZipFile


def package_sizes(root, rust):
    sizes = {}
    for flavor in ("foss", "fcm"):
        for abi in ("arm64-v8a", "x86_64"):
            name = f"app-{flavor}-{abi}-release"
            files = [p for p in root.rglob(name + "*.apk") if p.stem in (name, name + "-unsigned")]
            if len(files) != 1:
                raise ValueError(f"expected one split for {name} under {root}")
            apk = files[0]
            libs = ("librevenera_core.so", "libjnidispatch.so")
            expected = {f"lib/{abi}/{lib}" for lib in libs} if rust else set()
            with ZipFile(apk) as z:
                if {n for n in z.namelist() if n.endswith(libs)} != expected:
                    raise ValueError(f"unexpected bridge libraries in {apk}")
            sizes[apk.name] = apk.stat().st_size
    return sizes


def compare(kotlin, rust):
    before = package_sizes(kotlin, rust=False)
    after = package_sizes(rust, rust=True)
    if before.keys() != after.keys():
        raise ValueError("use matching APK names and signing configurations")
    return {apk: {"kotlin": size, "rust": after[apk], "deltaBytes": after[apk] - size}
            for apk, size in before.items()}


def cold_time(output, component):
    fields = dict(re.findall(r"^(\w+): (.+)$", output, re.M))
    if (fields.get("Status") != "ok" or fields.get("LaunchState") != "COLD"
            or fields.get("Activity") != component or not fields.get("TotalTime", "").isdigit()):
        raise ValueError(f"no confirmed cold start of {component}: {output}")
    return int(fields["TotalTime"])


def first_frame_time(events, stats, component, pid, since):
    """A separate metric for slow emulators. Use the device's monotonic clock throughout."""
    package = re.escape(component.split("/")[0])
    pattern = (rf"^\s*(\d+\.\d+)\s+.*am_proc_start\s*:\s*\[\d+,{pid},\d+,{package},"
               rf"[^,]*activity,\{{{package}/(?:{package})?\.LauncherWrite\}}")
    starts = [float(t) for t in re.findall(pattern, events, re.M) if float(t) >= since]
    if len(starts) != 1:
        raise ValueError("no unique fresh launcher process")
    window = stats.partition("Window: " + component + "\n")[2].partition("\nWindow: ")[0]
    count = re.search(r"Total frames rendered: (\d+)", window)
    if not count or int(count[1]) == 0:
        return None
    parts = window.split("---PROFILEDATA---")
    if len(parts) < 3:
        raise ValueError("missing frame statistics")
    header, *rows = parts[1].strip().splitlines()
    if len(rows) > int(count[1]):
        return None  # Re-read once the pending frame is accounted for.
    if len(rows) < int(count[1]):
        raise ValueError("frame history truncated")
    completed = int(rows[0].split(",")[header.split(",").index("FrameCompleted")])
    if completed in (0, 2**63 - 1):
        return None
    duration = round(completed / 1_000_000 - starts[0] * 1000)
    if duration <= 0:
        raise ValueError("inconsistent process and frame timestamps")
    return duration


def measure(serial, flavor, runs, rust, frame=False):
    if runs < 1:
        raise ValueError("expected at least one run")

    def shell(*args):
        return subprocess.check_output(["adb", "-s", serial, "shell", *args], text=True, timeout=480).strip()

    package = f"com.github.gwx90.revenera.{flavor}"
    component = package + "/com.github.gwx90.revenera.MainActivity"
    times = []
    for _ in range(runs):
        if frame:
            since = float(shell("cat", "/proc/uptime").split()[0])
        # MainActivity accepts share and deep-link intents. The default icon handles MAIN.
        output = shell("am", "start", "-W", "-S", "-a", "android.intent.action.MAIN",
                       "-c", "android.intent.category.LAUNCHER", "-n", package + "/.LauncherWrite")
        if not frame:
            duration = cold_time(output, component)
        pid = shell("pidof", "-s", package)
        if not pid.isdigit():
            raise ValueError("app did not stay running")
        if frame:
            events = shell("logcat", "-b", "events", "-d", "-v", "monotonic", "-s", "am_proc_start:I")
            deadline = time.monotonic() + 180
            while True:
                stats = shell("dumpsys", "gfxinfo", package, "framestats")
                duration = first_frame_time(events, stats, component, pid, since)
                if duration is not None:
                    break
                if time.monotonic() >= deadline:
                    raise ValueError("no first frame of the main activity")
                time.sleep(1)
        deadline = time.monotonic() + 90
        while True:
            status = shell("logcat", "-d", "--pid=" + pid, "-s", "ReVeneraLayout:I")
            if "UNAVAILABLE" in status or "MISMATCH" in status or "SHADOW_MATCH" in status:
                raise ValueError("unexpected layout fallback or debug comparison")
            if ("RUST_ACTIVE" in status) == rust:
                break
            if not rust or time.monotonic() >= deadline:
                raise ValueError("could not confirm the selected layout implementation")
            time.sleep(1)
        if shell("pidof", "-s", package) != pid:
            raise ValueError("app restarted during the check")
        times.append(duration)
    metric = "processToFirstFrameMs" if frame else "totalTimeMs"
    return {"package": package, "rust": rust, "android": shell("getprop", "ro.build.version.release"),
            "abi": shell("getprop", "ro.product.cpu.abi"), metric: times, "medianMs": median(times)}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    sizes = commands.add_parser("sizes")
    sizes.add_argument("kotlin", type=Path)
    sizes.add_argument("rust", type=Path)
    cold = commands.add_parser("cold", help="force-stop and launch an installed test build")
    cold.add_argument("--serial", required=True)
    cold.add_argument("--flavor", choices=["foss", "fcm"], default="foss")
    cold.add_argument("--runs", type=int, default=3)
    cold.add_argument("--rust", action="store_true")
    cold.add_argument("--frame", action="store_true", help="measure process start to first frame instead of TotalTime")
    args = parser.parse_args()
    result = (compare(args.kotlin, args.rust) if args.command == "sizes"
              else measure(args.serial, args.flavor, args.runs, args.rust, args.frame))
    print(json.dumps(result, indent=2))
