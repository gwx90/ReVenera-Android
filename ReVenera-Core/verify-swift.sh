#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
python3 build_bindings.py
out="$PWD/target/bindings"
swiftc -I "$out/swift" -Xcc "-fmodule-map-file=$out/swift/ReVeneraCoreFFI.modulemap" \
    "$out/swift/ReVeneraCore.swift" tests/main.swift -L "$out/host" -lrevenera_core \
    -Xlinker -rpath -Xlinker "$out/host" -o "$out/verify-swift"
"$out/verify-swift" tests/bindings.json
