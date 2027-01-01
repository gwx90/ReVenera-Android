"""Negative checks for both Android release paths. Requires the Android SDK."""
from pathlib import Path
import runpy
import struct
import unittest

release = runpy.run_path(str(Path(__file__).with_name("verify-release.py")))


class ReleaseTest(unittest.TestCase):
    def test_every_apk_requires_both_libraries_for_the_selected_abi(self):
        has_bridge = release["has_bridge"]
        for abi in release["ABIS"]:
            core = f"lib/{abi}/librevenera_core.so"
            jna = f"lib/{abi}/libjnidispatch.so"
            wrong = "lib/other/libjnidispatch.so"
            self.assertTrue(has_bridge({core, jna, f"lib/{abi}/unrelated.so"}, abi))
            for libs in (set(), {core}, {jna}, {core, wrong}, {core, jna, wrong}):
                with self.subTest(abi=abi, libs=libs):
                    self.assertFalse(has_bridge(libs, abi))

    def test_both_layouts_require_the_unobfuscated_uniffi_and_jna_classes(self):
        dex = release["ApkDex"]()
        types = {release["APP"] + ".core.rustbridge." + name for name in
                 ("Revenera_coreKt", "RuleBookKey", "RuleComic", "RuleChapter", "LayoutEntry")}
        types.add("com.sun.jna.Native")
        for rust_layout in (False, True):
            dex.rust_layout = rust_layout
            dex.defined = types
            dex.check_bridge(rust_layout)
            with self.assertRaisesRegex(ValueError, "home layout"):
                dex.check_bridge(not rust_layout)
            for missing in types:
                dex.defined = types - {missing}
                with self.subTest(layout=rust_layout, missing=missing), self.assertRaisesRegex(ValueError, missing):
                    dex.check_bridge(rust_layout)

    def test_misaligned_load_segment_and_wrong_machine_fail(self):
        for abi, machine in release["ABIS"].items():
            name = f"lib/{abi}/librevenera_core.so"
            header = bytearray(120)
            header[:6] = b"\x7fELF\x02\x01"
            struct.pack_into("<Q", header, 32, 64)
            struct.pack_into("<HH", header, 54, 56, 1)
            for arch, offset, alignment in ((machine, 0, 4096), (machine, 4096, 16384), (0, 0, 16384),
                                            (machine, 0, 16384)):
                struct.pack_into("<H", header, 18, arch)
                struct.pack_into("<IIQQQQQQ", header, 64, 1, 0, offset, 0, 0, 0, 0, alignment)
                if (arch, offset, alignment) == (machine, 0, 16384):
                    release["check_elf"](header, name)
                else:
                    with self.assertRaises(SystemExit):
                        release["check_elf"](header, name)
