#!/usr/bin/env bash
# Exercise the mandatory content, layout, reader, source and media bridge.
set -euo pipefail
cd "$(dirname "$0")/.."
python3 -B -m unittest discover -s scripts
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --features ffi
checks=(
    :core:jsengine:testDebugUnitTest --tests '*ComicSourceContractTest'
    :core:image:testDebugUnitTest --tests '*ImageDownloaderTest'
    :feature:sources:testDebugUnitTest --tests '*SourceSourcesContractTest'
    :core:database:testDebugUnitTest
    :core:storage:testDebugUnitTest
    :feature:favorites:testDebugUnitTest
    :feature:follow:testDebugUnitTest
    :feature:library:testDebugUnitTest
    :feature:details:testDebugUnitTest
    :feature:search:testDebugUnitTest
    :feature:explore:testDebugUnitTest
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
