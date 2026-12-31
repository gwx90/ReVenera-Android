from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from measure_home import cold_time, first_frame_time, measure, package_sizes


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
                   side_effect=[launch, "55", "RUST_ACTIVE", "55", "13", "x86_64"]) as adb:
            report = measure("test", "foss", 1, True)
            self.assertEqual(870, report["medianMs"])
            self.assertEqual(["adb", "-s", "test", "shell", "am", "start", "-W", "-S",
                              "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER",
                              "-n", package + "/.LauncherWrite"], adb.call_args_list[0].args[0])
        for replies in ([launch, "55", "UNAVAILABLE"], [launch, "55", "RUST_ACTIVE", "56"],
                        [launch, "55", "SHADOW_MATCH"]):
            with patch("measure_home.subprocess.check_output", side_effect=replies), self.assertRaises(ValueError):
                measure("test", "foss", 1, True)

    def test_only_completed_cold_launches_for_the_requested_activity_count(self):
        component = "com.github.gwx90.revenera.foss/com.github.gwx90.revenera.MainActivity"
        log = f"Status: ok\nLaunchState: COLD\nActivity: {component}\nTotalTime: 830\nWaitTime: 901\nComplete"
        self.assertEqual(830, cold_time(log, component))
        for invalid in (log.replace("COLD", "WARM"), log.replace("ok", "timeout"),
                        log.replace("foss", "fcm"), log.replace("TotalTime", "AnotherTime")):
            with self.assertRaises(ValueError):
                cold_time(invalid, component)

    def test_size_comparison_rejects_mixed_builds_or_missing_splits(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            for flavor in ("foss", "fcm"):
                for abi in ("arm64-v8a", "x86_64"):
                    apk = root / f"app-{flavor}-{abi}-release-unsigned.apk"
                    with ZipFile(apk, "w") as z:
                        z.writestr(f"lib/{abi}/librevenera_core.so", b"core")
                        z.writestr(f"lib/{abi}/libjnidispatch.so", b"jna")
            self.assertEqual(4, len(package_sizes(root, rust=True)))
            with self.assertRaises(ValueError):
                package_sizes(root, rust=False)
            apk.unlink()
            with self.assertRaises(ValueError):
                package_sizes(root, rust=True)
