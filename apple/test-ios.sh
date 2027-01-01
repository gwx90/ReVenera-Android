#!/usr/bin/env bash
# After prepare.sh, compile for generic iOS, then exercise one phone and one tablet simulator.
set -euo pipefail
cd "$(dirname "$0")"
options=(-project ReVenera.xcodeproj -scheme ReVenera -configuration Debug -derivedDataPath "$PWD/build/DerivedData")
runtime=
allowance=300
suite=${1:-all}
case "$suite" in
    build|all)
        xcodebuild -project ReVenera.xcodeproj -scheme ReVenera -configuration Release \
            -derivedDataPath "$PWD/build/DerivedData" -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO build
        app="$PWD/build/DerivedData/Build/Products/Release-iphoneos/ReVenera.app"
        test -d "$app" && test ! -e "$app/HomeSamples" || { echo "Expected a release app without samples" >&2; exit 1; }
        if [[ "$suite" == build ]]; then exit 0; fi
        models=(iPhone iPad)
        ;;
    iPhone|iPad) models=("$1") ;;
    live-iPhone|live-iPad)
        models=("${suite#live-}")
        allowance=480
        options+=('SWIFT_ACTIVE_COMPILATION_CONDITIONS=$(inherited) REVENERA_STORE C6_LIVE'
                  -only-testing:ReVeneraUITests/ReaderUITests/testPublicSourceContinuity)
        ;;
    inputs|keyboard|reader-inputs|reader-keyboard)
        sdk=$(xcrun --sdk iphonesimulator --show-sdk-version)
        if [[ ${sdk%%.*} -lt 27 ]]; then
            echo "The input tests require Xcode 27 and an iOS 27 simulator runtime." >&2
            exit 2
        fi
        runtime="com.apple.CoreSimulator.SimRuntime.iOS-${sdk//./-}"
        if [[ "$suite" == *keyboard ]]; then
            models=(iPad)
            options+=('SWIFT_ACTIVE_COMPILATION_CONDITIONS=$(inherited) C2_SIMULATOR_INPUT C2_HARDWARE_KEYS')
        elif [[ "$suite" == reader-inputs ]]; then
            models=(iPhone iPad)
            options+=('SWIFT_ACTIVE_COMPILATION_CONDITIONS=$(inherited) C2_SIMULATOR_INPUT'
                      -only-testing:ReVeneraUITests/SimulatorInputTests/testReaderVoiceOver)
        else
            models=(iPhone iPad)
            options+=('SWIFT_ACTIVE_COMPILATION_CONDITIONS=$(inherited) C2_SIMULATOR_INPUT'
                      -only-testing:ReVeneraUITests/SimulatorInputTests
                      -skip-testing:ReVeneraUITests/SimulatorInputTests/testReaderVoiceOver
                      -skip-testing:ReVeneraUITests/SimulatorInputTests/testReaderWindowTiling)
        fi
        ;;
    *) echo "Usage: $0 [build|iPhone|iPad|inputs|keyboard|reader-inputs|reader-keyboard|live-iPhone|live-iPad]" >&2; exit 2 ;;
esac

if [[ "$suite" == reader-* || "$suite" == live-* ]]; then
    options+=(EXCLUDED_SOURCE_FILE_NAMES=HomeSamples)
fi

results=$(mktemp -d "$PWD/build/Tests.XXXXXXXX")
if [[ "$suite" == *keyboard ]]; then
    # Build a host-only test tool. The application and UI test bundle never link it.
    xcrun --sdk macosx clang -fobjc-arc -framework Foundation Tests/SimulatorKeyboard.m -o "$results/keyboard"
