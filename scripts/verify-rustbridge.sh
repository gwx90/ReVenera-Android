#!/usr/bin/env bash
# Exercise the mandatory Android rules bridge with both home layouts.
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
apks=(:app:assembleFossDebug :app:assembleFcmDebug)

./gradlew "$@" -PreveneraRustLayout=shadow "${checks[@]}"
./gradlew "$@" -PreveneraRustLayout=true "${checks[@]}"
scripts/verify-home.sh "$@" -PreveneraRustLayout=true \
    :core:rustbridge:testDebugUnitTest :core:rustbridge:assembleRelease "${apks[@]}"
python3 -B scripts/android_bridge.py --rust foss fcm

# Switching the home layout back to Kotlin must retain the Rust content rules in every split.
./gradlew "$@" -PreveneraRustLayout=false "${checks[@]}" :core:model:testDebugUnitTest "${apks[@]}"
python3 -B scripts/android_bridge.py foss fcm
