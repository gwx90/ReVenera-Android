#!/usr/bin/env bash
# Generate the Xcode inputs before opening the project.
set -euo pipefail
cd "$(dirname "$0")"
python3 -B prepare_samples.py
# Debug-only offline UI fixtures. Release excludes the entire HomeSamples folder.
cp ../protocol/source/v1/{browse,second}.js build/HomeSamples/
../ReVenera-Core/build-apple.sh --shelf
./test-sources.sh

assets=build/Assets.xcassets
icons="$assets/AppIcon.appiconset"
mkdir -p "$icons"
sips -z 1024 1024 ../docs/images/logo.png --out "$icons/Icon.png"
echo '{"info":{"author":"xcode","version":1}}' > "$assets/Contents.json"
cat > "$icons/Contents.json" <<'JSON'
{
  "images": [{"filename": "Icon.png", "idiom": "universal", "platform": "ios", "size": "1024x1024"}],
  "info": {"author": "xcode", "version": 1}
}
JSON
