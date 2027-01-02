"""Run the debug app against its own windows. No desktop capture or system input."""
import base64
import os
import re
import signal
import time
from pathlib import Path
import subprocess
import sys
import tempfile
import uuid

APP = Path(__file__).resolve().parents[1] / "build/macOS/Debug/ReVenera.app/Contents/MacOS/ReVenera"
TARGET = APP.parents[5] / "MacReview"
VIEWS = {"Home", "HomeDark", "Resume", "Details", "Narrow", "Empty", "Denied", "Editor", "Conflict"}


READER = {"LibraryEmpty", "LibraryPage", "LibraryHome", "LibraryFind", "LibraryStars", "LibraryNarrow",
          "OnlineDiscover", "OnlineDetail", "HomeSource", "HomeSourceMixed", "SavedDownloads"}


def stop_review(output, token):
    """Stop only the exact debug process that wrote this private report."""
    match = re.search(rb"^REVIEW_PID ([1-9][0-9]*)$", output, re.MULTILINE)
    if not match or int(match[1]) < 2:
        return
    pid = int(match[1])

    def same_launch():
        process = subprocess.run(["/bin/ps", "-ww", "-p", str(pid), "-o", "command="],
                                 stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True)
        command = process.stdout.strip()
        return (process.returncode == 0 and
                any(command.startswith(str(path) + " ") for path in (APP, APP.resolve())) and
                f" -reviewRun {token} " in command)

    for action in (signal.SIGTERM, signal.SIGKILL):
        if not same_launch():
            return
        try:
            os.kill(pid, action)
        except ProcessLookupError:
            return
        time.sleep(1)


def check(flag, expected, *args):
    TARGET.mkdir(exist_ok=True)
    if b"-reviewMac" not in APP.read_bytes() and not (APP.parent / "ReVenera.debug.dylib").exists():
        sys.exit("Build the Debug configuration before running the Mac review.")
    # LaunchServices sends the standard open-application event for a windowed app.
    with tempfile.TemporaryDirectory(dir=TARGET) as folder:
        report = Path(folder) / "events"
        report.touch()
        token = str(uuid.uuid4())
        command = ["/usr/bin/open", "-n", "-W", "--stdout", report, APP.parents[2],
                   "--args", "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-reviewRun", token, flag, *args]
        try:
            status = subprocess.run(command, stdin=subprocess.DEVNULL, timeout=120 if args else 60).returncode
        except subprocess.TimeoutExpired:
            # Preserve app-specific diagnostic events even when LaunchServices
            # cannot return control before the temporary file is removed.
            print("Timed out waiting for", flag, *args[:2], flush=True)
            stop_review(report.read_bytes(), token)
            status = 124
        except KeyboardInterrupt:
            stop_review(report.read_bytes(), token)
            raise
        output = report.read_bytes()
    deferred = b"DEFER foreground commands (window occluded and not key)" in output.splitlines()
    if deferred and not args and flag == "-reviewMac":
        # Only this screenshot depends on the Cmd-Return assertion.
        expected = expected - {"Resume"}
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
        elif line.startswith((b"FAIL ", b"STEP ", b"DEFER ")):
            print(line.decode("utf-8", errors="replace"))
    completion = b"PASS macOS views" if deferred and not args else b"PASS macOS"
    if status or saved != expected or completion not in output.splitlines():
        sys.exit(f"Mac review failed (exit {status}, missing {sorted(expected - saved)})")
    if deferred:
        print("Passed application view checks only.", flag, "Keyboard focus and file panels require a foreground session.")
    else:
        print("Passed", flag, *args[:2])


if __name__ == "__main__":
    if sys.argv[1:] == ["live"]:
        profile = str(uuid.uuid4())
        for phase in ("online", "offline", "reconnect"):
            # A bare trailing UUID can be interpreted as a document to open.
            # Keep all user-default arguments paired for LaunchServices.
            check("-reviewReader", {"Public-" + phase}, phase, "-publicReader", profile)
    elif len(sys.argv) == 1:
        failures = []
        for flag, captures in (("-reviewMac", VIEWS), ("-reviewReader", READER)):
            try:
                check(flag, captures)
            except SystemExit as error:
                failures.append(f"{flag} {error}")
        if failures:
            sys.exit("\n".join(failures))
    else:
        sys.exit("Usage: review.py [live]")
