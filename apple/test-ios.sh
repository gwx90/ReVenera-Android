#!/usr/bin/env bash
# After prepare.sh, compile for generic iOS, then exercise one phone and one tablet simulator.
set -euo pipefail
cd "$(dirname "$0")"
options=(-project ReVenera.xcodeproj -scheme ReVenera -configuration Debug -derivedDataPath "$PWD/build/DerivedData")
runtime=
case "${1:-all}" in
    build|all)
        xcodebuild "${options[@]}" -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO build
        if [[ "${1:-all}" == build ]]; then exit 0; fi
        models=(iPhone iPad)
        ;;
    iPhone|iPad) models=("$1") ;;
    inputs)
        sdk=$(xcrun --sdk iphonesimulator --show-sdk-version)
        if [[ ${sdk%%.*} -lt 27 ]]; then
            echo "The VoiceOver tests require Xcode 27 and an iOS 27 simulator runtime." >&2
            exit 2
        fi
        runtime="com.apple.CoreSimulator.SimRuntime.iOS-${sdk//./-}"
        models=(iPhone iPad)
        options+=('SWIFT_ACTIVE_COMPILATION_CONDITIONS=$(inherited) C2_SIMULATOR_INPUT'
                  -only-testing:ReVeneraUITests/SimulatorInputTests)
        ;;
    *) echo "Usage: $0 [build|iPhone|iPad|inputs]" >&2; exit 2 ;;
esac

results=$(mktemp -d "$PWD/build/Tests.XXXXXXXX")
xcrun simctl list runtimes
run_simulator_tests() (
    local model="$1" device type
    if [[ -n "$runtime" ]]; then
        # These tests manipulate system windows and accessibility on disposable devices only.
        case "$model" in
            iPhone) type="iPhone 18 Pro" ;;
            iPad) type="iPad Pro 13-inch (M5)" ;;
        esac
        device=$(xcrun simctl create "ReVenera-$$-$model" "$type" "$runtime") || return 1
        trap 'xcrun simctl shutdown "$device" || true; xcrun simctl delete "$device"' EXIT
        echo "Created $type on $runtime"
    else
        device=$(python3 -B simulator.py "$model") || return 1
    fi
    echo "Testing on $model $device"
    xcrun simctl bootstatus "$device" -b || return 1
    xcodebuild "${options[@]}" -destination "platform=iOS Simulator,id=$device" \
        -parallel-testing-enabled NO -test-timeouts-enabled YES \
        -maximum-test-execution-time-allowance 180 -resultBundlePath "$results/$model.xcresult" test
)

status=0
for model in "${models[@]}"; do
    run_simulator_tests "$model" 2>&1 | tee "$results/$model.log" || status=1
done
echo "Test results: $results"
exit "$status"
