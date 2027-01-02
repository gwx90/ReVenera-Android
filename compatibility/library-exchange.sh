#!/usr/bin/env bash
# Linux host with the Android build environment, Rust, .NET 10 and Python.
# Exercise the production Android and Windows adapters on the same CBZ offline.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
export REVENERA_TEST_EXCHANGE="$work"
android() {
    ./gradlew "$@" :core:storage:testDebugUnitTest --no-build-cache --rerun --tests \
        '*.PortableBackupTest.crossPlatformSampleRestoresRenamedArchiveAndDefersUnknownOnlineChapter'
}
android "$@"
test -s "$work/android.json"
python3 -B apple/prepare_samples.py
target=${REVENERA_EXCHANGE_TARGET:-$work/native}
cargo build --locked --manifest-path windows/native/Cargo.toml --target-dir "$target"
LD_LIBRARY_PATH="$target/debug:${LD_LIBRARY_PATH:-}" dotnet run --project windows/Checks -c Release \
    -- "$PWD/apple/build/HomeSamples" "$work/results.json"
test -s "$work/returned.json"
android "$@"
echo 'Restored the original local page and both same-ID chapters in separate volumes through Android, Windows and Android.'
