"""Run the debug app against its own windows. No desktop capture or system input."""
import base64
from pathlib import Path
import subprocess
import sys

APP = Path(__file__).resolve().parents[1] / "build/macOS/ReVenera.app/Contents/MacOS/ReVenera"
TARGET = APP.parents[3] / "MacReview"
VIEWS = {"Home", "HomeDark", "Resume", "Details", "Narrow", "Denied", "Editor", "Conflict"}


def main():
    TARGET.mkdir(exist_ok=True)
    result = subprocess.run([APP, "-reviewMac", "-ApplePersistenceIgnoreState", "YES"],
                            capture_output=True, timeout=90)
    saved = set()
    for line in result.stdout.splitlines():
        if line.startswith(b"IMAGE "):
            _, raw_name, payload = line.split(b" ", 2)
            name = raw_name.decode("ascii")
            image = base64.b64decode(payload, validate=True)
            if name not in VIEWS or not image.startswith(b"\x89PNG\r\n\x1a\n"):
                sys.exit("Unexpected window attachment")
            (TARGET / f"{name}.png").write_bytes(image)
            saved.add(name)
            print("Captured", name, len(image))
        elif line.startswith(b"FAIL "):
            print(line.decode("utf-8", errors="replace"))
    if result.returncode or saved != VIEWS or b"PASS macOS" not in result.stdout.splitlines():
        sys.exit(f"Mac review failed (exit {result.returncode}, missing {sorted(VIEWS - saved)})")
    print("Mac review passed: commands, resize, two windows, conflict, reload and file round trip")


if __name__ == "__main__":
    main()
