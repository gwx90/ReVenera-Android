"""Attach a common UI test to throw-away source archives of two Apple clients."""
import base64
from pathlib import Path
import re
import sys
import uuid

HERE = Path(__file__).resolve().parent


def inject(folder, mac, profile):
    app = folder / "apple"
    if not mac:
        test = (HERE / "ReaderUITests.swift").read_text().replace("PROFILE_UUID", str(profile))
        (app / "Tests/UI/ReaderUITests.swift").write_text(test)
        return

    # Both apps use the same debug-only capture and pixel checks. No code
    # in the archive reader, library or application storage is replaced.
    helper = Path("macOS/App/MacReview.swift")
    (app / helper).write_bytes((HERE.parents[1] / helper).read_bytes())
    # The Mac review already starts a sandboxed app with a private library.
    # Keep its accessibility inspection, screenshot and failure reporting.
    # Retain this one profile for exactly the next two launches.
    source = app / "macOS/App/ReaderReview.swift"
    original = source.read_text()
    if "REVIEW_PID " not in original:
        # B3 predates the review watchdog. Publish the PID during app startup,
        # even if the session never opens a visible NSWindow.
        entry = '    static let enabled = CommandLine.arguments.contains("-reviewReader")'
        if original.count(entry) != 1:
            sys.exit("Missing B3 review startup")
        original = original.replace(entry, """    static let enabled: Bool = {
        let active = CommandLine.arguments.contains("-reviewReader")
        if active { MacReview.emit("REVIEW_PID " + String(ProcessInfo.processInfo.processIdentifier)) }
        return active
    }()""")
    original, count = re.subn(r'private static let suite = .*',
                              f'private static let suite = "ReVeneraReview-{profile}"', original)
    if count != 1:
        sys.exit("Missing private Mac review suite")
    for before, after in [
        ("try await check(window, reader, open)", "try await checkUpgrade(window, reader)"),
        ("defaults.removePersistentDomain(forName: suite)",
         'if status != 0 || CommandLine.arguments.last == "Rollback" { defaults.removePersistentDomain(forName: suite)'),
        ("try? FileManager.default.removeItem(at: directory)", "try? FileManager.default.removeItem(at: directory) }"),
    ]:
        if original.count(before) != 1:
            sys.exit("Mac review entry point changed")
        original = original.replace(before, after)
    cbz = (folder / "protocol/reading/chapters.cbz").read_bytes()
    test = (HERE / "ReaderReview.swift").read_text().replace("CBZ_BYTES", base64.b64encode(cbz).decode())
    source.write_text(original + "\n" + test)


if __name__ == "__main__":
    identity = uuid.uuid4()
    temporary = Path(sys.argv[1])
    for name in ("previous", "current"):
        inject(temporary / name, sys.argv[2] == "Mac", identity)
