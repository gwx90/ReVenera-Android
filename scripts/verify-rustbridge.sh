#!/usr/bin/env bash
# Exercise the mandatory content, layout, reader, source and media bridge.
set -euo pipefail
cd "$(dirname "$0")/.."
python3 -B -m unittest discover -s scripts
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --no-default-features --features ffi
./gradlew "$@" verifyShiftLeft testDebugUnitTest :app:testFossDebugUnitTest
scripts/verify-home.sh "$@" :core:rustbridge:assembleRelease \
    :app:assembleFossDebug :app:assembleFcmDebug
python3 -B scripts/android_bridge.py foss fcm
