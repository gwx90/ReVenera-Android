#!/usr/bin/env bash
# Run the app's host and its restoration rules on Linux or macOS.
set -euo pipefail
cd "$(dirname "$0")"
if [[ "$(uname -s)" == Darwin ]]; then
    export MACOSX_DEPLOYMENT_TARGET=14.0
fi
python3 -B -m unittest discover -s Tests
python3 -B prepare_samples.py
swiftc -frontend -parse App/*.swift Tests/UI/*.swift
swiftc -frontend -parse -target arm64-apple-ios16.0-simulator -D C2_SIMULATOR_INPUT -D C2_HARDWARE_KEYS App/*.swift Tests/UI/*.swift
swiftc -frontend -parse -D DEBUG -target arm64-apple-macosx14.0 macOS/App/*.swift
swiftc -swift-version 5 -warnings-as-errors Shared/ReadingLayout.swift Tests/Layout/main.swift -o build/Layout
build/Layout
swiftc -swift-version 5 -warnings-as-errors App/ReaderNavigation.swift Tests/Navigation/main.swift -o build/Navigation
build/Navigation
../ReVenera-Core/verify-swift.sh
host="$(cd ../ReVenera-Core/target/bindings/host && pwd)"
compile() {
    local suite="$1"
    shift
    swiftc -swift-version 5 -warnings-as-errors -I "$host" -L "$host" -lReVeneraCore \
        -Xlinker -rpath -Xlinker "$host" Shared/*.swift "$@" "Tests/$suite/main.swift" -o "build/$suite"
}
if [[ "$(uname -s)" == Darwin ]]; then
    compile ReaderLibrary -parse-as-library App/ReaderNavigation.swift App/ReaderLibrary.swift App/ReadingStyle.swift App/CoverArt.swift
    build/ReaderLibrary
fi
compile LocalContent
build/LocalContent ../protocol/reading/chapters.cbz
compile Replay
build/Replay build/HomeSamples > build/client-results.json
python3 -B ../protocol/home/v1/acceptance.py --check build/client-results.json
compile Session
build/Session build/HomeSamples
for suite in MacLayout MacWindow; do
    compile "$suite" macOS/Model/*.swift
    "build/$suite" build/HomeSamples
done
