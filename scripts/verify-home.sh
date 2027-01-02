#!/usr/bin/env bash
# Export the shared home suite, verify shared layout rules and the Android route.
set -euo pipefail
cd "$(dirname "$0")/.."
python3 -B scripts/test_client_coverage.py
python3 -B -m unittest discover -s protocol/home/v1
python3 -B protocol/home/v1/validate.py protocol/home/v1/examples/manifest.json \
    --layout protocol/home/v1/examples/layout.json
python3 -B protocol/home/v1/acceptance.py --pack build/home-acceptance-v1.zip
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --no-default-features --test layout --test layout_editor
./gradlew "$@" :feature:home:testDebugUnitTest --tests '*HomeLayoutContractTest' \
    --tests '*HomePackageRouteTest.routeSignedShared*' -PcaptureHomeScreens=true
