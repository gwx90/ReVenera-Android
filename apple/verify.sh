#!/usr/bin/env bash
# Run the app's host and its restoration rules on Linux or macOS.
set -euo pipefail
cd "$(dirname "$0")"
python3 -B -m unittest discover -s Tests
python3 -B prepare_samples.py
swiftc -frontend -parse App/*.swift Tests/UI/*.swift
swiftc -swift-version 5 -warnings-as-errors Shared/ReadingLayout.swift Tests/Layout/main.swift -o build/Layout
build/Layout
../ReVenera-Core/verify-swift.sh
host="$(cd ../ReVenera-Core/target/bindings/host && pwd)"
compile() {
    swiftc -swift-version 5 -warnings-as-errors -I "$host" -L "$host" -lReVeneraCore \
        -Xlinker -rpath -Xlinker "$host" Shared/*.swift "Tests/$1/main.swift" -o "build/$1"
}
compile Replay
build/Replay build/HomeSamples > build/client-results.json
python3 -B ../protocol/home/v1/acceptance.py --check build/client-results.json
compile Session
build/Session build/HomeSamples
