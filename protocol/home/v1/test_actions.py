import copy
from pathlib import Path
import unittest

from actions import ActionHost, Permission
from validate import ContractError, read_json, validate

EXAMPLES = Path(__file__).with_name("examples")


class ActionTest(unittest.TestCase):
    def setUp(self):
        self.recent, self.counts, self.daily, self.ranking = read_json(EXAMPLES / "snapshots.json")
        self.plugin = read_json(EXAMPLES / "manifest.json")
        self.instance = read_json(EXAMPLES / "layout.json")["instances"][0]
        self.grants = set()
        self.host = ActionHost([self.plugin], self.instance, "batch-7", self.grants)
        self.query, self.details = read_json(EXAMPLES / "actions.json")

    def bind(self, snapshot, view, actions):
        provider = snapshot["providerId"]
        manifest = dict(self.plugin, pluginId="demo.home", requiredCapabilities=[snapshot["kind"], view],
                        optionalCapabilities=[], components=[{"componentId": "demo.home.view", "capability": view}],
                        providers=[{"providerId": provider, "capability": snapshot["kind"], "actions": actions}])
        instance = dict(self.instance, pluginId="demo.home", sourceKey=None, providerId=provider,
                        instanceId=snapshot["instanceId"], componentId="demo.home.view")
        host = ActionHost([manifest], instance, "batch-7", self.grants)
        self.grants.add(host.permission)
        host.accept("batch-7", snapshot)
        return host, dict(self.details, providerId=provider, instanceId=snapshot["instanceId"])

    def test_ranking_only_requires_its_exact_source_and_instance(self):
        self.assertEqual(Permission("community.weekly", "1.2.0", "local.weekly_a", "community.weekly.ranking",
                                    "ranking.query", "source_a"), self.host.permission)
        for change in ({"sourceKey": "source_b"}, {"instanceId": "local.weekly_b"}, {"pluginVersion": "2.0.0"}):
            other = dict(self.instance, **change) if "pluginVersion" not in change else self.instance
            plugin = dict(self.plugin, **change) if "pluginVersion" in change else self.plugin
            self.grants.add(ActionHost([plugin], other, "other", self.grants).permission)
        with self.assertRaises(ContractError):
            self.host.dispatch(self.query)
        self.grants.add(self.host.permission)
        self.assertEqual(dict(action="query-ranking", sourceKey="source_a", filters=self.instance["filters"],
                              sort=self.instance["sort"]), self.host.dispatch(self.query))
        with self.assertRaises(ContractError):
            self.host.dispatch(dict(self.query, sourceKey="source_b"))
        with self.assertRaises(ContractError):
            ActionHost([self.plugin], dict(self.instance, sourceKey=None), "other", self.grants)

    def test_only_registered_actions_can_be_declared_and_dispatched(self):
        for actions in (["resume"], ["open-url"], ["query-ranking"] * 2):
            plugin = copy.deepcopy(self.plugin)
            plugin["providers"][0]["actions"] = actions
            with self.assertRaises(ContractError):
                validate([plugin])
        self.grants.add(self.host.permission)
        self.host.accept("batch-7", self.ranking)
        for extra in ({"action": "resume"}, {"action": "open-url"}, {"page": 100}, {"url": "file:///a"},
                      {"title": "伪造标题"}, {"providerId": "demo.home.recent"}, {"instanceId": "local.other"}):
            with self.subTest(extra=extra), self.assertRaises(ContractError):
                self.host.dispatch(dict(self.details, **extra))
        host, event = self.bind(self.recent, "view.continue-reading", ["resume"])
        with self.assertRaises(ContractError):
            host.dispatch(event)

    def test_rejected_late_results_cannot_replace_current_items(self):
        self.grants.add(self.host.permission)
        self.host.accept("batch-7", self.ranking)
        self.ranking["items"][0]["title"] = "过期"
        with self.assertRaises(ContractError):
            self.host.accept("batch-6", self.ranking)
        for key in ("requestId", "sourceKey", "comicId"):
            with self.assertRaises(ContractError):
                self.host.dispatch(dict(self.details, **{key: "stale"}))
        self.assertEqual("远行", self.host.dispatch(self.details)["title"])
        self.host.refresh("batch-8")
        with self.assertRaises(ContractError):
            self.host.dispatch(dict(self.details, requestId="batch-8"))
        self.host.accept("batch-8", self.ranking)
        with self.assertRaises(ContractError):
            self.host.dispatch(self.details)
        self.host.refresh("batch-9")
        with self.assertRaises(ContractError):
            self.host.refresh("batch-7")

    def test_revoke_hide_and_editor_block_actions(self):
        self.grants.add(self.host.permission)
        self.host.accept("batch-7", self.ranking)
        with self.assertRaises(ContractError):
            self.host.dispatch(self.details, editing=True)
        self.grants.clear()
        with self.assertRaises(ContractError):
            self.host.dispatch(self.details)
        with self.assertRaises(ContractError):
            self.host.accept("batch-7", self.ranking)
        with self.assertRaises(ContractError):
            ActionHost([self.plugin], dict(self.instance, hidden=True), "other", self.grants)

    def test_details_use_both_keys_and_refuse_empty_or_removed_entries(self):
        host, event = self.bind(self.daily, "view.comic-grid", ["open-details"])
        self.assertEqual("远行", host.dispatch(event)["title"])
        self.assertEqual("山间来信", host.dispatch(dict(event, sourceKey="source_b"))["title"])
        self.daily["items"].pop(0)
        host.accept("batch-7", self.daily)
        with self.assertRaises(ContractError):
            host.dispatch(event)
        del self.daily["items"]
        host.accept("batch-7", dict(self.daily, state="empty"))
        with self.assertRaises(ContractError):
            host.dispatch(dict(event, sourceKey="source_b"))

    def test_resume_prefers_stable_id_and_preserves_group_and_page(self):
        host, event = self.bind(self.recent, "view.continue-reading", ["resume"])
        event["action"] = "resume"
        target = dict(action="resume", sourceKey="source_a", comicId="42", chapterId="ep12",
                      chapterGroup=2, episode=12, page=38)
        self.assertEqual(target, host.dispatch(event))
        directory = [["ep12"], ["ep1", "ep12"]]
        self.assertEqual(dict(target, episode=2), host.dispatch(event, chapters=directory))
        self.assertEqual(dict(target, episode=1, chapterGroup=1), host.dispatch(event, chapters=[["ep12"], []]))
        self.assertEqual(dict(target, episode=1, chapterGroup=None), host.dispatch(event, chapters=["ep12"]))
        for missing in (["wrong"] * 12, [["ep12"], [], ["ep12"]]):
            with self.assertRaises(ContractError):
                host.dispatch(event, chapters=missing)
        with self.assertRaises(ContractError):
            host.dispatch(dict(event, page=1))

    def test_legacy_position_is_one_based_and_must_still_exist(self):
        self.recent["items"][0]["progress"].pop("chapterId")
        host, event = self.bind(self.recent, "view.continue-reading", ["resume"])
        event["action"] = "resume"
        ids = [f"ep{i + 1}" for i in range(12)]
        self.assertEqual("ep12", host.dispatch(event, chapters=[[], ids])["chapterId"])
        with self.assertRaises(ContractError):
            host.dispatch(event, chapters=[ids])
        # JSON Schema accepts 12.0 as an integer. Legacy ungrouped ordinals span groups.
        self.recent["items"][0]["progress"] = {"episode": 12.0, "page": 38}
        host.accept("batch-7", self.recent)
        self.assertEqual(dict(action="resume", sourceKey="source_a", comicId="42", chapterId="ep12",
                              chapterGroup=2, episode=2, page=38),
                         host.dispatch(event, chapters=[ids[:10], ids[10:]]))

    def test_shortcut_must_exist_in_the_current_counts(self):
        host, event = self.bind(self.counts, "view.action-group", ["open-shortcut"])
        del event["sourceKey"], event["comicId"]
        event.update(action="open-shortcut", entry="local")
        self.assertEqual(dict(action="open-shortcut", entry="local"), host.dispatch(event))
        self.counts["items"].pop(1)
        host.accept("batch-7", self.counts)
        with self.assertRaises(ContractError):
            host.dispatch(event)

    def test_display_only_manifest_never_implicitly_grants_navigation(self):
        del self.plugin["providers"][0]["actions"]
        host = ActionHost([self.plugin], self.instance, "batch-7", self.grants)
        with self.assertRaises(ContractError):
            host.authorize_load("batch-7")
        self.grants.add(host.permission)
        host.authorize_load("batch-7")
        host.accept("batch-7", self.ranking)
        with self.assertRaises(ContractError):
            host.dispatch(self.details)

    def test_single_volume_without_chapter_id_preserves_its_page(self):
        self.recent["items"][0]["progress"] = {"episode": 1, "page": 38}
        host, event = self.bind(self.recent, "view.continue-reading", ["resume"])
        self.assertEqual(38, host.dispatch(dict(event, action="resume"), chapters=[])["page"])
