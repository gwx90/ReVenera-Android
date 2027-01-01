#!/usr/bin/env bash
# Run on a fresh, offline Android emulator. Never clear or replace an existing app.
set -euo pipefail
cd "$(dirname "$0")/.."

fail() { echo "$*" >&2; exit 1; }
[[ ${1:-} =~ ^emulator-[0-9]+$ ]] || fail "Usage: $0 emulator-5554 [--reading] [Gradle options...]"
serial=$1
shift
phases=(install restart offline)
if [[ ${1:-} == --reading ]]; then
    phases=(hideAll readHidden)
    shift
fi
device() { adb -s "$serial" "$@"; }
app=com.github.gwx90.revenera.foss.dev
[[ $(device shell getprop ro.kernel.qemu) == 1 ]] || fail "Use a dedicated emulator."
abi=$(device shell getprop ro.product.cpu.abi)
[[ $abi == x86_64 || $abi == arm64-v8a ]] || fail "Unsupported ABI: $abi"
installed=$(device shell pm list packages "$app")
[[ -z $installed ]] || fail "Use a fresh emulator. Found $installed"

offline() {
    device shell dumpsys connectivity | grep -E 'Active default network: none[[:space:]]*$' ||
        fail "Disable networking on the test emulator first."
}
offline
./gradlew "$@" :app:assembleFossDebug :app:assembleFossDebugAndroidTest
apk=app/build/outputs/apk/foss/debug/app-foss-$abi-debug.apk
device install -t "$apk"
device install -t app/build/outputs/apk/androidTest/foss/debug/app-foss-debug-androidTest.apk

verify_apk() {
    local path digest
    path=$(device shell pm path "$app")
    [[ $path == package:/*/base.apk ]] || fail "Expected a single APK for $app"
    digest=$(device shell sha256sum "${path#package:}")
    [[ ${digest%% *} == "$expected" ]] || fail "Installed APK changed"
    echo "Verified $abi APK $expected"
}
if command -v sha256sum >/dev/null; then
    expected=$(sha256sum "$apk")
else
    expected=$(shasum -a 256 "$apk")
fi
expected=${expected%% *}
verify_apk
for phase in "${phases[@]}"; do
    offline
    device shell am force-stop "$app"
    echo "Running $phase"
    output=$(device shell am instrument -w -r \
        -e class com.github.gwx90.revenera.HomeAcceptanceTest -e homePhase "$phase" \
        "$app.test/androidx.test.runner.AndroidJUnitRunner") || fail "$output"
    echo "$output"
    grep -Fq "homePassed=$phase pid=" <<< "$output" || fail "Missing completion for $phase"
    grep -Fq 'OK (1 test)' <<< "$output" || fail "Test failed for $phase"
    grep -q '^INSTRUMENTATION_CODE: -1$' <<< "$output" || fail "Runner failed for $phase"
done
offline
verify_apk
