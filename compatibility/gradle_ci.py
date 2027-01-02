"""Run a Gradle CI step, backing off once for a Maven download failure."""

from pathlib import Path
import re
import subprocess
import sys
import time
from xml.etree import ElementTree


def download_error(output, reports):
    # Gradle resolves libraries before tests. Robolectric downloads Android
    # runtimes inside the test JVM and reports network errors as assertions.
    throttled = re.search(
        r"Could not (?:GET|HEAD) 'https://repo\.maven\.apache\.org/[^']+'.*"
        r"Received status code (?:429|502|503|504)\b", output
    )
    if not throttled and "MavenArtifactFetcher.java" not in output:
        return False
    network = False
    for report in reports:
        for case in ElementTree.parse(report).iter("testcase"):
            for result in case:
                if result.tag not in ("failure", "error"):
                    continue
                trace = result.text or ""
                if "MavenArtifactFetcher.java" not in trace or "java.io.IOException" not in trace:
                    return False
                network = True
    return network or bool(throttled)


def android_reports(root):
    # FOSS navigation tests are one directory closer to the root than library tests.
    for modules in ("app", "core/*", "feature/*"):
        yield from root.glob(f"{modules}/build/test-results/*/TEST-*.xml")


def main(command):
    lines = []
    with subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                          text=True, errors="replace") as process:
        for line in process.stdout:
            print(line, end="", flush=True)
            lines.append(line)
    if process.returncode and download_error("".join(lines), android_reports(Path("."))):
        print("Maven download failed. Waiting 60 seconds before a single retry.", flush=True)
        time.sleep(60)
        return subprocess.call(command)
    return process.returncode


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
