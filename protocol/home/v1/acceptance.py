"""Verify the shared home fixtures, export them or compare a client's offline replay."""

import argparse
from hashlib import sha256
from pathlib import Path

from samples import PACKAGES, ROOT, run, zip_files
from validate import ContractError, read_json

VERSION = 1
FILES = {*PACKAGES, "layout.json", "host.json", "cases.json", "expected.json"}


def compare(expected, actual, path="$"):
    """Compare JSON values strictly. A client's object member order is immaterial."""
    if type(actual) is not type(expected):
        raise ContractError(f"{path}: expected {type(expected).__name__}, got {type(actual).__name__}")
    if isinstance(expected, dict):
        missing = expected.keys() - actual.keys()
        extra = actual.keys() - expected.keys()
        if missing or extra:
            raise ContractError(f"{path}: missing {sorted(missing)}, unexpected {sorted(extra)}")
        for key, value in expected.items():
            compare(value, actual[key], f"{path}.{key}")
    elif isinstance(expected, list):
        if len(expected) != len(actual):
            raise ContractError(f"{path}: expected {len(expected)} entries, got {len(actual)}")
        for i, value in enumerate(expected):
            compare(value, actual[i], f"{path}[{i}]")
    elif expected != actual:
        raise ContractError(f"{path}: expected {expected!r}, got {actual!r}")


def verify(root=ROOT):
    # Check fixed names and raw bytes before opening either package or replaying any scenario.
    digests = {name: sha256((root / name).read_bytes()).hexdigest() for name in sorted(FILES)}
    compare(read_json(root / "suite.json"), {"suiteVersion": VERSION, "sha256": digests}, "suite.json")
    expected = read_json(root / "expected.json")
    cases = {}
    for case in read_json(root / "cases.json"):
        key = case["id"]
        if key in cases:
            raise ContractError(f"duplicate case {key}")
        case.pop("expect", None)
        # A JSON object cannot communicate visible order to every client. Use an array.
        panels = run(case, root)
        cases[key] = [dict(instanceId=name, **panel) for name, panel in panels.items()]
    compare(expected, {"suiteVersion": VERSION, "cases": cases})
    return expected


def archive():
    verify()
    return zip_files({name: (ROOT / name).read_bytes() for name in FILES | {"suite.json", "README.md"}})


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--pack", type=Path, help="write a portable, reproducible ZIP")
    mode.add_argument("--check", type=Path, help="compare all cases with a client's result JSON")
    args = parser.parse_args()
    try:
        if args.pack:
            data = archive()
            args.pack.parent.mkdir(parents=True, exist_ok=True)
            args.pack.write_bytes(data)
            print(f"{args.pack}  SHA-256 {sha256(data).hexdigest()}")
        else:
            expected = verify()
            if args.check:
                compare(expected, read_json(args.check))
            print(f"Home suite v{VERSION}: {len(expected['cases'])} cases OK")
    except (OSError, ValueError) as error:
        parser.error(str(error))
