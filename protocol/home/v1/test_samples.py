from copy import deepcopy
from io import BytesIO
import json
import unittest
from zipfile import ZipFile

from samples import PACKAGES, ROOT, bundle, preview, run, samples
from validate import ContractError, read_json, validate


class SampleTest(unittest.TestCase):
    def test_packages_are_reproducible_and_contain_only_the_manifest(self):
        self.assertEqual({"continue-reading.rvp", "weekly-ranking.rvp"}, set(PACKAGES))
        for name, source in PACKAGES.items():
            data = (ROOT / name).read_bytes()
            self.assertEqual(bundle(source), data)
            with ZipFile(BytesIO(data)) as archive:
                self.assertEqual(["manifest.json"], archive.namelist())
                manifest = json.loads(archive.read("manifest.json"))
                self.assertEqual(read_json(source), manifest)
                validate([manifest])

    def test_clients_can_replay_every_case_with_only_json_and_the_two_packages(self):
        seen = set()
        for case in samples():
            with self.subTest(case=case["id"]):
                self.assertNotIn(case["id"], seen)
                seen.add(case["id"])
                before = deepcopy(case)
                actual = run(case)
                self.assertEqual(case, before)
                for instance, fields in case["expect"].items():
                    if fields is None:
                        self.assertNotIn(instance, actual)
                        continue
                    for field, expected in fields.items():
                        self.assertEqual(expected, actual[instance][field], (instance, field))
        self.assertTrue({"home", "empty", "missing-source", "no-week", "unknown-view", "denied", "same-id",
                         "future-layout", "future-manifest", "swap-views", "hide-one"} <= seen)

    def test_changing_source_requires_reauthorization_and_keeps_second_instance_intact(self):
        cases = {case["id"]: case for case in samples()}
        home = run(cases["home"])
        changed = run(cases["change-source"])
        granted = run(cases["grant-source"])
        self.assertIsNone(changed["local.weekly_a"]["query"])
        self.assertEqual("山间来信", granted["local.weekly_a"]["commands"][0]["title"])
        self.assertEqual(home["local.weekly_b"], changed["local.weekly_b"])
        self.assertEqual(home["local.weekly_b"], granted["local.weekly_b"])
        self.assertEqual(home["local.weekly_a"]["query"]["filters"],
                         granted["local.weekly_a"]["query"]["filters"])

    def test_resume_and_same_id_in_two_visible_rankings(self):
        panels = run(samples()[0])
        self.assertEqual(["local.read", "local.weekly_a", "local.weekly_b"], list(panels))
        recent, a, b = panels.values()
        self.assertEqual(["ContinueReading", "RankedList", "ComicGrid"],
                         [p["component"] for p in (recent, a, b)])
        self.assertEqual(dict(action="resume", sourceKey="source_a", comicId="42", chapterId="ep12",
                              chapterGroup=2, episode=12, page=38), recent["commands"][0])
        for source, title, panel in [("source_a", "远行", a), ("source_b", "山间来信", b)]:
            self.assertEqual(dict(action="open-details", sourceKey=source, comicId="42", title=title, cover=None),
                             panel["commands"][0])
            self.assertEqual(["week"], panel["query"]["filters"]["period"])
            self.assertEqual(source, panel["query"]["sourceKey"])
            self.assertEqual([1, 2, 3, 4], [x["rank"] for x in panel["items"]])

    def test_denied_and_unavailable_instances_never_reuse_another_sources_data(self):
        cases = {case["id"]: case for case in samples()}
        for name in ("missing-source", "no-week", "denied"):
            panels = run(cases[name])
            self.assertEqual([], panels["local.weekly_a"]["commands"])
            self.assertEqual([], panels["local.weekly_a"]["items"])
            self.assertEqual("source_b", panels["local.weekly_b"]["commands"][0]["sourceKey"])
        denied = run(cases["denied"])
        self.assertIsNone(denied["local.weekly_a"]["query"])
        self.assertEqual([], denied["local.read"]["items"])
        self.assertNotIn("local.weekly_a", run(cases["hide-one"]))

    def test_offline_preview_contains_only_resolved_panels_and_escapes_book_titles(self):
        case = next(c for c in samples() if c["id"] == "same-id")
        case["sources"]["source_a"]["week"][0]["title"] = "</script>测试"
        page = preview([case])
        payload = page.split('id="samples">', 1)[1].split("</script>", 1)[0]
        self.assertEqual([dict(id=case["id"], label=case["label"], panels=run(case))], json.loads(payload))
        self.assertNotIn("history.read", page)
        self.assertNotIn("ranking.query", page)

    def test_unavailable_weekly_package_preserves_its_two_slots_without_reading_content(self):
        panels = run(next(c for c in samples() if c["id"] == "future-manifest"))
        for key in ("a", "b"):
            panel = panels["local.weekly_" + key]
            self.assertEqual("source_" + key, panel["sourceKey"])
            self.assertEqual([], panel["items"])
            self.assertIsNone(panel["query"])
        self.assertEqual("resume", panels["local.read"]["commands"][0]["action"])

    def test_unregistered_component_is_rejected_even_if_an_optional_view_can_fall_back(self):
        case = dict(samples()[0], instances={"local.weekly_b": {"componentId": "community.weekly.missing"}})
        with self.assertRaises(ContractError):
            run(case)
