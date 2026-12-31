import unittest

from simulator import choose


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
