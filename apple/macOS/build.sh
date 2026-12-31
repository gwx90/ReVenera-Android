#!/usr/bin/env bash
# Run apple/verify.sh on this Mac before building either configuration.
set -euo pipefail
cd "$(dirname "$0")"
configuration=${1:-Debug}
case "$configuration" in
    Debug|Release) ;;
    *) echo "Usage: $0 [Debug|Release]" >&2; exit 2 ;;
esac

host=../../ReVenera-Core/target/bindings/host
if [[ ! -f "$host/libReVeneraCore.dylib" || ! -f "$host/ReVeneraCore.swiftmodule" ]]; then
    echo "Run apple/verify.sh on this Mac to build the native Swift and Rust bindings." >&2
    exit 1
fi
python3 -B ../prepare_samples.py
python3 -B - <<'PY'
import json
from pathlib import Path
import subprocess

catalog = Path("../build/Mac.xcassets")
icons = catalog / "AppIcon.appiconset"
icons.mkdir(parents=True, exist_ok=True)
info = {"version": 1, "author": "xcode"}
(catalog / "Contents.json").write_text(json.dumps({"info": info}))
images = []
for size in (16, 32, 128, 256, 512):
    for scale in (1, 2):
        pixels = str(size * scale)
        name = f"Icon-{size}@{scale}x.png"
        subprocess.run(["sips", "-z", pixels, pixels, "../../docs/images/logo.png",
                        "--out", icons / name], check=True, stdout=subprocess.DEVNULL)
        images.append({"filename": name, "idiom": "mac", "size": f"{size}x{size}", "scale": f"{scale}x"})
(icons / "Contents.json").write_text(json.dumps({"info": info, "images": images}))
PY

build="$(cd ../build && pwd)"
# Keep the public output path, but never carry Debug resources into Release.
output="$build/macOS/$configuration"
xcodebuild -project ReVeneraMac.xcodeproj -scheme ReVeneraMac -configuration "$configuration" \
    -destination "platform=macOS,arch=$(uname -m)" -derivedDataPath "$build/MacDerivedData" \
    CONFIGURATION_BUILD_DIR="$output" build

app="$output/ReVenera.app"
codesign --verify --deep --strict "$app"
codesign --display --entitlements - --xml "$app" | python3 -c '
import plistlib, sys
actual = plistlib.loads(sys.stdin.buffer.read())
with open("ReVeneraMac.entitlements", "rb") as file:
    for key, value in plistlib.load(file).items():
        if actual.get(key) != value:
            sys.exit("Unexpected signed entitlement: " + key)
'
test -f "$app/Contents/Frameworks/libReVeneraCore.dylib"
if [[ "$configuration" == Release ]]; then
    test ! -e "$app/Contents/Resources/HomeSamples"
    test ! -e "$app/Contents/MacOS/ReVenera.debug.dylib"
else
    for sample in ../build/HomeSamples/*.json; do
        cmp "$sample" "$app/Contents/Resources/HomeSamples/${sample##*/}"
    done
fi
echo "Built $app"
