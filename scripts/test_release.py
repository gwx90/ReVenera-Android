"""Negative checks for both Android release paths. Requires the Android SDK."""
from pathlib import Path
import runpy
import struct
import unittest

release = runpy.run_path(str(Path(__file__).with_name("verify-release.py")))


class ReleaseTest(unittest.TestCase):
    def test_rust_requires_both_libraries_for_the_selected_abi_and_rollback_requires_neither(self):
        check = release["check_bridge"]
        for abi in release["ABIS"]:
            core = f"lib/{abi}/librevenera_core.so"
            jna = f"lib/{abi}/libjnidispatch.so"
            check({core, jna}, abi, True)
            check({"lib/unrelated.so"}, abi, False)
            for libs in (set(), {core}, {jna}, {core, "lib/other/libjnidispatch.so"}):
                with self.subTest(abi=abi, libs=libs), self.assertRaises(SystemExit):
                    check(libs, abi, True)
            for libs in ({core}, {jna}, {core, jna}):
                with self.assertRaises(SystemExit):
                    check(libs, abi, False)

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
