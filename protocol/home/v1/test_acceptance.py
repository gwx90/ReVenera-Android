from copy import deepcopy
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import tempfile
import unittest
from zipfile import ZipFile

from acceptance import archive, compare, verify
from samples import ROOT, run, samples
from validate import ContractError, read_json


class AcceptanceTest(unittest.TestCase):
    def test_every_panel_query_and_click_matches_a_frozen_result(self):
        results = verify()
        self.assertEqual(13, len(results["cases"]))
        for case in samples():
            with self.subTest(case=case["id"]):
                # The client must never need P4's inline smoke-test assertions.
                case.pop("expect")
                panels = results["cases"][case["id"]]
                self.assertEqual([dict(instanceId=k, **v) for k, v in run(case).items()], panels)
                for panel in panels:
                    self.assertEqual(len(panel["items"]), len(panel["commands"]))

    def test_archive_has_reproducible_bytes_and_no_signed_installers(self):
        data = archive()
        self.assertEqual(data, archive())
        with ZipFile(BytesIO(data)) as package:
            files = {"suite.json", "README.md", "layout.json", "host.json", "cases.json",
                     "expected.json", "continue-reading.rvp", "weekly-ranking.rvp"}
            self.assertCountEqual(files, package.namelist())
            for name in files:
                self.assertEqual((ROOT / name).read_bytes(), package.read(name))
            suite = read_json(ROOT / "suite.json")
            self.assertEqual(files - {"suite.json", "README.md"}, suite["sha256"].keys())
            for name, digest in suite["sha256"].items():
                self.assertEqual(digest, sha256(package.read(name)).hexdigest())

    def test_any_change_to_locked_bytes_stops_replay(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            with ZipFile(BytesIO(archive())) as package:
                for name in package.namelist():
                    (folder / name).write_bytes(package.read(name))
            for name in read_json(folder / "suite.json")["sha256"]:
                path = folder / name
                original = path.read_bytes()
                path.write_bytes(original + b" ")
                with self.assertRaisesRegex(ContractError, name):
                    verify(folder)
                path.write_bytes(original)

    def test_comparison_checks_arrays_and_json_types_but_not_object_key_order(self):
        expected = read_json(ROOT / "expected.json")
        compare(expected, dict(reversed(expected.items())))
        for field, change in [
            ("sourceKey", lambda p: p[2]["commands"][0].update(sourceKey="source_a")),
            ("chapterId", lambda p: p[0]["commands"][0].update(chapterId="other")),
            ("page", lambda p: p[0]["commands"][0].update(page=39)),
            ("rank", lambda p: p[1]["items"][0].update(rank=True)),
            ("filters", lambda p: p[1]["query"].pop("filters")),
            ("items", lambda p: p[1]["items"].reverse()),
            ("commands", lambda p: p[1]["commands"].pop()),
            ("instanceId", lambda p: p.reverse()),
        ]:
            actual = deepcopy(expected)
            change(actual["cases"]["home"])
            with self.subTest(field=field), self.assertRaisesRegex(ContractError, "home.*" + field):
                compare(expected, actual)

    def test_incomplete_results_and_leaks_from_hidden_or_denied_slots_fail(self):
        expected = read_json(ROOT / "expected.json")
        for field, change in [
            ("future-layout", lambda c: c.pop("future-layout")),
            ("hide-one", lambda c: c["hide-one"].append(c["home"][1])),
            ("denied", lambda c: c["denied"][0].update(items=c["home"][0]["items"])),
            ("extra", lambda c: c.update(extra=[])),
        ]:
            actual = deepcopy(expected)
            change(actual["cases"])
            with self.subTest(field=field), self.assertRaisesRegex(ContractError, field):
                compare(expected, actual)
