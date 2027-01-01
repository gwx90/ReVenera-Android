"""Select a CoreSimulator device even when xcodebuild lists only placeholders."""
import json
import os
import subprocess
import sys
import tempfile
import time
from pathlib import Path


def choose(inventory, sdk, model):
    """Return (device ID, None), or a compatible (device type, runtime) for an empty runner."""
    major = int(sdk.split(".")[0])
    prefix = "com.apple.CoreSimulator.SimDeviceType." + model
    runtimes = [r for r in inventory["runtimes"]
                if r["isAvailable"] and ".iOS-" in r["identifier"]
                and 16 <= int(r["version"].split(".")[0]) <= major]
    runtimes.sort(key=lambda r: (r["version"] == sdk, tuple(map(int, r["version"].split(".")))), reverse=True)
    for runtime in runtimes:
        for device in inventory["devices"].get(runtime["identifier"], []):
            if device["isAvailable"] and device["deviceTypeIdentifier"].startswith(prefix):
                return device["udid"], None
    for runtime in runtimes:
        for device in runtime.get("supportedDeviceTypes", []):
            if device["identifier"].startswith(prefix):
                return device["identifier"], runtime["identifier"]
    raise ValueError(f"Install an iOS Simulator runtime compatible with SDK {sdk} and create an {model}.")


def visible_content(gray):
    """Check the outer quarters of a 32x32 preview, outside the boot logo and progress bar."""
    edges = gray[:256] + gray[-256:]
    return max(edges) - min(edges) >= 32


def wait_for_display(device, timeout=480):
    # Only the hosted UI job needs Pillow. Don't retain any simulator images.
    from PIL import Image

    deadline = time.monotonic() + timeout
    with tempfile.TemporaryDirectory() as directory:
        screen = Path(directory) / "display.png"
        while time.monotonic() < deadline:
            screen.unlink(missing_ok=True)
            try:
                result = subprocess.run(["xcrun", "simctl", "io", device, "screenshot", str(screen)],
                                        capture_output=True, timeout=30)
            except subprocess.TimeoutExpired:
                continue
            if result.returncode == 0:
                with Image.open(screen) as frame:
                    if visible_content(frame.convert("L").resize((32, 32)).tobytes()):
                        print("Simulator display ready for UI tests", flush=True)
                        return
            time.sleep(3)
    sys.exit("Simulator display still unavailable after boot. UI tests have not started.")


if __name__ == "__main__":
    if sys.argv[1] == "--wait-for-display":
        wait_for_display(sys.argv[2])
        sys.exit(0)
    model = sys.argv[1]
    sdk = subprocess.check_output(["xcrun", "--sdk", "iphonesimulator", "--show-sdk-version"], text=True).strip()
    inventory = json.loads(subprocess.check_output(["xcrun", "simctl", "list", "--json"]))
    fresh = os.environ.get("REVENERA_FRESH_SIMULATOR") == "1"
    if fresh:
        inventory["devices"] = {}
    try:
        device, runtime = choose(inventory, sdk, model)
    except ValueError as error:
        sys.exit(str(error))
    if runtime is None:
        print(device)
    elif fresh or os.environ.get("GITHUB_ACTIONS") == "true":
        subprocess.run(["xcrun", "simctl", "create", "ReVenera " + model, device, runtime], check=True)
    else:
        sys.exit(f"Create an {model} simulator in Xcode for {runtime}.")
