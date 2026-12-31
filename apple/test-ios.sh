#!/usr/bin/env bash
# After prepare.sh, compile for generic iOS, then exercise one phone and one tablet simulator.
set -euo pipefail
cd "$(dirname "$0")"
options=(-project ReVenera.xcodeproj -scheme ReVenera -configuration Debug -derivedDataPath "$PWD/build/DerivedData")
xcodebuild "${options[@]}" -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO build

results=$(mktemp -d "$PWD/build/Tests.XXXXXXXX")
xcrun simctl list runtimes
status=0
for model in iPhone iPad; do
    device=$(python3 -B simulator.py "$model")
    echo "Testing on $model $device"
    xcrun simctl bootstatus "$device" -b
    xcodebuild "${options[@]}" -destination "platform=iOS Simulator,id=$device" \
        -parallel-testing-enabled NO -resultBundlePath "$results/$model.xcresult" test || status=1
done
echo "Test results: $results"
exit "$status"
