#!/usr/bin/env bash
# Read-only public release downloads. Only run on a new offline x86_64 emulator.
set -euo pipefail
fail() { echo "$*" >&2; exit 1; }
[[ $# == 1 && $1 =~ ^emulator-[0-9]+$ ]] || fail "Usage: $0 emulator-5554"
serial=$1
device() { adb -s "$serial" "$@"; }
package=com.github.gwx90.revenera.foss
offline() {
    [[ $(device shell getprop ro.kernel.qemu) == 1 && $(device shell getprop ro.product.cpu.abi) == x86_64 ]] ||
        fail "Only a disposable x86_64 emulator is supported"
    device shell dumpsys connectivity | grep -E 'Active default network: none[[:space:]]*$' || fail "Disable networking first"
}
offline
[[ -z $(device shell pm path "$package") ]] || fail "The release is already installed"
scratch=$(mktemp -d)
trap 'rm -r -- "$scratch"' EXIT
retrieve() {
    local path="$scratch/$2"
    gh release download "$1" -R gwx90/ReVenera-Android --pattern "$2" --dir "$scratch"
    local actual
    actual=$(shasum -a 256 "$path" | cut -d' ' -f1)
    [[ $actual == "$3" ]] || fail "Release file changed"
    apksigner verify --print-certs "$path" > "$scratch/signer"
    grep -F 'certificate SHA-256 digest: e2ae2ec16dc4400a5255bcd46c5fb92458bd16ee3477d959c5667dad5c0024d0' "$scratch/signer"
}
before=ReVenera-0.1.0-foss.apk
after=ReVenera-0.2.0-foss-x86_64.apk
retrieve v0.1.0 "$before" 291af36d0d20d3e38c56612875bbabd59da1114c9b36231f735cca0e3326fc5a
retrieve v0.2.0 "$after" 1a1f47c1ebf2427fee0c2a1755135f8ced38450e38f41f2658f7990fde9157a9
offline
device install "$scratch/$before"
verify() {
    local path
    path=$(device shell pm path "$package")
    [[ $path == package:/*/base.apk ]] || fail "Unexpected package split"
    [[ $(device shell sha256sum "${path#package:}" | cut -d' ' -f1) == $(shasum -a 256 "$scratch/$1" | cut -d' ' -f1) ]] ||
        fail "Installed bytes differ"
    device shell dumpsys package "$package" | grep -F "versionName=$2"
}
identity() { device shell pm list packages -U "$package" | grep -F "package:$package uid:"; }
verify "$before" 0.1.0
old=$(identity)
device install -r "$scratch/$after"
verify "$after" 0.2.0
[[ $(identity) == "$old" ]] || fail "New installation instead of update"
# This check does not request any permissions, clear app storage or force downgrade.
offline
echo 'PASS signed FOSS v0.1.0 to v0.2.0 upgrade on an offline x86_64 emulator'
