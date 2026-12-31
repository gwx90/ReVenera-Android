#!/usr/bin/env bash
# After prepare.sh, compile for generic iOS, then exercise one phone and one tablet simulator.
set -euo pipefail
cd "$(dirname "$0")"
options=(-project ReVenera.xcodeproj -scheme ReVenera -configuration Debug -derivedDataPath "$PWD/build/DerivedData")
case "${1:-all}" in
    build|all)
        xcodebuild "${options[@]}" -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO build
        if [[ "${1:-all}" == build ]]; then exit 0; fi
        models=(iPhone iPad)
        ;;
    iPhone|iPad) models=("$1") ;;
    *) echo "Usage: $0 [build|iPhone|iPad]" >&2; exit 2 ;;
esac

results=$(mktemp -d "$PWD/build/Tests.XXXXXXXX")
xcrun simctl list runtimes
run_simulator_tests() {
    local model="$1" device
    device=$(python3 -B simulator.py "$model") || return 1
    echo "Testing on $model $device"
    xcrun simctl bootstatus "$device" -b || return 1
    xcodebuild "${options[@]}" -destination "platform=iOS Simulator,id=$device" \
        -parallel-testing-enabled NO -test-timeouts-enabled YES \
        -maximum-test-execution-time-allowance 180 -resultBundlePath "$results/$model.xcresult" test
}

status=0
for model in "${models[@]}"; do
    run_simulator_tests "$model" 2>&1 | tee "$results/$model.log" || status=1
done
echo "Test results: $results"
exit "$status"
