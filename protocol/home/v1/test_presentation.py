import copy
from pathlib import Path
import unittest

from validate import ContractError, EXAMPLE_HOST, read_json
from presentation import plan, retry, validate_snapshot

EXAMPLES = Path(__file__).with_name("examples")


class PresentationTest(unittest.TestCase):
    def setUp(self):
        self.recent, self.counts, self.daily, self.ranking = read_json(EXAMPLES / "snapshots.json")
        self.plugin = read_json(EXAMPLES / "manifest.json")
        self.instance = read_json(EXAMPLES / "layout.json")["instances"][0]

    def render(self, data, view, width=390, device="touch"):
        plugin = copy.deepcopy(self.plugin)
        plugin["pluginId"] = data["providerId"].rsplit(".", 1)[0]
        plugin["providers"] = [{"providerId": data["providerId"], "capability": data["kind"]}]
        component = plugin["pluginId"] + ".component"
        plugin["components"] = [{"componentId": component, "capability": view}]
        plugin["requiredCapabilities"] = [data["kind"], view]
        plugin["optionalCapabilities"] = []
        instance = dict(self.instance, instanceId=data["instanceId"], pluginId=plugin["pluginId"],
                        providerId=data["providerId"], componentId=component, sourceKey=None)
        return plan([plugin], instance, data, width, device)

    def test_four_providers_and_five_independent_views(self):
        for data, view, component in (
            (self.recent, "view.continue-reading", "ContinueReading"),
            (self.counts, "view.action-group", "ActionGroup"),
            (self.daily, "view.comic-carousel", "ComicCarousel"),
            (self.ranking, "view.ranked-list", "RankedList"),
            (self.ranking, "view.comic-grid", "ComicGrid"),
        ):
            with self.subTest(component=component):
                original = copy.deepcopy(data)
                result = self.render(data, view)
                self.assertEqual(component, result["component"])
                self.assertEqual(original, result["snapshot"])
                self.assertEqual(original, data)

    def test_window_and_input_change_layout_without_changing_data(self):
        def layout(width, device):
            return self.render(self.daily, "view.comic-grid", width, device)["layout"]
        self.assertEqual("compact", layout(600, "touch")["widthClass"])
        self.assertEqual("medium", layout(601, "touch")["widthClass"])
        self.assertEqual("medium", layout(1300, "pointer")["widthClass"])
        self.assertEqual("expanded", layout(1301, "keyboard")["widthClass"])
        self.assertLess(layout(390, "touch")["columns"], layout(900, "touch")["columns"])
        self.assertLess(layout(900, "touch")["columns"], layout(900, "pointer")["columns"])
        self.assertEqual("focus", layout(900, "keyboard")["navigation"])
        for width, device in ((0, "touch"), (600, "unknown")):
            with self.assertRaises(ContractError):
                layout(width, device)

    def test_incompatible_views_fail_and_missing_optional_view_keeps_rank_and_identity(self):
        with self.assertRaises(ContractError):
            self.render(self.counts, "view.ranked-list")
        with self.assertRaises(ContractError):
            self.render(self.daily, "view.continue-reading")
        instance = dict(self.instance, componentId="community.weekly.grid")
        result = plan([self.plugin], instance, self.ranking, 860, "pointer", EXAMPLE_HOST - {"view.comic-grid"})
        self.assertEqual("ComicList", result["component"])
        self.assertEqual(self.ranking, result["snapshot"])
        with self.assertRaises(ContractError):
            plan([self.plugin], instance, self.ranking, 860, "pointer", EXAMPLE_HOST - {"view.ranked-list"})

    def test_unknown_optional_action_view_falls_back_but_unavailable_data_does_not(self):
        self.plugin.update(
            pluginId="demo.home", requiredCapabilities=[],
            optionalCapabilities=["data.shortcut-counts", "view.future"],
            providers=[{"providerId": self.counts["providerId"], "capability": "data.shortcut-counts"}],
            components=[{"componentId": "demo.home.future", "capability": "view.future"}],
        )
        instance = dict(self.instance, instanceId=self.counts["instanceId"], pluginId="demo.home",
                        providerId=self.counts["providerId"], componentId="demo.home.future", sourceKey=None)
        result = plan([self.plugin], instance, self.counts, 390, "touch")
        self.assertEqual("ActionList", result["component"])
        self.assertEqual(0, result["snapshot"]["items"][1]["count"])
        with self.assertRaisesRegex(ContractError, "unavailable capability"):
            plan([self.plugin], instance, self.counts, 390, "touch", EXAMPLE_HOST - {"data.shortcut-counts"})

    def test_loading_empty_error_and_retry_are_mutually_exclusive(self):
        data = self.ranking
        del data["items"]
        for state in ("loading", "empty", "retrying"):
            snapshot = dict(data, state=state)
            self.assertFalse(self.render(snapshot, "view.ranked-list")["canRetry"])
            with self.assertRaises(ContractError):
                retry(snapshot)
        failure = dict(data, state="error", error={"code": "offline", "message": "连接失败", "retryable": True})
        self.assertTrue(self.render(failure, "view.ranked-list")["canRetry"])
        self.assertEqual(dict(data, state="retrying"), retry(failure))
        failure["error"]["retryable"] = False
        with self.assertRaises(ContractError):
            retry(failure)
        for invalid in (data, dict(data, items=[]), dict(data, state="error"), dict(failure, items=[]),
                        dict(data, state="empty", items=[]), dict(data, state="loading", componentId="a.b")):
            with self.assertRaises(ContractError):
                validate_snapshot(invalid)

    def test_ready_items_obey_their_data_contract(self):
        self.recent["items"][0]["progress"]["page"] = 0
        self.counts["items"][1]["count"] = -1
        self.ranking["items"][0].pop("rank")
        self.daily["items"][1]["sourceKey"] = "source_a"
        for invalid in (self.recent, self.counts, self.daily, self.ranking):
            with self.subTest(kind=invalid["kind"]), self.assertRaises(ContractError):
                validate_snapshot(invalid)

    def test_optional_position_fields_and_duplicate_or_mixed_items(self):
        progress = self.recent["items"][0]["progress"]
        progress.update(chapterId=None, chapterGroup=None, maxPage=None)
        validate_snapshot(self.recent)
        progress["maxPage"] = 37
        self.counts["items"].append({"entry": "local", "count": 10})
        self.daily["items"][0]["rank"] = 1
        self.ranking["items"][0]["componentId"] = "community.weekly.list"
        for invalid in (self.recent, self.counts, self.daily, self.ranking):
            with self.subTest(kind=invalid["kind"]), self.assertRaises(ContractError):
                validate_snapshot(invalid)

    def test_wrong_source_provider_or_instance_is_not_rendered(self):
        baseline = plan([self.plugin], self.instance, self.ranking, 360, "touch")
        self.assertEqual("RankedList", baseline["component"])
        baseline["snapshot"]["items"].clear()
        self.assertEqual(1, len(self.ranking["items"]))
        for change in ({"instanceId": "local.other"}, {"providerId": "community.weekly.other"},
                       {"kind": "data.daily-recommendations", "items": self.daily["items"][:1]},
                       {"items": [dict(self.ranking["items"][0], sourceKey="other")]}):
            with self.subTest(change=change), self.assertRaises(ContractError):
                plan([self.plugin], self.instance, dict(self.ranking, **change), 360, "touch")
        self.instance["hidden"] = True
        self.assertIsNone(plan([self.plugin], self.instance, None, 360, "touch"))
