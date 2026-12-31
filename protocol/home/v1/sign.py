"""Sign one declarative Android .rvp using the publisher's local RSA key."""

import argparse
from getpass import getpass
from hashlib import sha256
from io import BytesIO
import json
from pathlib import Path
from zipfile import ZipFile, ZipInfo

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa

from validate import ACTIONS, PRESENTATION, read_json, validate


def public_key(key):
    return key.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)


def package(manifest, key):
    validate([manifest])
    # JSON Schema considers 1 and 1.0 equal. The signed Android profile requires integer tokens.
    if any(type(manifest[field]) is not int for field in ("manifestVersion", "hostApiVersion")):
        raise ValueError("Use integer manifest and host API versions")
    if not isinstance(key, rsa.RSAPrivateKey) or key.key_size != 3072 or key.public_key().public_numbers().e != 65537:
        raise ValueError("Expected an RSA-3072 key with exponent 65537")
    providers = {p["capability"] for p in manifest["providers"]}
    views = {c["capability"] for c in manifest["components"]}
    if len(manifest["pluginVersion"]) > 96:
        raise ValueError("Version exceeds 96 characters")
    if not providers <= ACTIONS.keys() or not any(
        providers.intersection(PRESENTATION["components"].get(view, {}).get("accepts", [])) for view in views
    ):
        raise ValueError("Expected a supported provider and a compatible component")
    payload = json.dumps(manifest, ensure_ascii=False, separators=(",", ":"), sort_keys=True).encode()
    if len(payload) > 16 * 1024:
        raise ValueError("Manifest exceeds 16 KiB")
    public = public_key(key)
    signature = key.sign(b"ReVenera RVP v1\0" + payload, padding.PKCS1v15(), hashes.SHA256())
    output = BytesIO()
    with ZipFile(output, "w") as archive:
        for name, data in (("manifest.json", payload), ("publisher.der", public), ("signature.bin", signature)):
            entry = ZipInfo(name)
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            archive.writestr(entry, data)
    return output.getvalue()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path)
    parser.add_argument("--key", required=True, type=Path, help="publisher PEM, keep outside the repository")
    parser.add_argument("--out", required=True, type=Path)
    args = parser.parse_args()
    if args.out.suffix != ".rvp" or args.out.exists():
        parser.error("Choose an unused .rvp output path")
    pem = args.key.read_bytes()
    password = getpass("PEM password: ").encode() if b"ENCRYPTED" in pem else None
    private = serialization.load_pem_private_key(pem, password=password)
    data = package(read_json(args.manifest), private)
    with args.out.open("xb") as output:
        output.write(data)
    print("Publisher SHA-256", sha256(public_key(private)).hexdigest())
