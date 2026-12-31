#!/usr/bin/env bash
# Export the shared home suite, check Android navigation and compare Kotlin with Rust.
set -euo pipefail
cd "$(dirname "$0")/.."
python3 -B scripts/test_client_coverage.py
python3 -B -m unittest discover -s protocol/home/v1
python3 -B protocol/home/v1/validate.py protocol/home/v1/examples/manifest.json \
    --layout protocol/home/v1/examples/layout.json
python3 -B protocol/home/v1/acceptance.py --pack build/home-acceptance-v1.zip
cargo test --locked --manifest-path tools/home-layout/Cargo.toml
./gradlew "$@" :feature:home:testDebugUnitTest --tests '*HomeLayoutContractTest' \
    --tests '*HomeViewModelTest.routeSignedShared*' -PverifyRustLayout=true -PcaptureHomeScreens=true
cat feature/home/build/reports/home-layout/result.txt
