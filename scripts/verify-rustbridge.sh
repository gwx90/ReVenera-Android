#!/usr/bin/env bash
# Exercise the mandatory content, layout and reader bridge.
set -euo pipefail
cd "$(dirname "$0")/.."
python3 -B -m unittest discover -s scripts
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --features ffi
checks=(
    :feature:home:testDebugUnitTest
    --tests '*HomePackageRuntimeTest' --tests '*HomeViewModelTest.dailyCacheHonorsAllSourcesDateFiltersAndPreviousBatch'
    --tests '*HomePackageIntegrationTest' --tests '*HomeModuleRegistryTest'
    --tests '*HomeViewModelTest.savedVisibilitySharesAndStopsSubscriptionsWithoutPreviewLoads'
    --tests '*HomeViewModelTest.restoringDailyDuringAnOpenMenuRunsOneDeferredCheckEvenWithoutToggles'
    --tests '*HomeViewModelTest.conflictingLayoutRequiresExplicitRebaseOrReloadBeforeRetry'
)

./gradlew "$@" "${checks[@]}" :core:model:testDebugUnitTest :core:datastore:testDebugUnitTest \
    --tests '*HomeLayoutMigrationTest' --tests '*HomePackageStoreTest'
scripts/verify-home.sh "$@" :core:rustbridge:testDebugUnitTest :core:rustbridge:assembleRelease \
    :app:assembleFossDebug :app:assembleFcmDebug
python3 -B scripts/android_bridge.py foss fcm
