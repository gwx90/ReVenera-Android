"""Check the client plan against the Android entry points and the home v1 catalog."""
import json
from pathlib import Path
import re
import unittest


ROOT = Path(__file__).resolve().parents[1]


def read(path):
    return (ROOT / path).read_text(encoding="utf-8")


def kotlin(module, name):
    return read(f"{module}/src/main/kotlin/com/github/gwx90/revenera/{name}.kt")


def entries():
    # Only inventory the declarations in these catalogs. Screen behavior needs UI tests.
    routes = kotlin("app", "AppRoutes")
    yield from re.findall(r'"(:feature:[\w-]+)"', read("settings.gradle.kts"))
    yield from re.findall(r"\bdata\s+(?:object|class)\s+(\w+Route)\b", routes)
    for name, source in (
        ("MainTab", routes),
        ("LibraryEntry", kotlin("core/designsystem", "core/designsystem/LibraryStrip")),
        ("Section", kotlin("feature/settings", "feature/settings/SettingsCatalog")),
    ):
        body = source.split(f"enum class {name}", 1)[1].split(";", 1)[0]
        for key in re.findall(r"(?:^|,)\s*([A-Z][A-Z_0-9]*)\s*\(", body, re.M):
            yield f"{name}.{key}"
    layout = kotlin("core/model", "core/model/HomeLayoutConfig")
    yield from re.findall(r"const val (MODULE_\w+)\s*=", layout)
    presentation = json.loads(read("protocol/home/v1/presentation.json"))
    yield from presentation["providers"]
    yield from presentation["components"]
    actions = json.loads(read("protocol/home/v1/actions.json"))
    for provider in actions.values():
        yield from provider["actions"]


class ClientCoverageTest(unittest.TestCase):
    def test_desktop_destinations_cover_android_navigation(self):
        # Check the actual catalogs, not localized strings or screenshot contents.
        aliases = {"FOLLOW": "updates", "IMAGES": "pictures"}
        required = {aliases.get(name, name.lower()) for item in entries()
                    for category, _, name in [item.partition(".")]
                    if category in {"MainTab", "LibraryEntry"}}
        required.add("sources")
        mac = read("apple/macOS/App/ReaderShelf.swift")
        sections = re.findall(r"entries\(\[([^\]]+)\]\)", mac)
        sidebar = {key for row in sections for key in re.findall(r"\.(\w+)", row)}
        cases = re.findall(r"case ([^:\n]+):", mac)
        routes = {key for row in cases for key in re.findall(r"\.(\w+)", row)}
        self.assertFalse(required - (sidebar & routes), f"Mac 缺少 {required - (sidebar & routes)}")
        self.assertIn(".searchable(", mac)
        self.assertIn("Settings {", read("apple/macOS/App/ReVeneraMac.swift"))
        windows = read("windows/App/ReaderWindow.cs")
        menu = {key.lower() for key in re.findall(r"\[Section\.(\w+)\]\s*=", windows)}
        routes = {key.lower() for key in re.findall(r"case Section\.(\w+)", windows)}
        self.assertIn("search.QuerySubmitted", windows)
        required.add("settings")
        self.assertFalse(required - (menu & routes), f"Windows 缺少 {required - (menu & routes)}")

        linux = read("linux/src/navigation.rs")
        catalog = linux.split("pub const MENU:", 1)[1].split("];", 1)[0]
        menu = {key.lower() for key in re.findall(r"Section::(\w+),", catalog)}
        view = read("linux/src/ui.rs")
        routes = {key.lower() for key in re.findall(r"Section::(\w+)\s*(?==>|\|)", view)}
        self.assertFalse(required - (menu & routes), f"Linux 缺少 {required - (menu & routes)}")
        self.assertIn("SearchEntry", view)

    def test_each_entry_has_a_planned_flow(self):
        tasks = set(re.findall(r"\*\*([A-Z]\d+(?:\.\d+)?)(?=\s|\*\*)", read("TODO.md")))
        mapped = set()
        catalog = False
        for line in read("docs/client-coverage.md").splitlines():
            if not line.startswith("|"):
                catalog = False
                continue
            fields = [part.strip() for part in line.strip("|").split("|")]
            if fields[-1] == "源码标识":
                catalog = True
            elif catalog and not fields[0].startswith("-"):
                self.assertEqual(len(fields), 4, line)
                keys = re.findall(r"`([^`]+)`", fields[-1])
                self.assertTrue(keys, line)
                self.assertTrue(fields[0] and fields[2], line)
                for task in fields[1].split("、"):
                    self.assertIn(task.strip(), tasks, line)
                mapped.update(keys)
        actual = set(entries())
        if actual != mapped:
            self.fail(f"请更新 docs/client-coverage.md\n未分配工作项 {sorted(actual - mapped)}"
                      f"\n源码中未找到 {sorted(mapped - actual)}")


if __name__ == "__main__":
    unittest.main()
