#!/usr/bin/env bash
# Upgrade an actual Kotlin-layout build to the Rust client on one fresh offline emulator. Never clear user data.
set -euo pipefail
cd "$(dirname "$0")/.."
fail() { echo "$*" >&2; exit 1; }
[[ ${1:-} =~ ^emulator-[0-9]+$ ]] || fail "Usage: $0 emulator-5554 [Gradle options...]"
serial=$1
shift
device() { adb -s "$serial" "$@"; }
app=com.github.gwx90.revenera.foss.dev
check_device() {
    [[ $(device shell getprop ro.kernel.qemu) == 1 ]] || fail "Use a dedicated emulator."
    device shell dumpsys connectivity | grep -E 'Active default network: none[[:space:]]*$' ||
        fail "Disable emulator networking first."
}
check_device
abi=$(device shell getprop ro.product.cpu.abi)
[[ $abi == x86_64 || $abi == arm64-v8a ]] || fail "Unsupported ABI: $abi"
[[ -z $(device shell pm list packages "$app") ]] || fail "Use a fresh emulator without $app."
apk=app/build/outputs/apk/foss/debug/app-foss-$abi-debug.apk
tests=app/build/outputs/apk/androidTest/foss/debug/app-foss-debug-androidTest.apk
digest() {
    if command -v sha256sum >/dev/null; then sha256sum "$1"; else shasum -a 256 "$1"; fi | cut -d' ' -f1
}
verify_package() {
    local path
    path=$(device shell pm path "$1")
    [[ $path == package:/*/base.apk ]] || fail "Expected a single APK for $1"
    [[ $(device shell sha256sum "${path#package:}" | cut -d' ' -f1) == "$2" ]] || fail "Unexpected package for $1"
}
instrument() {
    local class=$1 key=$2 phase=$3 marker=$4 output
    check_device
    device shell am force-stop "$app"
    echo "Running $class $phase"
    output=$(device shell am instrument -w -r \
        -e class "com.github.gwx90.revenera.$class" -e "$key" "$phase" \
        "$app.test/androidx.test.runner.AndroidJUnitRunner") || fail "$output"
    echo "$output"
    grep -Fq "$marker=$phase" <<< "$output" || fail "Missing completion for $phase"
    grep -Fq 'OK (1 test)' <<< "$output" || fail "Failed for $phase"
    grep -q '^INSTRUMENTATION_CODE: -1$' <<< "$output" || fail "Runner failed for $phase"
    check_device
}

# Last default Kotlin layout with B1 on Rust. Build its own matching instrumentation.
baseline=25871f772f67a1410107366c366c1f40932f4c3c
work=$(mktemp -d)
git worktree add --detach "$work/legacy" "$baseline" || { rmdir "$work"; fail "Need full Git history"; }
trap 'git worktree remove "$work/legacy" && rmdir "$work"' EXIT
assemble() {
    ./gradlew "$@" :app:assembleFossDebug :app:assembleFossDebugAndroidTest
    python3 -B scripts/android_bridge.py foss
}
(cd "$work/legacy" && assemble "$@")
check_device
[[ -z $(device shell pm list packages "$app") ]] || fail "Unexpected install while building"
app_sha=$(digest "$work/legacy/$apk")
test_sha=$(digest "$work/legacy/$tests")
device install -t "$work/legacy/$apk"
device install -t "$work/legacy/$tests"
verify_package "$app" "$app_sha"
verify_package "$app.test" "$test_sha"
instrument HomeAcceptanceTest homePhase install homePassed
instrument SharedCoreDeviceTest rulesPhase install verifiedRules

assemble "$@"
check_device
# Replace only this run's APKs, retaining the source directory, login, slots and grants.
[[ $(digest "$apk") != "$app_sha" ]] || fail "Upgrade produced an identical APK"
verify_package "$app" "$app_sha"
verify_package "$app.test" "$test_sha"
device install -t -r "$apk"
device install -t -r "$tests"
verify_package "$app" "$(digest "$apk")"
verify_package "$app.test" "$(digest "$tests")"
instrument SharedCoreDeviceTest rulesPhase restore verifiedRules
instrument HomeAcceptanceTest homePhase restart homePassed
echo "PASS Kotlin-to-Rust layout upgrade, instance grants, grouped resume and offline source isolation"
