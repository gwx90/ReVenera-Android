#!/usr/bin/env bash
# Run the app's host and its restoration rules on Linux or macOS.
set -euo pipefail
cd "$(dirname "$0")"
if [[ "$(uname -s)" == Darwin ]]; then
    export MACOSX_DEPLOYMENT_TARGET=14.0
fi
python3 -B -m unittest discover -s Tests
python3 -B prepare_samples.py
swiftc -frontend -parse App/*.swift Shared/Sources/*.swift Tests/UI/*.swift
swiftc -frontend -parse -target arm64-apple-ios16.0-simulator -D C2_SIMULATOR_INPUT -D C2_HARDWARE_KEYS App/*.swift Shared/Sources/*.swift Tests/UI/*.swift
swiftc -frontend -parse -D DEBUG -target arm64-apple-macosx14.0 macOS/App/*.swift Shared/Sources/*.swift
swiftc -swift-version 5 -warnings-as-errors Shared/ReadingLayout.swift Tests/Layout/main.swift -o build/Layout
build/Layout
swiftc -swift-version 5 -warnings-as-errors App/ReaderNavigation.swift Tests/Navigation/main.swift -o build/Navigation
build/Navigation
../ReVenera-Core/verify-swift.sh
target="${REVENERA_CORE_TARGET:-../ReVenera-Core/target}"
host="$(cd "$target/bindings/host" && pwd)"
compile() {
    local suite="$1"
    shift
    swiftc -swift-version 5 -warnings-as-errors -I "$host" -L "$host" -lReVeneraCore \
        -Xlinker -rpath -Xlinker "$host" Shared/*.swift "$@" "Tests/$suite/main.swift" -o "build/$suite"
}
compile Sources Shared/Sources/{ReaderPreferences,SourceProtocol,BrowseModels,SavedModels}.swift
build/Sources
compile Preference Shared/Sources/ReaderPreferences.swift
build/Preference
python3 -B - <<'PYTHON'
from zipfile import ZipFile

with ZipFile("../protocol/reading/chapters.cbz") as original, ZipFile("build/inserted.cbz", "w") as changed:
    changed.writestr("metadata.json", '{"title":" 新篇章 "}')
    changed.writestr("卷一/第1话/1.png", original.read("cover.png"))
    for item in original.infolist():
        changed.writestr(item.filename, original.read(item))
PYTHON
if [[ "$(uname -s)" == Darwin ]]; then
    compile ReaderLibrary -parse-as-library Shared/Sources/{ReaderPreferences,PortableFiles}.swift App/ReaderNavigation.swift App/ReaderLibrary.swift App/ReadingStyle.swift App/CoverArt.swift
    build/ReaderLibrary
fi
compile LocalContent
build/LocalContent ../protocol/reading/chapters.cbz build/inserted.cbz
compile Replay
build/Replay build/HomeSamples > build/client-results.json
python3 -B ../protocol/home/v1/acceptance.py --check build/client-results.json
compile Session
build/Session build/HomeSamples
for suite in MacLayout MacWindow; do
    compile "$suite" macOS/Model/*.swift
    "build/$suite" build/HomeSamples
done
