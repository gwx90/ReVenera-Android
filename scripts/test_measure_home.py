from pathlib import Path
import struct
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from android_bridge import BRIDGE_CLASSES, CORE_EXPORTS
from measure_home import cold_time, compare, first_frame_time, measure, package_sizes


def dex_table(names, define=True):
    """Small DEX string, type and class tables. All names in this fixture fit one length byte."""
    count = len(names)
    strings, types, classes = 112, 112 + count * 4, 112 + count * 8
    data = bytearray(classes + count * 32)
    struct.pack_into("<4I", data, 56, count, strings, count, types)
    struct.pack_into("<2I", data, 96, count if define else 0, classes)
    for i, cls in enumerate(sorted(names)):
        struct.pack_into("<I", data, strings + i * 4, len(data))
        struct.pack_into("<I", data, types + i * 4, i)
        struct.pack_into("<I", data, classes + i * 32, i)
        name = b"L" + cls.replace(".", "/").encode() + b";"
        data.extend(bytes([len(name)]) + name + b"\0")
    return data


def write_split(apk, abi, jna=True, define=True, exports=CORE_EXPORTS):
    with ZipFile(apk, "w") as z:
        symbols = b"".join(b"uniffi_revenera_core_fn_func_" + name.encode() + b"\0" for name in exports)
        z.writestr(f"lib/{abi}/librevenera_core.so", symbols)
        if jna:
            z.writestr(f"lib/{abi}/libjnidispatch.so", b"jna")
        native = {"com.sun.jna.Native"}
        z.writestr("classes.dex", dex_table(BRIDGE_CLASSES - native))
        z.writestr("classes2.dex", dex_table(native, define))


class MeasurementTest(unittest.TestCase):
    def test_first_frame_requires_a_fresh_activity_process_and_the_original_frame(self):
        package = "com.github.gwx90.revenera.foss"
        component = package + "/com.github.gwx90.revenera.MainActivity"
        event = (f"  23.400  66  67 I am_proc_start: [0,55,1099,{package},next-top-activity,"
                 f"{{{package}/{package}.LauncherWrite}}]")
        frames = (f"Window: {component}\nTotal frames rendered: 2\n---PROFILEDATA---\n"
                  "Flags,FrameCompleted,\n1,24512000000,\n0,24613000000,\n---PROFILEDATA---\n")
        self.assertEqual(1112, first_frame_time(event, frames, component, "55", 23.2))
        self.assertIsNone(first_frame_time(event, "", component, "55", 23.2))
        # gfxinfo can list the frame under construction before its completed count advances.
        partial = frames.replace("rendered: 2", "rendered: 1").replace("24613000000", "0")
        self.assertIsNone(first_frame_time(event, partial, component, "55", 23.2))
        self.assertIsNone(first_frame_time(event, frames.replace("24512000000", "0"), component, "55", 23.2))
        for events, stats in ((event.replace(",55,", ",555,"), frames), (event.replace("23.400", "22.4"), frames),
                              (event.replace("next-top-activity", "broadcast"), frames),
                              (event, frames.replace("rendered: 2", "rendered: 200")),
                              (event, frames.replace("24512000000", "19000000000"))):
            with self.assertRaises(ValueError):
                first_frame_time(events, stats, component, "55", 23.2)

    def test_launch_through_default_icon_and_check_main_activity_and_process(self):
        package = "com.github.gwx90.revenera.foss"
        component = package + "/com.github.gwx90.revenera.MainActivity"
        launch = f"Status: ok\nLaunchState: COLD\nActivity: {component}\nTotalTime: 870\nComplete"
        with patch("measure_home.subprocess.check_output",
                   side_effect=[launch, "55", "55", "13", "x86_64"]) as adb:
            report = measure("test", "foss", 1)
            self.assertEqual(870, report["medianMs"])
            self.assertEqual(["adb", "-s", "test", "shell", "am", "start", "-W", "-S",
                              "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER",
                              "-n", package + "/.LauncherWrite"], adb.call_args_list[0].args[0])
        for replies in ([launch, ""], [launch, "55", "56"]):
            with patch("measure_home.subprocess.check_output", side_effect=replies), self.assertRaises(ValueError):
                measure("test", "foss", 1)

    def test_only_completed_cold_launches_for_the_requested_activity_count(self):
        component = "com.github.gwx90.revenera.foss/com.github.gwx90.revenera.MainActivity"
        log = f"Status: ok\nLaunchState: COLD\nActivity: {component}\nTotalTime: 830\nWaitTime: 901\nComplete"
        self.assertEqual(830, cold_time(log, component))
        for invalid in (log.replace("COLD", "WARM"), log.replace("ok", "timeout"),
                        log.replace("foss", "fcm"), log.replace("TotalTime", "AnotherTime")):
            with self.assertRaises(ValueError):
                cold_time(invalid, component)

    def test_size_comparison_checks_every_split_and_rejects_stale_native_exports(self):
        with tempfile.TemporaryDirectory() as folder:
            before, after = Path(folder) / "before", Path(folder) / "after"
            for root in (before, after):
                root.mkdir()
                for flavor in ("foss", "fcm"):
                    for abi in ("arm64-v8a", "x86_64"):
                        apk = root / f"app-{flavor}-{abi}-release-unsigned.apk"
                        write_split(apk, abi)
            self.assertEqual(4, len(compare(before, after)))
            for root in (before, after):
                apk = root / "app-fcm-x86_64-release-unsigned.apk"
                for missing in ("edit_slots", "daily_refresh", "home_permits", "rvp_verify",
                                "source_write", "source_install", "browse_page", "media_scope_key",
                                "favorite_location", "follow_change", "download_archive_plan", "archive_layout"):
                    write_split(apk, "x86_64", exports=[key for key in CORE_EXPORTS if key != missing])
                    with self.assertRaisesRegex(ValueError, missing):
                        package_sizes(root)
                write_split(apk, "x86_64", define=False)
                with self.assertRaisesRegex(ValueError, "com.sun.jna.Native"):
                    package_sizes(root)
                write_split(apk, "x86_64", jna=False)
                with self.assertRaisesRegex(ValueError, "bridge libraries"):
                    package_sizes(root)
                apk.unlink()
                with self.assertRaisesRegex(ValueError, "expected one split"):
                    package_sizes(root)
