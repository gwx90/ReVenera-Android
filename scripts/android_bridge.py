"""Android content rules always use UniFFI. Only the home layout is selectable."""
import argparse
from io import BytesIO
from pathlib import Path
import re
import struct
from zipfile import ZipFile


UNIFFI_CLASSES = ("Revenera_coreKt", "RuleBookKey", "RuleComic", "RuleChapter", "LayoutEntry")
BRIDGE_CLASSES = {"com.github.gwx90.revenera.core.rustbridge." + name for name in UNIFFI_CLASSES}
BRIDGE_CLASSES.add("com.sun.jna.Native")
# Only the Rust layout source set emits this logger tag. Match a complete DEX string
# (ULEB128 length, ASCII text, terminator), even when R8 renames the calling class.
RUST_LAYOUT_TAG = b"\x0eReVeneraLayout\0"


def has_bridge(names, abi):
    libraries = ("librevenera_core.so", "libjnidispatch.so")
    found = {name for name in names if name.endswith(libraries)}
    return found == {f"lib/{abi}/{lib}" for lib in libraries}


class ApkDex:
    """Track type references and actual class definitions across every DEX in one APK."""

    def __init__(self):
        self.types = set()
        self.defined = set()
        self.rust_layout = False

    def add(self, data):
        self.rust_layout |= RUST_LAYOUT_TAG in data
        _, strings, count, types = struct.unpack_from("<4I", data, 56)
        class_count, class_defs = struct.unpack_from("<2I", data, 96)
        local = {struct.unpack_from("<I", data, class_defs + i * 32)[0] for i in range(class_count)}
        for i in range(count):
            index, = struct.unpack_from("<I", data, types + 4 * i)
            pos, = struct.unpack_from("<I", data, strings + 4 * index)
            while data[pos] & 128:  # skip the ULEB128 UTF-16 length
                pos += 1
            name = data[pos + 1:data.index(b"\0", pos + 1)].lstrip(b"[")
            if name.startswith(b"L"):
                cls = name[1:-1].decode("utf-8", "replace").replace("/", ".")
                self.types.add(cls)
                if i in local:
                    self.defined.add(cls)

    def check_bridge(self, rust_layout):
        missing = BRIDGE_CLASSES - self.defined
        if missing:
            raise ValueError(f"missing bridge classes in DEX: {sorted(missing)}")
        if self.rust_layout != rust_layout:
            raise ValueError(f"unexpected home layout, expected rust={rust_layout}")


def check_apk(apk, abi, rust_layout):
    names = apk.namelist()
    if not has_bridge(names, abi):
        raise ValueError(f"unexpected bridge libraries in {apk.filename}")
    dex = ApkDex()
    for name in names:
        if re.fullmatch(r"classes\d*\.dex", name):
            dex.add(apk.read(name))
    dex.check_bridge(rust_layout)


def check_debug_packages(flavors, rust_layout):
    root = Path(__file__).resolve().parents[1]
    abis = ("arm64-v8a", "x86_64")
    with ZipFile(root / "core/rustbridge/build/outputs/aar/rustbridge-release.aar") as aar:
        with ZipFile(BytesIO(aar.read("classes.jar"))) as classes:
            for name in UNIFFI_CLASSES:
                classes.getinfo(f"com/github/gwx90/revenera/core/rustbridge/{name}.class")
        for abi in abis:
            aar.getinfo(f"jni/{abi}/librevenera_core.so")
    for flavor in flavors:
        for abi in abis:
            path = root / f"app/build/outputs/apk/{flavor}/debug/app-{flavor}-{abi}-debug.apk"
            with ZipFile(path) as apk:
                check_apk(apk, abi, rust_layout)
                print(f"{flavor} {abi}: Rust rules + JNA OK, Rust layout={rust_layout}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Verify the Android bridge AAR and debug APKs.")
    parser.add_argument("--rust", action="store_true", help="expect the Rust home layout")
    parser.add_argument("flavors", nargs="+", choices=("foss", "fcm"))
    args = parser.parse_args()
    check_debug_packages(args.flavors, args.rust)
