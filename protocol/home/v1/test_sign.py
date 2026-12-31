from hashlib import sha256
from io import BytesIO
import json
import unittest
from zipfile import ZipFile, ZIP_STORED

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa

from sign import package
from validate import ContractError, ROOT, read_json

FINGERPRINT = "acf97fc81fa364a3ffd5e988cce9ced9730ce8742480891041bccb967e2c9ffd"


class SignedPackageTest(unittest.TestCase):
    def verify(self, content, expected):
        self.assertLessEqual(len(content), 32 * 1024)
        with ZipFile(BytesIO(content)) as archive:
            self.assertEqual(["manifest.json", "publisher.der", "signature.bin"], archive.namelist())
            self.assertTrue(all(item.compress_type == ZIP_STORED for item in archive.infolist()))
            public = archive.read("publisher.der")
            data = archive.read("manifest.json")
            key = serialization.load_der_public_key(public)
            self.assertEqual(3072, key.key_size)
            key.verify(archive.read("signature.bin"), b"ReVenera RVP v1\0" + data, padding.PKCS1v15(), hashes.SHA256())
            self.assertEqual(expected, json.loads(data))
            return sha256(public).hexdigest()

    def test_install_and_update_samples_match_their_published_identity(self):
        weekly = read_json(ROOT / "examples/manifest.json")
        cases = {
            "weekly-ranking-1.2.0": weekly,
            "weekly-ranking-1.3.0": dict(weekly, pluginVersion="1.3.0"),
            "continue-reading-1.0.0": read_json(ROOT / "samples/continue-reading.json"),
        }
        for name, expected in cases.items():
            with self.subTest(name=name):
                data = (ROOT / "signed" / (name + ".rvp")).read_bytes()
                self.assertEqual(FINGERPRINT, self.verify(data, expected))

    def test_signer_only_accepts_the_supported_declarative_profile(self):
        key = rsa.generate_private_key(65537, 3072)
        manifest = read_json(ROOT / "examples/manifest.json")
        self.verify(package(manifest, key), manifest)
        with self.assertRaises(ContractError):
            package(dict(manifest, script="ignored"), key)
        with self.assertRaises(ValueError):
            package(manifest, rsa.generate_private_key(65537, 2048))
        with self.assertRaises(ValueError):
            package(dict(manifest, hostApiVersion=1.0), key)
        with self.assertRaises(ValueError):
            package(dict(manifest, pluginVersion="1.2." + "5" * 96), key)
        with self.assertRaises(ValueError):
            package(dict(manifest, optionalCapabilities=["view.extra" + str(i) for i in range(1100)]), key)