fi
xcrun simctl list runtimes
keyboard_navigation() (
    local device="$1" index=0 key
    # Start the keyboard before bringing back the same scene. Save each focus stop for review.
    echo "C2-SEND Attach"
    sleep 2
    xcrun simctl launch "$device" com.github.gwx90.ReVenera.HomePrototype || return 1
    sleep 2
    xcrun simctl io "$device" screenshot "$results/Focus-00-Start.png" || return 1
    local -a keys=(Tab Tab BackTab Tab Down Right Left Down Up Right Space)
    if [[ "$suite" == reader-keyboard ]]; then
        keys=(Tab Tab BackTab Tab Tab Down Right Left Space)
    fi
    for key in "${keys[@]}"; do
        index=$((index + 1))
        echo "C2-SEND $key"
        sleep 1
        xcrun simctl io "$device" screenshot "$results/Focus-$(printf %02d "$index")-$key.png" || return 1
    done
)

run_simulator_tests() (
    local model="$1" device type label="ReVenera-$$-$1"
    if [[ -n "$runtime" ]]; then
        # These tests manipulate system windows and accessibility on disposable devices only.
        case "$model" in
            iPhone) type="iPhone 18 Pro" ;;
            iPad) type="iPad Pro 13-inch (M5)" ;;
        esac
        if [[ "$suite" == *keyboard ]]; then label="ReVenera-Keyboard-${results##*.}-$model"; fi
        device=$(xcrun simctl create "$label" "$type" "$runtime") || return 1
        trap 'xcrun simctl shutdown "$device" || true; xcrun simctl delete "$device"' EXIT
        echo "Created $type on $runtime"
    else
        device=$(python3 -B simulator.py "$model") || return 1
        if [[ "${REVENERA_FRESH_SIMULATOR:-0}" == 1 ]]; then
            trap 'xcrun simctl shutdown "$device" || true; xcrun simctl delete "$device"' EXIT
        fi
    fi
    echo "Testing on $model $device"
    xcrun simctl bootstatus "$device" -b || return 1
    # A fresh CI runtime can report booted and expose the app to AX while
    # the system logo still covers the screen and intercepts every tap.
    if [[ ${REVENERA_WAIT_FOR_DISPLAY:-0} == 1 ]]; then
        python3 -B simulator.py --wait-for-display "$device" || return 1
    fi
    local -a test_command=(xcodebuild "${options[@]}" -destination "platform=iOS Simulator,id=$device" \
        -parallel-testing-enabled NO -test-timeouts-enabled YES \
        -maximum-test-execution-time-allowance "$allowance")
    if [[ "$suite" == reader-inputs && "$model" == iPad ]]; then
        test_command+=(-only-testing:ReVeneraUITests/SimulatorInputTests/testReaderWindowTiling)
    fi
    if [[ "$suite" == *keyboard ]]; then
        local prefix=test
        if [[ "$suite" == reader-keyboard ]]; then prefix=testReader; fi
        local -a keyboard=("$results/keyboard" "$device" "$label" "${DEVELOPER_DIR:-$(xcode-select -p)}")
        "${test_command[@]}" -resultBundlePath "$results/iPad.xcresult" \
            -only-testing:ReVeneraUITests/SimulatorInputTests/"${prefix}HardwareKeyboard" test 2>&1 | "${keyboard[@]}" || return 1
        # Full Keyboard Access and XCTest both manage focus. Exercise the system
        # focus ring between the two XCTest sessions, then read the live destination.
        keyboard_navigation "$device" | "${keyboard[@]}" || return 1
        "${test_command[@]}" -resultBundlePath "$results/Selection.xcresult" \
            -only-testing:ReVeneraUITests/SimulatorInputTests/"${prefix}KeyboardDestination" test-without-building
    else
        "${test_command[@]}" -resultBundlePath "$results/$model.xcresult" test
    fi
)

status=0
for model in "${models[@]}"; do
    run_simulator_tests "$model" 2>&1 | tee "$results/$model.log" || status=1
done
if [[ "$suite" == reader-* || "$suite" == live-* ]]; then
    app="$PWD/build/DerivedData/Build/Products/Debug-iphonesimulator/ReVenera.app"
    test -d "$app" && test ! -e "$app/HomeSamples" || { echo "Expected a simulator app without samples" >&2; exit 1; }
fi
echo "Test results: $results"
exit "$status"
