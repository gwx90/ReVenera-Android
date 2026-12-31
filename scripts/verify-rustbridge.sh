#!/usr/bin/env bash
# Opt in to the Android client and exercise the exact core used by its AAR.
set -euo pipefail
cd "$(dirname "$0")/.."
python3 -B -m unittest discover -s scripts
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --features ffi
checks=(
    :feature:home:testDebugUnitTest
    --tests '*HomeLayoutRolloutTest' --tests '*HomeLayoutContractTest' --tests '*HomeModuleRegistryTest'
    --tests '*HomeViewModelTest.savedVisibilitySharesAndStopsSubscriptionsWithoutPreviewLoads'
    --tests '*HomeViewModelTest.restoringDailyDuringAnOpenMenuRunsOneDeferredCheckEvenWithoutToggles'
    --tests '*HomeViewModelTest.conflictingLayoutRequiresExplicitRebaseOrReloadBeforeRetry'
)
./gradlew "$@" -PreveneraRustLayout=shadow "${checks[@]}"
./gradlew "$@" -PreveneraRustLayout=true "${checks[@]}"
scripts/verify-home.sh "$@" -PreveneraRustLayout=true \
    :core:rustbridge:testDebugUnitTest :core:rustbridge:assembleRelease \
    :app:assembleFossDebug :app:assembleFcmDebug

python3 -B - <<'PY'
from io import BytesIO
from zipfile import ZipFile

abis = ("arm64-v8a", "x86_64")
with ZipFile("core/rustbridge/build/outputs/aar/rustbridge-release.aar") as aar:
    with ZipFile(BytesIO(aar.read("classes.jar"))) as classes:
        classes.getinfo("com/github/gwx90/revenera/core/rustbridge/LayoutEntry.class")
    for abi in abis:
        aar.getinfo(f"jni/{abi}/librevenera_core.so")
for flavor in ("foss", "fcm"):
    for abi in abis:
        path = f"app/build/outputs/apk/{flavor}/debug/app-{flavor}-{abi}-debug.apk"
        with ZipFile(path) as apk:
            names = ("librevenera_core.so", "libjnidispatch.so")
            found = {n for n in apk.namelist() if n.endswith(names)}
            if found != {f"lib/{abi}/{name}" for name in names}:
                raise SystemExit(f"{path}: unexpected bridge libraries {found}")
            print(f"{flavor} {abi}: Rust + JNA OK")
PY

# Rebuild the same client with the bridge removed. Keep the native APKs above for inspection.
./gradlew "$@" -PreveneraRustLayout=false "${checks[@]}"
