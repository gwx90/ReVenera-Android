#!/usr/bin/env bash
# Verify the external manifest contract and run the live Kotlin/Rust comparison.
set -euo pipefail
cd "$(dirname "$0")/.."
python3 -B -m unittest discover -s protocol/home/v1
python3 -B protocol/home/v1/validate.py protocol/home/v1/examples/manifest.json \
    --layout protocol/home/v1/examples/layout.json
cargo test --locked --manifest-path tools/home-layout/Cargo.toml
./gradlew "$@" :feature:home:testDebugUnitTest --tests '*HomeLayoutContractTest' -PverifyRustLayout=true
cat feature/home/build/reports/home-layout/result.txt
