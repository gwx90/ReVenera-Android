import copy
import json
from pathlib import Path
import tempfile
import unittest

from validate import ContractError, read_json, validate

EXAMPLES = Path(__file__).with_name("examples")


class ContractTest(unittest.TestCase):
    def setUp(self):
        self.plugin = read_json(EXAMPLES / "manifest.json")
        self.layout = read_json(EXAMPLES / "layout.json")

    def check(self):
        validate([self.plugin], self.layout)

    def test_two_independent_instances_round_trip(self):
        self.check()
        first, second = self.layout["instances"]
        snapshot = copy.deepcopy(second)
        first.update(sourceKey="other", filters={}, sort={"key": "rank", "direction": "desc"},
                     componentId=second["componentId"], hidden=True)
        self.layout["instances"].reverse()
        self.layout = json.loads(json.dumps(self.layout))
        self.check()
        self.assertEqual(snapshot, self.layout["instances"][0])
        self.assertEqual(first, self.layout["instances"][1])
        validate([self.plugin], {"layoutVersion": 2, "instances": []})

    def test_versions_are_independent(self):
        for obj, field, value in ((self.plugin, "manifestVersion", 2), (self.plugin, "hostApiVersion", 2),
                                  (self.plugin, "pluginVersion", "01.0.0"), (self.layout, "layoutVersion", 1)):
            with self.subTest(field=field), self.assertRaises(ContractError):
                original = obj[field]
                obj[field] = value
                self.check()
            obj[field] = original
        self.plugin["pluginVersion"] = "2.0.0"
        self.check()

    def test_each_identity_is_required_and_declarations_cannot_overlap(self):
        for key in ("instanceId", "pluginId", "providerId", "componentId"):
            with self.subTest(field=key), self.assertRaises(ContractError):
                layout = copy.deepcopy(self.layout)
                del layout["instances"][0][key]
                validate([self.plugin], layout)
        self.plugin["components"][0]["componentId"] = self.plugin["providers"][0]["providerId"]
        with self.assertRaisesRegex(ContractError, "duplicate componentId"):
            validate([self.plugin])

    def test_reserved_and_malformed_ids(self):
        for obj, key in ((self.plugin, "pluginId"), (self.plugin["providers"][0], "providerId"),
                         (self.plugin["components"][0], "componentId"), (self.layout["instances"][0], "instanceId")):
            original = obj[key]
            for value in ("revenera.fake", "ReVenera.fake", "one", ".two", "a..b", "a.b\n", "a." + "x" * 95):
                with self.subTest(field=key, value=value), self.assertRaises(ContractError):
                    obj[key] = value
                    self.check()
            obj[key] = original

    def test_same_id_with_different_content_is_still_a_duplicate(self):
        with self.assertRaisesRegex(ContractError, "pluginId"):
            validate([self.plugin, dict(self.plugin, pluginVersion="2.0.0")], self.layout)
        for items, key, capability in ((self.plugin["providers"], "providerId", "data.future"),
                                       (self.plugin["components"], "componentId", "view.future")):
            self.plugin["optionalCapabilities"].append(capability)
            with self.subTest(field=key), self.assertRaisesRegex(ContractError, key):
                items.append(dict(items[0], capability=capability))
                self.check()
            items.pop()
        self.layout["instances"][1]["instanceId"] = self.layout["instances"][0]["instanceId"]
        with self.assertRaisesRegex(ContractError, "instanceId"):
            self.check()

    def test_unknown_required_capabilities_fail_but_optional_are_allowed(self):
        self.plugin["optionalCapabilities"].append("view.future")
        self.check()
        self.plugin["requiredCapabilities"].append("data.future")
        with self.assertRaisesRegex(ContractError, "data.future"):
            self.check()

    def test_missing_optional_view_allows_generic_presentation(self):
        available = {"data.source-ranking", "view.ranked-list"}
        validate([self.plugin], supported=available)
        bindings = validate([self.plugin], self.layout, supported=available)
        self.assertEqual(("data.source-ranking", "view.ranked-list"), bindings["local.weekly_a"])
        self.assertEqual(("data.source-ranking", None), bindings["local.weekly_b"])

    def test_explicit_null_layout_and_duplicate_object_keys_are_not_ignored(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "manifest.json"
            path.write_text('{"pluginId":"one.id","pluginId":"two.id"}', encoding="utf-8")
            with self.assertRaisesRegex(ContractError, "pluginId"):
                read_json(path)
        with self.assertRaises(ContractError):
            validate([self.plugin], None)

    def test_capability_declarations_and_kinds_must_match(self):
        self.plugin["optionalCapabilities"].append("view.ranked-list")
        with self.assertRaises(ContractError):
            self.check()
        self.plugin["optionalCapabilities"] = []
        with self.assertRaises(ContractError):
            self.check()
        self.plugin["components"][1]["capability"] = "data.source-ranking"
        with self.assertRaises(ContractError):
            self.check()

    def test_plugin_cannot_claim_another_namespace_or_supply_instance_state(self):
        with self.assertRaises(ContractError):
            validate([dict(self.plugin, pluginId="other.package")])
        with self.assertRaises(ContractError):
            validate([dict(self.plugin, instances=self.layout["instances"])])

    def test_instance_references_must_resolve_in_its_own_package(self):
        other = json.loads(json.dumps(self.plugin).replace("community.weekly", "other.weekly"))
        validate([self.plugin, other], self.layout)
        for key, value in (("pluginId", "missing.weekly"), ("providerId", "other.weekly.ranking"),
                           ("componentId", "other.weekly.list"), ("componentId", "community.weekly.ranking")):
            with self.subTest(key=key), self.assertRaises(ContractError):
                layout = copy.deepcopy(self.layout)
                layout["instances"][0][key] = value
                validate([self.plugin, other], layout)

    def test_unknown_keys_and_invalid_instance_settings_fail(self):
        for key, value in (("script", "run"), ("sourceKey", ""), ("filters", {"tag": "wrong"}),
                           ("sort", {"key": "rank", "direction": "up"}), ("hidden", 0)):
            with self.subTest(key=key), self.assertRaises(ContractError):
                layout = copy.deepcopy(self.layout)
                layout["instances"][0][key] = value
                validate([self.plugin], layout)


if __name__ == "__main__":
    unittest.main()
