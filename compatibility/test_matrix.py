"""B5 repository checks. No device, network, user data or publisher private key is needed."""

import hashlib
import json
import re
import socket
import sys
import tomllib
import unittest
from pathlib import Path
from unittest.mock import patch
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
HOME = ROOT / "protocol/home/v1"
sys.path.insert(0, str(HOME))
import acceptance
from validate import ContractError, read_json, validate

MATRIX = read_json(ROOT / "compatibility/matrix.json")
CLIENTS = MATRIX["clients"]
PROTOCOLS = MATRIX["protocols"]


def toml(name):
    return tomllib.loads((ROOT / name).read_text(encoding="utf-8"))


VERSIONS = toml("gradle/libs.versions.toml")["versions"]


class Compatibility(unittest.TestCase):
    def check_values(self, path, pattern, expected):
        # All configurations must match, not just the first Debug entry in an Xcode project.
        matches = re.findall(pattern, (ROOT / path).read_text(encoding="utf-8"), re.MULTILINE)
        self.assertEqual({str(expected)}, set(matches), f"{path}: {pattern}")

    def test_core_and_bindings(self):
        core = MATRIX["core"]
        version = core["version"]
        crate = toml("ReVenera-Core/Cargo.toml")
        self.assertEqual(version, crate["package"]["version"])
        self.assertEqual(version, VERSIONS["reveneraCore"])
        self.assertEqual("=" + core["uniffi"], crate["dependencies"]["uniffi"]["version"])
        self.check_values("ReVenera-Core/src/lib.rs", r"^const LAYOUT_VERSION: i32 = (\d+);", core["layoutInput"])
        self.check_values("core/model/src/main/kotlin/com/github/gwx90/revenera/core/model/HomeLayoutConfig.kt",
                          r"const val SCHEMA_VERSION = (\d+)", core["layoutInput"])
        for directory in ("ReVenera-Core", "linux", "windows/native"):
            with self.subTest(directory=directory):
                locked = toml(f"{directory}/Cargo.lock")["package"]
                self.assertEqual([version], [p["version"] for p in locked if p["name"] == "revenera-core"])
                if directory == "ReVenera-Core":
                    self.assertEqual([core["uniffi"]], [p["version"] for p in locked if p["name"] == "uniffi"])
                else:
                    dep = toml(f"{directory}/Cargo.toml")["dependencies"]["revenera-core"]
                    self.assertEqual(ROOT / "ReVenera-Core", (ROOT / directory / dep["path"]).resolve())

    def test_native_versions_and_deployment_targets(self):
        self.assertEqual({"android", "iOS", "iPadOS", "macOS", "windows", "linux"}, CLIENTS.keys())
        android = CLIENTS["android"]
        app = "app/build.gradle.kts"
        self.check_values(app, r'versionName\s*=\s*"([^"]+)"', android["version"])
        self.check_values(app, r"versionCode\s*=\s*(\d+)", android["build"])
        self.assertEqual(str(android["minApi"]), VERSIONS["minSdk"])
        gradle = (ROOT / app).read_text(encoding="utf-8")
        for field, pattern in (("editions", r"for \(edition in listOf\(([^)]+)\)"),
                               ("abis", r"\binclude\(([^)]+)\)")):
            values = re.search(pattern, gradle)
            self.assertIsNotNone(values, f"{field} not defined in {app}")
            self.assertEqual(android[field], re.findall(r'"([^"]+)"', values[1]))
        ios = "apple/ReVenera.xcodeproj/project.pbxproj"
        self.check_values(ios, r'TARGETED_DEVICE_FAMILY = "([\d,]+)"', "1,2")
        self.assertEqual(CLIENTS["iOS"], CLIENTS["iPadOS"])
        self.assertEqual(CLIENTS["iOS"]["releaseTestSigning"], "unsigned")
        self.check_values("apple/test-ios.sh", r'CODE_SIGNING_ALLOWED=(\w+)', "NO")
        self.assertEqual(CLIENTS["macOS"]["releaseTestSigning"], "ad-hoc")
        self.check_values("apple/macOS/ReVeneraMac.xcconfig", r"^CODE_SIGN_IDENTITY = (.+)", "-")
        for platform, path, target in (("iOS", ios, "IPHONEOS"),
                                       ("macOS", "apple/macOS/ReVeneraMac.xcconfig", "MACOSX")):
            self.check_values(path, r'MARKETING_VERSION = "?([\d.]+)', CLIENTS[platform]["version"])
            self.check_values(path, r"CURRENT_PROJECT_VERSION = (\d+)", CLIENTS[platform]["build"])
            self.check_values(path, target + r"_DEPLOYMENT_TARGET = ([\d.]+)", CLIENTS[platform]["minOS"])
        windows = CLIENTS["windows"]
        self.check_values("windows/installer.iss", r'#define AppVersion "([\d.]+)"', windows["version"])
        self.check_values("windows/installer.iss", r"^MinVersion=([\d.]+)", windows["minOS"])
        project = "windows/App/ReVenera.csproj"
        self.check_values(project, r"<TargetPlatformMinVersion>([\d.]+)<", windows["minOS"] + ".0")
        self.check_values(project, r"<Platforms>([^<]+)<", ";".join(windows["platforms"]))
        self.check_values(project, r"<WindowsPackageType>(\w+)<", windows["packageType"])
        linux = toml("linux/Cargo.toml")
        version = linux["package"]["version"]
        self.assertEqual(CLIENTS["linux"]["version"], version)
        deb = CLIENTS["linux"]["debVersion"]
        self.assertTrue(deb.startswith(version))
        self.check_values("linux/package.sh", r"^Version: \$version(.*)", deb[len(version):])
        self.check_values("linux/package.sh", r"^Architecture: (\w+)", CLIENTS["linux"]["debArchitecture"])
        for name, field in (("gtk", "gtk"), ("adw", "adwaita")):
            feature = "v" + CLIENTS["linux"][field].replace(".", "_")
            self.assertIn(feature, linux["dependencies"][name]["features"])
        self.check_values("linux/package.sh", r"libadwaita-1-0 \(>= ([\d.]+)\)", CLIENTS["linux"]["adwaita"])
        self.check_values("linux/package.sh", r"libgtk-4-1 \(>= ([\d.]+)\)", CLIENTS["linux"]["gtk"])

    def test_module_distribution_scope(self):
        self.assertEqual(MATRIX["matrixVersion"], 1)
        for platform, client in CLIENTS.items():
            self.assertIs(client["signedModules"], platform == "android")
        sdk = MATRIX["moduleSdk"]
        self.assertEqual(sdk["status"], "unreleased")
        self.assertIsNone(sdk["version"])
        self.assertEqual(set(sdk["tools"]), {"validate.py", "sign.py", "acceptance.py"})
        for tool in sdk["tools"]:
            self.assertTrue((HOME / tool).is_file())

    def test_contract_versions(self):
        home = PROTOCOLS["home"]
        manifest = read_json(HOME / "manifest.schema.json")["properties"]
        layout = read_json(HOME / "layout.schema.json")["properties"]
        self.assertEqual(manifest["manifestVersion"]["const"], home["manifest"])
        self.assertEqual(manifest["hostApiVersion"]["const"], home["hostApi"])
        self.assertEqual(layout["layoutVersion"]["const"], home["layout"])
        self.assertEqual(acceptance.VERSION, home["suite"])
        for field, key in (("manifest_version", "manifest"), ("host_api_version", "hostApi")):
            self.check_values("ReVenera-Core/src/package.rs", rf"doc\.{field} != (\d+)", home[key])
        self.check_values("ReVenera-Core/src/package/archive.rs", r"ReVenera RVP v(\d+)", home["rvp"])
        self.check_values(HOME / "sign.py", r"ReVenera RVP v(\d+)", home["rvp"])
        engine = ROOT / "core/jsengine/src/main/cpp/third_party/quickjs-ng"
        self.check_values("ReVenera-Core/build.rs", r'let qjs = "([^"]+)";', "../" + engine.relative_to(ROOT).as_posix())
        self.check_values(engine.parents[1] / "CMakeLists.txt", r'set\(QJS "[^"]+\}/([^"]+)"\)', "third_party/quickjs-ng")
        self.check_values(engine / "QUICKJS-NG-VERSION.txt", r"^Version: v([\d.]+)", MATRIX["quickJsNg"])
        for name, number in zip(("MAJOR", "MINOR", "PATCH"), MATRIX["quickJsNg"].split("."), strict=True):
            self.check_values(engine / "quickjs.h", rf"^#define QJS_VERSION_{name} (\d+)", number)
        parser = "core/jsengine/src/main/kotlin/com/github/gwx90/revenera/core/jsengine/ComicSourceParser.kt"
        self.check_values(parser, r'const val DEFAULT_APP_VERSION\s*=\s*"([^"]+)"', MATRIX["sourceAppVersion"])
        self.check_values("ReVenera-Core/src/source_host.rs", r'const APP_VERSION: &str = "([^"]+)"', MATRIX["sourceAppVersion"])
        self.check_values("ReVenera-Core/src/sources/native.rs",
                          r"globalThis\.appVersion\s*=\s*'([^']+)'", MATRIX["sourceAppVersion"])
        for suite, rust_test, module in (("rules", "rules", "model"), ("source", "sources", "jsengine")):
            with self.subTest(suite=suite):
                version = PROTOCOLS[suite]
                self.check_values(f"ReVenera-Core/tests/{rust_test}.rs",
                                  rf'protocol/{suite}/v(\d+)/cases\.json', version)
                self.check_values(f"core/{module}/build.gradle.kts", rf'protocol/{suite}/v(\d+)', version)
                cases = read_json(ROOT / f"protocol/{suite}/v{version}/cases.json")
                self.assertIs(type(cases["version"]), int)
                self.assertEqual(cases["version"], version)

    def test_portable_library_interoperability(self):
        version = PROTOCOLS["library"]
        upgrade = MATRIX["libraryUpgrade"]
        sample = ROOT / f"protocol/library/v{version}/reading.json"
        data = read_json(sample)
        self.assertEqual((data["format"], data["version"]), (upgrade["format"], version))
        self.assertLess(sample.stat().st_size, upgrade["maxBytes"])
        self.assertEqual(upgrade["maxBytes"], 16 << 20)
        self.assertRegex(upgrade["baseline"], r"^[0-9a-f]{40}$")
        self.check_values("core/storage/build.gradle.kts", r'protocol/library/v(\d+)/reading\.json', version)
        self.check_values("ReVenera-Core/src/backup.rs",
                          r'const FORMAT: &str = "([^"]+)"', data["format"])
        book = data["host"]["local"][0]
        archive = ROOT / "protocol/reading" / book["id"]
        self.assertEqual(hashlib.sha256(archive.read_bytes()).hexdigest(), book["digest"])
        self.assertEqual((book["group"], book["chapter"], book["page"], book["total"]), ("卷二", "第10话", 4, 4))
        with ZipFile(archive) as pages:
            self.assertEqual(book["pageKey"], "卷二/第10话/10.png")
            self.assertTrue(pages.read(book["pageKey"]).startswith(b"\x89PNG"))
        saved = data["host"]["online"][0]
        plan = data["downloads"][0]
        for kind, first in (("book", "key"), ("chapter", "group")):
            entry = plan[kind]
            a, b = entry[first].encode(), entry["id"].encode()
            self.assertEqual(saved[kind], hashlib.sha256(str(len(a)).encode() + b":" + a + b).hexdigest())
        self.assertEqual(saved["page"], 2)
        # The relay exercises equal chapter IDs in different volumes. Keep
        # the public fixture verifiable without requiring a host runtime.
        multi = read_json(sample.with_name("multi-chapter.json"))
        self.assertEqual((multi["format"], multi["version"]), (upgrade["format"], version))
        self.check_values("core/storage/build.gradle.kts", r'protocol/library/v(\d+)/multi-chapter\.json', version)
        upper = "上卷".encode()
        digest = hashlib.sha256(str(len(upper)).encode() + b":" + upper + plan["chapter"]["id"].encode())
        self.assertEqual(multi["host"]["online"], [saved, dict(saved, chapter=digest.hexdigest(), page=1)])
        self.assertEqual(data["favorites"][0]["book"], plan["book"])
        self.assertEqual(set(data["host"]["preferences"]), {"theme", "mode", "start"})

    def test_android_storage_ownership(self):
        upgrade = MATRIX["libraryUpgrade"]
        version = upgrade["roomVersion"]
        root = "core/database/src/main/kotlin/com/github/gwx90/revenera/core/database"
        self.check_values(f"{root}/ReVeneraDatabase.kt", r"const val VERSION: Int = (\d+)", version)
        db = read_json(next((ROOT / "core/database/schemas").glob(f"*/{version}.json")))["database"]
        self.assertEqual((db["version"], db["identityHash"]), (version, upgrade["roomIdentity"]))
        tables = {row["tableName"]: {col["columnName"] for col in row["fields"]} for row in db["entities"]}
        position = {"ep", "chapter_group", "group_name", "page", "eid", "max_page"}
        self.assertTrue(position | {"read_episodes"} <= tables["history"])
        self.assertTrue(position <= tables["chapter_progress"])
        chapters = next(row for row in db["entities"] if row["tableName"] == "chapter_progress")
        self.assertEqual(chapters["primaryKey"]["columnNames"], ["comic_id", "source_key", "chapter_key"])
        self.assertTrue(any(fk["table"] == "history" and fk["onDelete"] == "CASCADE"
                            and fk["columns"] == fk["referencedColumns"] == ["comic_id", "source_key"]
                            for fk in chapters["foreignKeys"]))
        self.assertTrue({"status", "requested_chapters_json"} <= tables["download_tasks"])

    def test_weekly_archives_on_full_and_reduced_host(self):
        # Capability negotiation only. Android's real package verifier checks the signatures.
        upgrade = MATRIX["androidUpgrade"]
        self.assertRegex(upgrade["baseline"], r"^[0-9a-f]{40}$")
        old, new = upgrade["versions"]
        self.assertLess(tuple(map(int, old.split("."))), tuple(map(int, new.split("."))))
        layout = read_json(HOME / "examples/layout.json")
        limited = {"data.source-ranking", "view.ranked-list"}
        for version in (old, new):
            with self.subTest(version=version):
                with ZipFile(HOME / f"signed/weekly-ranking-{version}.rvp") as package:
                    manifest = json.loads(package.read("manifest.json"))
                self.assertEqual(manifest["pluginId"], upgrade["pluginId"])
                self.assertEqual(manifest["pluginVersion"], version)
                current = validate([manifest], layout)
                self.assertEqual(current["local.weekly_b"], ("data.source-ranking", "view.comic-grid"))
                reduced = validate([manifest], layout, supported=limited)
                self.assertEqual(reduced["local.weekly_b"], ("data.source-ranking", None))
                self.assertEqual(reduced["local.weekly_a"], current["local.weekly_a"])
                with self.assertRaises(ContractError):
                    validate([manifest], layout, supported={"view.ranked-list"})
                with self.assertRaises(ContractError):
                    validate([dict(manifest, hostApiVersion=manifest["hostApiVersion"] + 1)], layout)

    def test_offline_reference_host(self):
        # No remote catalog or data source may be required to replay the pinned packages.
        with patch.object(socket.socket, "connect", side_effect=AssertionError("outbound connection")), \
                patch.object(socket, "getaddrinfo", side_effect=AssertionError("DNS lookup")):
            cases = acceptance.verify()["cases"]
        self.assertTrue({"future-layout", "future-manifest", "unknown-view", "denied", "same-id"} <= cases.keys())


if __name__ == "__main__":
    unittest.main()
