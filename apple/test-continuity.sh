#!/usr/bin/env bash
# Optional integration checks. The live case contacts only xkcd and its image CDN.
set -euo pipefail
cd "$(dirname "$0")"
target="${REVENERA_CORE_TARGET:-../ReVenera-Core/target}"
temporary="$(mktemp -d)"
trap 'rm -r "$temporary"' EXIT
compile() {
    local host=$1 output=$2
    swiftc -swift-version 5 -warnings-as-errors -I "$host" -L "$host" -lReVeneraCore \
        -Xlinker -rpath -Xlinker "$host" \
        Shared/Sources/{ReaderPreferences,SourceProtocol,BrowseModels,SavedModels,SourceClient}.swift \
        Tests/Continuity/main.swift -o "$temporary/$output"
}
case "${1:-}" in
    upgrade)
        previous="${REVENERA_PREVIOUS_SWIFT_HOST:?Build the B3 shelf and provide its absolute bindings/host directory}"
        compile "$previous" previous
        "$temporary/previous" seed "$temporary/profile"
        cp -R "$temporary/profile" "$temporary/original"
        compile "$(cd "$target/bindings/host" && pwd)" current
        "$temporary/current" upgrade "$temporary/profile"
        "$temporary/current" offline "$temporary/profile"
        "$temporary/previous" rollback "$temporary/original"
        ;;
    live)
        compile "$(cd "$target/bindings/host" && pwd)" current
        for step in online offline reconnect; do
            "$temporary/current" "$step" "$temporary/live"
        done
        ;;
    *)
        echo "Usage: $0 upgrade|live" >&2
        exit 2
        ;;
esac
