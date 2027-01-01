#!/usr/bin/env bash
# Verify Rust and rollback on the same fresh offline emulator. Never clear user data.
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
for enabled in true false; do
    ./gradlew "$@" "-PreveneraRustLayout=$enabled" "-PreveneraRustRules=$enabled" \
        :app:assembleFossDebug :app:assembleFossDebugAndroidTest
    check_device
    if [[ $enabled == true ]]; then
        backend=RustContentRules
        device install -t "$apk"
        device install -t "$tests"
    else
        # Replace only the APKs this run installed. The source directory and login survive.
        backend=KotlinContentRules
        verify_package "$app" "$app_sha"
        verify_package "$app.test" "$test_sha"
        device install -t -r "$apk"
        device install -t -r "$tests"
    fi
    app_sha=$(digest "$apk")
    test_sha=$(digest "$tests")
    verify_package "$app" "$app_sha"
    verify_package "$app.test" "$test_sha"
    device shell am force-stop "$app"
    output=$(device shell am instrument -w -r \
        -e class com.github.gwx90.revenera.SharedCoreDeviceTest -e expectedRules "$backend" \
        "$app.test/androidx.test.runner.AndroidJUnitRunner") || fail "$output"
    echo "$output"
    grep -Fq "verifiedRules=$backend" <<< "$output" || fail "Missing completion for $backend"
    grep -Fq 'OK (1 test)' <<< "$output" || fail "Failed for $backend"
    grep -q '^INSTRUMENTATION_CODE: -1$' <<< "$output" || fail "Runner failed for $backend"
    check_device
done
