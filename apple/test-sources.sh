#!/usr/bin/env bash
# Run after ReVenera-Core/build_swift.py --shelf on a Swift host.
set -euo pipefail
cd "$(dirname "$0")"
target="${REVENERA_CORE_TARGET:-../ReVenera-Core/target}"
host="$(cd "$target/bindings/host" && pwd)"
mkdir -p build
swiftc -swift-version 5 -warnings-as-errors -I "$host" -L "$host" -lReVeneraCore \
    -Xlinker -rpath -Xlinker "$host" Shared/Sources/ReaderPreferences.swift Shared/Sources/SourceProtocol.swift Shared/Sources/BrowseModels.swift Shared/Sources/SavedModels.swift Shared/Sources/SourceClient.swift \
    Shared/LocalContent.swift Shared/Sources/HomeSourceFeed.swift Tests/SourceShelf/main.swift -o build/SourceShelf
build/SourceShelf ../protocol/source/v1
