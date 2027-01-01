import json
import re
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]


class LocaleTest(unittest.TestCase):
    def test_static_strings_are_available_in_each_language_and_target(self):
        strings = {}
        for language in ("zh-Hans", "zh-Hant", "en"):
            file = ROOT / "Shared" / (language + ".lproj") / "Localizable.strings"
            translations = {}
            for line in file.read_text().splitlines():
                left, right = line.removesuffix(";").split(" = ")
                key, text = json.loads(left), json.loads(right)
                self.assertNotIn(key, translations)
                self.assertTrue(text)
                self.assertEqual(re.findall(r"%(?:lld|@)", key), re.findall(r"%(?:lld|@)", text))
                translations[key] = text
            strings[language] = translations
            for project in ("ReVenera.xcodeproj", "macOS/ReVeneraMac.xcodeproj"):
                self.assertIn(language + ".lproj/Localizable.strings",
                              (ROOT / project / "project.pbxproj").read_text())
        self.assertEqual(strings["zh-Hans"].keys(), strings["en"].keys())
        self.assertEqual(strings["zh-Hans"].keys(), strings["zh-Hant"].keys())
        for key in ["发现与外观", "启动页", "隐私与安全", "网络与存储", "备份与同步", "书库已锁定", "阅读方向"]:
            self.assertNotEqual(strings["en"][key], key)
            self.assertEqual(strings["zh-Hans"][key], key)
