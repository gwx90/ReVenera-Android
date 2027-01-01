#!/usr/bin/env bash
# Run after ReVenera-Core/build_swift.py --shelf on a Swift host.
set -euo pipefail
cd "$(dirname "$0")"
host="$(cd ../ReVenera-Core/target/bindings/host && pwd)"
mkdir -p build
swiftc -swift-version 5 -warnings-as-errors -I "$host" -L "$host" -lReVeneraCore \
    -Xlinker -rpath -Xlinker "$host" Shared/Sources/SourceProtocol.swift Shared/Sources/SourceClient.swift \
    Tests/SourceShelf/main.swift -o build/SourceShelf
build/SourceShelf ../protocol/source/v1
