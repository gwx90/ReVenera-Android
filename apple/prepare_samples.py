"""Prepare the pinned C1 suite and optional debug-only source fixtures."""

from hashlib import sha256
from io import BytesIO
import argparse
import json
from pathlib import Path
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parent
SAMPLES = ROOT.parent / "protocol/home/v1/samples"
OUTPUT = ROOT / "build/HomeSamples"
PACKAGES = ("continue-reading.rvp", "weekly-ranking.rvp")


def inputs(folder):
    suite = json.loads((folder / "suite.json").read_bytes())
    if suite["suiteVersion"] != 1:
        raise ValueError("Unsupported home suite")
    data = {}
    for name in (*PACKAGES, "host.json", "layout.json", "cases.json", "expected.json"):
        raw = (folder / name).read_bytes()
        if sha256(raw).hexdigest() != suite["sha256"][name]:
            raise ValueError(f"Unexpected C1 bytes in {name}")
        data[name] = raw

    result = {name: data[name] for name in ("host.json", "layout.json")}
    for name in PACKAGES:
        with ZipFile(BytesIO(data[name])) as package:
            if package.namelist() != ["manifest.json"]:
                raise ValueError(f"Unexpected entries in {name}")
            result[Path(name).stem + ".json"] = package.read("manifest.json")
    cases = json.loads(data["cases.json"])
    for case in cases:
        case.pop("expect", None)
    result["cases.json"] = json.dumps(cases, ensure_ascii=False, indent=2).encode("utf-8")
    return result


def prepare(output, browse=False):
    resources = inputs(SAMPLES)
    output.mkdir(parents=True, exist_ok=True)
    # Re-running verify or a build after preparing an Apple app must not
    # reject the same known files. Unknown resources remain a hard error.
    for name in ("browse.js", "second.js"):
        if browse or (output / name).exists():
            resources[name] = (ROOT.parent / "protocol/source/v1" / name).read_bytes()
    extra = {p.name for p in output.iterdir()} - resources.keys()
    if extra:
        raise SystemExit(f"Unexpected files in {output}: {sorted(extra)}")
    for name, data in resources.items():
        (output / name).write_bytes(data)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--browse", action="store_true", help="include the Apple debug source fixtures")
    prepare(OUTPUT, parser.parse_args().browse)
    print(f"Prepared offline samples in {OUTPUT}")
