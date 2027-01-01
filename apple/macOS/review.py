"""Run the debug app against its own windows. No desktop capture or system input."""
import base64
from pathlib import Path
import subprocess
import sys
import tempfile
import uuid

APP = Path(__file__).resolve().parents[1] / "build/macOS/Debug/ReVenera.app/Contents/MacOS/ReVenera"
TARGET = APP.parents[5] / "MacReview"
VIEWS = {"Home", "HomeDark", "Resume", "Details", "Narrow", "Empty", "Denied", "Editor", "Conflict"}


READER = {"LibraryEmpty", "LibraryPage", "LibraryHome", "LibraryFind", "LibraryStars", "LibraryNarrow",
          "OnlineDiscover", "OnlineDetail", "SavedDownloads"}


def check(flag, expected, *args):
    TARGET.mkdir(exist_ok=True)
    if b"-reviewMac" not in APP.read_bytes() and not (APP.parent / "ReVenera.debug.dylib").exists():
        sys.exit("Build the Debug configuration before running the Mac review.")
    # LaunchServices sends the standard open-application event for a windowed app.
    with tempfile.TemporaryDirectory(dir=TARGET) as folder:
        report = Path(folder) / "events"
        report.touch()
        result = subprocess.run(["/usr/bin/open", "-n", "-W", "--stdout", report, APP.parents[2],
                                 "--args", "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", flag, *args],
                                stdin=subprocess.DEVNULL, timeout=120 if args else 60)
        status, output = result.returncode, report.read_bytes()
    saved = set()
    for line in output.splitlines():
        if line.startswith(b"IMAGE "):
            _, raw_name, payload = line.split(b" ", 2)
            name = raw_name.decode("ascii")
            image = base64.b64decode(payload, validate=True)
            if name not in expected or not image.startswith(b"\x89PNG\r\n\x1a\n"):
                sys.exit("Unexpected window attachment")
            (TARGET / f"{name}.png").write_bytes(image)
            saved.add(name)
            print("Captured", name, len(image))
        elif line.startswith((b"FAIL ", b"STEP ")):
            print(line.decode("utf-8", errors="replace"))
    if status or saved != expected or b"PASS macOS" not in output.splitlines():
        sys.exit(f"Mac review failed (exit {status}, missing {sorted(expected - saved)})")
    print("Passed", flag, *args[:2])


if __name__ == "__main__":
    if sys.argv[1:] == ["live"]:
        profile = str(uuid.uuid4())
        for phase in ("online", "offline", "reconnect"):
            check("-reviewReader", {"Public-" + phase}, "-publicReader", phase, profile)
    elif len(sys.argv) == 1:
        check("-reviewMac", VIEWS)
        check("-reviewReader", READER)
    else:
        sys.exit("Usage: review.py [live]")
