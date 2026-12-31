#!/usr/bin/env bash
# After prepare.sh, compile for generic iOS, then exercise one phone and one tablet simulator.
set -euo pipefail
cd "$(dirname "$0")"
options=(-project ReVenera.xcodeproj -scheme ReVenera -configuration Debug -derivedDataPath "$PWD/build/DerivedData")
xcodebuild "${options[@]}" -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO build

results=$(mktemp -d "$PWD/build/Tests.XXXXXXXX")
xcodebuild "${options[@]}" -showdestinations > "$results/destinations.txt"
for model in iPhone iPad; do
    device=$(python3 - "$model" "$results/destinations.txt" <<'PY'
import re
import sys

model, path = sys.argv[1:]
for line in open(path):
    if "Ineligible destinations" in line:
        break
    if re.search(r"platform:\s*iOS Simulator", line) and re.search(r"name:\s*" + model, line):
        match = re.search(r"\bid:\s*([0-9A-Fa-f-]{36})", line)
        if match:
            print(match.group(1))
            sys.exit(0)
raise SystemExit(f"Install an iOS Simulator runtime with an available {model}. See {path}")
PY
    )
    xcodebuild "${options[@]}" -destination "platform=iOS Simulator,id=$device" \
        -parallel-testing-enabled NO -resultBundlePath "$results/$model.xcresult" test
done
echo "Test results: $results"
