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

    def test_system_privacy_prompts_and_hidden_notifications(self):
        project = (ROOT / "ReVenera.xcodeproj/project.pbxproj").read_text()
        texts = set()
        for language in ("zh-Hans", "zh-Hant", "en"):
            folder = ROOT / "Shared" / (language + ".lproj")
            entry = (folder / "InfoPlist.strings").read_text().strip()
            key, value = entry.removesuffix(";").split(" = ")
            self.assertEqual(json.loads(key), "NSFaceIDUsageDescription")
            self.assertIn("ReVenera", json.loads(value))
            texts.add(json.loads(value))
            self.assertIn(folder.name + "/InfoPlist.strings", project)
            translations = (folder / "Localizable.strings").read_text()
            for message in ["验证身份以访问 ReVenera 书库", "验证身份以关闭应用锁", "关注的漫画有更新"]:
                self.assertIn('"' + message + '" = ', translations)
        self.assertEqual(len(texts), 3)
