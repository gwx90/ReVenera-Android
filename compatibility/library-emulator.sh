#!/usr/bin/env bash
# Run against a new offline emulator. Keep personal installations untouched.
set -euo pipefail
cd "$(dirname "$0")/.."
fail() { echo "$*" >&2; exit 1; }
[[ $# == 2 && $1 =~ ^emulator-[0-9]+$ ]] || fail "Usage: $0 emulator-5554 {path/to/prior-foss-debug.apk|--live}"
serial=$1
prior=$2
app=com.github.gwx90.revenera.foss.dev
device() { adb -s "$serial" "$@"; }
network=none
check_network() {
    device shell dumpsys connectivity | grep -E "Active default network: $network[[:space:]]*$"
}
check_device() {
    [[ $(device shell getprop ro.kernel.qemu) == 1 ]] || fail "Expected a dedicated emulator"
    check_network || fail "Expected emulator network $network"
}
set_network() {
    device shell am force-stop "$app"
    if [[ $1 == online ]]; then
        network='[0-9]+'
        device shell cmd connectivity airplane-mode disable
        device shell svc wifi enable
        device shell svc data enable
    else
        network=none
        device shell cmd connectivity airplane-mode enable
        device shell svc wifi disable
        device shell svc data disable
    fi
    for _ in {1..30}; do
        if check_network; then return; fi
        sleep 2
    done
    fail "Emulator failed to go $1"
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
    if [[ $prior == --live ]]; then
        local hash
        hash=$(sed -n 's/^INSTRUMENTATION_STATUS: issueDigest=\([0-9a-f]\{64\}\)$/\1/p' <<< "$result")
        [[ -n $hash && $hash == "${original:-$hash}" ]] || fail "Missing or changed issue digest in $1"
        original=$hash
    fi
    check_device
}
# APK replacement preserves app data. A Room v3 binary cannot open a v4
# database. Pair each build with its own stopped profile, including SQLite
# sidecars and DataStore. Run only inside the fresh debug app checked below.
profile() {
    check_device
    verify "$app" "$installed"
    device shell am force-stop "$app"
    # The remote shell expands $part. All directories are in this test app.
    device shell "run-as $app sh -ec '
        test -s databases/revenera.db
        case $1 in
            save)     dest=prior-data;    src=none ;;
            rollback) dest=current-data;  src=prior-data ;;
            return)   dest=rollback-data; src=current-data ;;
            *) exit 1 ;;
        esac
        if test \$src != none; then test -s \$src/databases/revenera.db; fi
        mkdir \$dest
        for part in databases files no_backup shared_prefs; do
            if test -d \$part; then
                if test \$src = none; then cp -R \$part \$dest/
                else mv \$part \$dest/
                fi
            fi
        done
        if test \$src != none; then
            mv \$src/* .
            rmdir \$src
        fi
    '"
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
for apk in "$current" "$tests"; do
    [[ -s $apk ]] || fail "Missing $apk"
    echo "$(digest "$apk") $apk"
done
suite=$(digest "$tests")
if [[ $prior == --live ]]; then
    [[ -z $(device shell pm list packages com.github.gwx90.revenera) ]] || fail "Use a fresh emulator"
    unzip -p "$tests" assets/xkcd.js | cmp - ReVenera-Core/src/shelf/xkcd.js
    if unzip -Z1 "$current" | grep -E '(^|/)xkcd[.]js$'; then fail "Test script in app APK"; fi
    installed=$(digest "$current")
    device install -t "$current"
    device install -t "$tests"
    trap 'set_network offline' EXIT
    set_network online
    phase publicRead
    set_network offline
    phase publicClear
    phase publicFavorite
    phase publicLocal
    set_network online
    phase publicReconnect
    echo 'PASS Android xkcd 614 search, reading, favorite, download, cache clear, cold offline reads and reconnect'
    exit 0
fi
[[ -s $prior ]] || fail "Missing $prior"
echo "$(digest "$prior") $prior"
[[ $(digest "$prior") != "$(digest "$current")" ]] || fail "Expected different builds"
[[ $(aapt2 dump badging "$prior" | sed -n "s/^package: name='\([^']*\)'.*/\1/p") == "$app" ]] || fail "Expected an earlier FOSS Debug APK"
installed=$(digest "$prior")
device install -t "$prior"
device install -t "$tests"
phase beforeUpgrade
profile save
replace "$current"
phase portableRestore
phase afterRestore
profile rollback
replace "$prior"
phase afterRollback
profile return
replace "$current"
phase afterRestore
device shell run-as "$app" rm -r rollback-data
echo 'PASS Android installed upgrade, restore, restart and rollback with matching data snapshots'
