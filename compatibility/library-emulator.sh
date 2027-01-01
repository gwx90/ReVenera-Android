#!/usr/bin/env bash
# Run against a new offline emulator. Keep personal installations untouched.
set -euo pipefail
cd "$(dirname "$0")/.."
fail() { echo "$*" >&2; exit 1; }
[[ $# == 2 && $1 =~ ^emulator-[0-9]+$ ]] || fail "Usage: $0 emulator-5554 path/to/prior-foss-debug.apk"
serial=$1
prior=$2
app=com.github.gwx90.revenera.foss.dev
device() { adb -s "$serial" "$@"; }
check_device() {
    [[ $(device shell getprop ro.kernel.qemu) == 1 ]] || fail "Expected a dedicated emulator"
    device shell dumpsys connectivity | grep -E 'Active default network: none[[:space:]]*$' ||
        fail "Disable emulator networking first"
}
digest() {
    if command -v sha256sum >/dev/null; then sha256sum "$1"; else shasum -a 256 "$1"; fi | cut -d' ' -f1
}
verify() {
    local path
    path=$(device shell pm path "$1")
    [[ $path == package:/*/base.apk ]] || fail "Expected a single APK"
    [[ $(device shell sha256sum "${path#package:}" | cut -d' ' -f1) == "$2" ]] || fail "Unexpected package installed"
}
phase() {
    check_device
    verify "$app" "$installed"
    verify "$app.test" "$suite"
    device shell am force-stop "$app"
    local result
    result=$(device shell am instrument -w -r -e class com.github.gwx90.revenera.HomeAcceptanceTest \
        -e homePhase "$1" "$app.test/androidx.test.runner.AndroidJUnitRunner")
    echo "$result"
    grep -Fq "homePassed=$1 pid=" <<< "$result" || fail "No completion marker for $1"
    grep -Fq 'OK (1 test)' <<< "$result" || fail "Failed $1"
    grep -q '^INSTRUMENTATION_CODE: -1$' <<< "$result" || fail "Runner failed"
    check_device
}
replace() {
    check_device
    verify "$app" "$installed"
    device install -t -r "$1"
    installed=$(digest "$1")
}
check_device
abi=$(device shell getprop ro.product.cpu.abi)
[[ $abi == x86_64 || $abi == arm64-v8a ]] || fail "Unsupported ABI"
[[ -z $(device shell pm list packages "$app") ]] || fail "Use an empty emulator"
current=app/build/outputs/apk/foss/debug/app-foss-$abi-debug.apk
tests=app/build/outputs/apk/androidTest/foss/debug/app-foss-debug-androidTest.apk
for apk in "$prior" "$current" "$tests"; do
    [[ -s $apk ]] || fail "Missing $apk"
    echo "$(digest "$apk") $apk"
done
[[ $(digest "$prior") != "$(digest "$current")" ]] || fail "Expected different builds"
[[ $(aapt2 dump badging "$prior" | sed -n "s/^package: name='\([^']*\)'.*/\1/p") == "$app" ]] || fail "Expected an earlier FOSS Debug APK"
installed=$(digest "$prior")
suite=$(digest "$tests")
device install -t "$prior"
device install -t "$tests"
phase beforeUpgrade
replace "$current"
phase portableRestore
phase afterRestore
replace "$prior"
phase afterRestore
replace "$current"
phase afterRestore
echo 'PASS Android installed upgrade, confirmed restore, fresh-process reading, rollback and return'
