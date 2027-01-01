#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
if (( $# > 1 )) || [[ $# == 1 && "$1" != --wayland ]]; then
    echo "Usage: $0 [--wayland]" >&2
    exit 2
fi
export CARGO_TARGET_DIR="$PWD/target"
cargo fmt --check
cargo clippy --all-targets --locked -- -D warnings
cargo test --locked
python3 -B ../scripts/test_client_coverage.py
python3 -B ../apple/prepare_samples.py
cargo run --locked --example replay -- ../apple/build/HomeSamples target/results.json
python3 -B ../protocol/home/v1/acceptance.py --check target/results.json
desktop-file-validate io.github.gwx90.ReVenera.desktop
cargo build --release --locked
if (( $# )); then
    tests/wayland.sh target/release/revenera
fi
