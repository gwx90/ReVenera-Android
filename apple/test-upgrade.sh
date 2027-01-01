#!/usr/bin/env bash
# Opt-in, after prepare.sh or macOS/build.sh Debug. No installed user device
# or real library is ever selected, including on a developer's own Mac.
set -euo pipefail
cd "$(dirname "$0")/.."
model=${1:-}
case "$model" in
    Mac|iPhone|iPad) ;;
    *) echo "Usage: $0 Mac|iPhone|iPad" >&2; exit 2 ;;
esac

old=b2a8baa382742b718c0965949da825dee166db7b
git cat-file -e "$old^{commit}" || { echo "Check out the full history for the previous build." >&2; exit 2; }
echo "Testing $model upgrade $old -> $(git rev-parse HEAD) -> $old"
temporary=$(mktemp -d)
device=
cleanup() {
    if [[ -n "$device" ]]; then
        xcrun simctl shutdown "$device" || true
        xcrun simctl delete "$device" || true
    fi
    rm -r "$temporary"
}
trap cleanup EXIT
before="$temporary/previous"
now="$temporary/current"
mkdir -p "$before" "$now"
git archive "$old" -- apple protocol ReVenera-Core core/jsengine/src/main | tar -x -C "$before"
git archive HEAD -- apple protocol/reading | tar -x -C "$now"
python3 -B apple/Tests/Upgrade/prepare.py "$temporary" "$model"
unset REVENERA_CORE_TARGET CARGO_TARGET_DIR
arch=$(uname -m)

if [[ "$model" == Mac ]]; then
    export MACOSX_DEPLOYMENT_TARGET=14.0
    python3 -B "$before/ReVenera-Core/build_swift.py" --shelf
    mkdir -p "$now/ReVenera-Core/target/bindings"
    cp -R ReVenera-Core/target/bindings/host "$now/ReVenera-Core/target/bindings/"
    REVENERA_PREVIOUS_SWIFT_HOST="$before/ReVenera-Core/target/bindings/host" apple/test-continuity.sh upgrade
    for path in "$before" "$now"; do
        mkdir -p "$path/apple/build"
        cp -R apple/build/Mac.xcassets apple/build/HomeSamples "$path/apple/build/"
        version=3
        if [[ "$path" == "$now" ]]; then version=4; fi
        xcodebuild -project "$path/apple/macOS/ReVeneraMac.xcodeproj" -scheme ReVeneraMac \
            -configuration Debug -destination "platform=macOS,arch=$arch" \
            -derivedDataPath "$path/derived" CURRENT_PROJECT_VERSION="$version" CONFIGURATION_BUILD_DIR="$path/output" build
        codesign --verify --deep --strict "$path/output/ReVenera.app"
    done
    python3 -B - "$temporary" <<'PY'
from pathlib import Path
import sys
sys.path.insert(0, "apple/macOS")
import review

for variant, phase in (("previous", "Previous"), ("current", "Current"), ("previous", "Rollback")):
    review.APP = Path(sys.argv[1]) / variant / "output/ReVenera.app/Contents/MacOS/ReVenera"
    expected = {"Upgrade-" + phase}
    if phase == "Current":
        expected.add("Upgrade-Advanced")
    review.check("-reviewReader", expected, phase)
PY
    exit 0
fi

# Build only the old simulator architecture. The previous Rust code, Swift
# binding and simulator framework remain separate from the current products.
(
    cd "$before/ReVenera-Core"
    python3 -B - "$arch" <<'PY'
import sys
import build_swift as b
arch = sys.argv[1]
sdk = "iphonesimulator"
b.SLICES = {sdk: {arch: b.SLICES[sdk][arch]}}
b.prepare("shelf")
b.build_rust("shelf")
b.build_apple()
PY
)
mkdir -p "$now/ReVenera-Core/target/apple"
cp -R ReVenera-Core/target/apple/ReVeneraCore.xcframework "$now/ReVenera-Core/target/apple/"
for path in "$before" "$now"; do
    mkdir -p "$path/apple/build"
    cp -R apple/build/Assets.xcassets "$path/apple/build/"
done

device=$(python3 -B - "$model" <<'PY'
import json
import subprocess
import sys
import uuid
sys.path.insert(0, "apple")
import simulator

sdk = subprocess.check_output(["xcrun", "--sdk", "iphonesimulator", "--show-sdk-version"], text=True).strip()
inventory = json.loads(subprocess.check_output(["xcrun", "simctl", "list", "--json"]))
inventory["devices"] = {}
kind, runtime = simulator.choose(inventory, sdk, sys.argv[1])
subprocess.run(["xcrun", "simctl", "create", "ReVenera-Upgrade-" + str(uuid.uuid4()), kind, runtime], check=True)
PY
)
xcrun simctl bootstatus "$device" -b
if [[ "${REVENERA_WAIT_FOR_DISPLAY:-0}" == 1 ]]; then python3 -B apple/simulator.py --wait-for-display "$device"; fi
results=$(mktemp -d "$PWD/apple/build/Tests.XXXXXXXX")
install_and_test() {
    local path=$1 phase=$2 version=3 installed
    if [[ "$path" == "$now" ]]; then version=4; fi
    xcodebuild -project "$path/apple/ReVenera.xcodeproj" -scheme ReVenera -configuration Debug \
        -derivedDataPath "$path/derived" -destination "platform=iOS Simulator,id=$device" \
        CURRENT_PROJECT_VERSION="$version" EXCLUDED_SOURCE_FILE_NAMES=HomeSamples -parallel-testing-enabled NO \
        -only-testing:ReVeneraUITests/ReaderUITests/"test$phase" \
        -resultBundlePath "$results/$phase.xcresult" test
    local app
    app=$(xcrun simctl get_app_container "$device" com.github.gwx90.ReVenera.HomePrototype app)
    test -d "$app" && test ! -e "$app/HomeSamples" || { echo "Unexpected samples in $phase" >&2; exit 1; }
    installed=$(/usr/bin/plutil -extract CFBundleVersion raw -o - "$app/Info.plist")
    if [[ "$installed" != "$version" ]]; then echo "Incorrect $phase app build $installed" >&2; exit 1; fi
    echo "$phase installed build $installed without HomeSamples"
}
install_and_test "$before" Previous
install_and_test "$now" Current
install_and_test "$before" Rollback
