import unittest

from simulator import choose, visible_content


class SimulatorTest(unittest.TestCase):
    def setUp(self):
        self.ios = "com.apple.CoreSimulator.SimRuntime.iOS-18-5"
        self.phone = "com.apple.CoreSimulator.SimDeviceType.iPhone-16"
        self.pad = "com.apple.CoreSimulator.SimDeviceType.iPad-Air-11-inch-M2"
        self.inventory = {
            "runtimes": [
                {"identifier": self.ios, "isAvailable": True, "version": "18.5",
                 "supportedDeviceTypes": [{"identifier": self.phone}, {"identifier": self.pad}]},
                {"identifier": self.ios + "-newer", "isAvailable": True, "version": "26.0"},
                {"identifier": self.ios + "-missing", "isAvailable": False, "version": "18.6"},
            ],
            "devices": {self.ios: [
                {"deviceTypeIdentifier": self.phone, "udid": "gone", "isAvailable": False},
                {"deviceTypeIdentifier": self.pad, "udid": "tablet", "isAvailable": True},
                {"deviceTypeIdentifier": self.phone, "udid": "phone", "isAvailable": True},
            ]},
        }

    def test_pick_available_devices_for_the_selected_sdk(self):
        self.assertEqual(choose(self.inventory, "18.5", "iPhone"), ("phone", None))
        self.assertEqual(choose(self.inventory, "18.5", "iPad"), ("tablet", None))

    def test_no_created_devices(self):
        self.inventory["devices"] = {}
        self.assertEqual(choose(self.inventory, "18.5", "iPad"), (self.pad, self.ios))
        self.assertEqual(choose(self.inventory, "18.5", "iPhone"), (self.phone, self.ios))

    def test_no_compatible_runtime(self):
        with self.assertRaisesRegex(ValueError, "iOS"):
            choose(self.inventory, "17.0", "iPhone")

    def test_display_must_leave_the_boot_frame_before_taps(self):
        for background in (0, 255):
            screen = bytearray([background] * 1024)
            self.assertFalse(visible_content(screen))
            screen[15 * 32 + 12:15 * 32 + 20] = bytes([255 - background] * 8)
            screen[19 * 32 + 8:19 * 32 + 24] = bytes([255 - background] * 16)
            self.assertFalse(visible_content(screen))
            screen[3 * 32:3 * 32 + 12] = bytes([128] * 12)
            self.assertTrue(visible_content(screen))
