#!/usr/bin/env bash
# Usage: scripts/build-release.sh [--rust] [output directory]
# --rust enables the Rust home layout. Content rules always use Rust.
# Unsigned by default. For signing, export REVENERA_KEYSTORE, REVENERA_STORE_PASSWORD,
# REVENERA_KEY_ALIAS and REVENERA_KEY_PASSWORD together. Gradle reads them directly.
set +x
set -euo pipefail
cd "$(dirname "$0")/.."
rust_layout=false
default=app/build/phase5-release
verify=()
if [[ ${1:-} == --rust ]]; then
    shift
    rust_layout=true
    default+=-rust
    verify+=(--rust)
fi
if [[ $# -gt 1 || ${1:-} == -* ]]; then
    echo 'Usage: scripts/build-release.sh [--rust] [output directory]' >&2
    exit 2
fi
out=${1:-$default}
suffix=-unsigned
if [[ -n ${REVENERA_KEYSTORE:-} ]]; then suffix=; fi
mkdir -p "$out"
stage=$(mktemp -d "$out/.build.XXXXXXXX")
trap 'python3 -c "import shutil,sys; shutil.rmtree(sys.argv[1])" "$stage"' EXIT
for mode in default no-dragon; do
    dragon=true
    if [[ $mode == no-dragon ]]; then dragon=false; fi
    gradle=(./gradlew --offline --no-configuration-cache --console=plain
            "-PreveneraDragonIcon=$dragon" "-PreveneraRustLayout=$rust_layout")
    "${gradle[@]}" :verifyShiftLeft :app:assembleFossRelease :app:assembleFcmRelease
    for flavor in foss fcm; do
        dir="$stage/$mode/$flavor"
        mkdir -p "$dir"
        cp "app/build/outputs/apk/$flavor/release/app-$flavor-"{arm64-v8a,x86_64}"-release$suffix.apk" "$dir/"
        cp "app/build/outputs/mapping/${flavor}Release/mapping.txt" "$dir/"
    done
    "${gradle[@]}" -q :app:dependencies --configuration fossReleaseRuntimeClasspath > "$stage/$mode/foss/runtime.txt"
done
(cd "$stage" && shasum -a 256 */*/*.apk */*/mapping.txt */foss/runtime.txt > SHA256SUMS)
python3 -B scripts/verify-release.py "${verify[@]}" "$stage"
# Only replace known release artifacts after both configurations have passed.
for mode in default no-dragon; do
    for flavor in foss fcm; do
        dir="$out/$mode/$flavor"
        mkdir -p "$dir"
        cp "$stage/$mode/$flavor/"* "$dir/"
        # Drop stale universal or differently signed APKs from previous runs.
        for old in "$dir/app-$flavor"{,-arm64-v8a,-x86_64}-release{,-unsigned}.apk; do
            if [[ -f $old && ! -f "$stage/$mode/$flavor/${old##*/}" ]]; then unlink "$old"; fi
        done
    done
done
mv "$stage/SHA256SUMS" "$out/"
(cd "$out" && shasum -a 256 -c SHA256SUMS)
echo "Release artifacts: $out"
