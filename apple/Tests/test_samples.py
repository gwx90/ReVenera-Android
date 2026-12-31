from pathlib import Path
import json
import tempfile
import unittest

from prepare_samples import SAMPLES, inputs


class SampleInputTest(unittest.TestCase):
    def test_only_the_two_manifests_and_three_inputs_ship(self):
        files = inputs(SAMPLES)
        self.assertEqual(set(files), {"continue-reading.json", "weekly-ranking.json",
                                     "host.json", "layout.json", "cases.json"})
        scenarios = json.loads(files["cases.json"])
        self.assertEqual(13, len(scenarios))
        self.assertTrue(all("expect" not in row for row in scenarios))
        self.assertEqual("demo.home", json.loads(files["continue-reading.json"])["pluginId"])
        self.assertEqual("community.weekly", json.loads(files["weekly-ranking.json"])["pluginId"])

    def test_tampered_input_fails_before_opening_the_package(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            for file in SAMPLES.iterdir():
                if file.is_file():
                    (root / file.name).write_bytes(file.read_bytes())
            for name in ("weekly-ranking.rvp", "continue-reading.rvp", "host.json", "cases.json", "layout.json"):
                with self.subTest(name=name):
                    (root / name).write_bytes(b"invalid")
                    with self.assertRaisesRegex(ValueError, name):
                        inputs(root)
                    (root / name).write_bytes((SAMPLES / name).read_bytes())
