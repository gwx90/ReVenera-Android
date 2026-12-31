"""Select a CoreSimulator device even when xcodebuild lists only placeholders."""
import json
import os
import subprocess
import sys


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


if __name__ == "__main__":
    model = sys.argv[1]
    sdk = subprocess.check_output(["xcrun", "--sdk", "iphonesimulator", "--show-sdk-version"], text=True).strip()
    inventory = json.loads(subprocess.check_output(["xcrun", "simctl", "list", "--json"]))
    try:
        device, runtime = choose(inventory, sdk, model)
    except ValueError as error:
        sys.exit(str(error))
    if runtime is None:
        print(device)
    elif os.environ.get("GITHUB_ACTIONS") == "true":
        subprocess.run(["xcrun", "simctl", "create", "ReVenera " + model, device, runtime], check=True)
    else:
        sys.exit(f"Create an {model} simulator in Xcode for {runtime}.")
