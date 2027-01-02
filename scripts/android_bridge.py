"""Every Android build ships the same Rust content, layout, reader, source and media bridge."""
import argparse
from io import BytesIO
from pathlib import Path
import re
import struct
from zipfile import ZipFile


UNIFFI_CLASSES = (
    "Revenera_coreKt", "RuleBookKey", "RuleComic", "RuleChapter",
    "LayoutEntry", "LayoutCandidate", "LayoutRegistry", "LayoutSlots", "LayoutChoices",
    "HomeBook", "HomeSelection", "ModuleAccess", "DailyConfig", "DailyOrigin", "DailyEndpoint", "DailyRequest",
    "RvpManifest", "RvpProvider", "RvpComponent", "RvpGrant", "RvpPin", "RvpPackage", "RvpHost", "RvpException",
    "SourceCatalogRow", "SourceCatalogException", "SourceWrite", "BrowseJump", "BrowseContinuation",
    "MediaRequest", "MediaSprite",
    "ReaderChapter", "ReaderMark", "ReaderTarget", "ReaderSpread",
    "FavoriteLocation", "FollowChange", "DownloadRow", "DownloadOrder",
    "BackupPlan", "BackupException", "BackupCopy", "BackupCopyPlan", "BackupPageRef",
    "NativeBackupPlan", "LegacyPosition", "SyncWriteCondition",
    "DownloadCheckpoint", "ArchiveCheckpoint", "ArchiveLayout", "ArchiveChapter",
)
BRIDGE_CLASSES = {"com.github.gwx90.revenera.core.rustbridge." + name for name in UNIFFI_CLASSES}
BRIDGE_CLASSES.add("com.sun.jna.Native")
# These UniFFI export names survive stripping. A stale library can package
# successfully alongside newer generated bindings yet fail at first launch.
CORE_EXPORTS = ("locate_chapter", "register_layout", "resolve_layout", "layout_choices", "edit_slots",
                "home_local", "home_online", "daily_sources", "daily_requests", "daily_sample", "daily_refresh", "daily_cache_key",
                "rvp_identifier", "rvp_capabilities", "rvp_actions", "rvp_views", "rvp_permissions", "rvp_manifest",
                "rvp_verify", "rvp_candidate", "rvp_permits", "rvp_binding", "home_permits",
                "source_request_error", "source_catalog", "source_newer", "source_install",
                "source_web_allowed", "source_write", "source_relogin",
                "browse_request", "browse_page", "browse_jump",
                "media_request", "media_cache_key", "media_scope_key", "media_retry", "media_sprite",
                "reader_target", "reader_step", "reader_spread", "reader_preferences",
                "favorite_folder", "favorite_edge", "favorite_insertions", "favorite_episode", "favorite_source_id",
                "favorite_picture_key", "favorite_location", "follow_day", "follow_change", "download_order",
                "download_transition", "download_complete", "download_checkpoint", "download_block_size",
                "download_archive_plan", "download_keep_file", "archive_layout",
                "backup_plan", "backup_copy_plan", "backup_pages", "native_backup_plan", "legacy_position",
                "legacy_source", "sync_write_condition", "sync_inventory", "sync_covers")


def check_core(data):
    missing = [name for name in CORE_EXPORTS if b"uniffi_revenera_core_fn_func_" + name.encode() + b"\0" not in data]
    if missing:
        raise ValueError(f"missing native bridge symbols: {missing}")
    # Android owns the QuickJS runtime through its existing JNI host.
    if b"uniffi_revenera_core_fn_constructor_sourcesession_" in data:
        raise ValueError("Android bridge must not include a second source engine")


def has_bridge(names, abi):
    libraries = ("librevenera_core.so", "libjnidispatch.so")
    found = {name for name in names if name.endswith(libraries)}
    return found == {f"lib/{abi}/{lib}" for lib in libraries}


class ApkDex:
    """Track type references and actual class definitions across every DEX in one APK."""

    def __init__(self):
        self.types = set()
        self.defined = set()

    def add(self, data):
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

    def check_bridge(self):
        missing = BRIDGE_CLASSES - self.defined
        if missing:
            raise ValueError(f"missing bridge classes in DEX: {sorted(missing)}")
        fixtures = [name for name in self.defined if name.startswith("com.github.gwx90.revenera.testing.")]
        if fixtures:
            raise ValueError(f"test fixtures in APK: {sorted(fixtures)}")


def check_apk(apk, abi):
    names = apk.namelist()
    if not has_bridge(names, abi):
        raise ValueError(f"unexpected bridge libraries in {apk.filename}")
    check_core(apk.read(f"lib/{abi}/librevenera_core.so"))
    dex = ApkDex()
    for name in names:
        if re.fullmatch(r"classes\d*\.dex", name):
            dex.add(apk.read(name))
    dex.check_bridge()


def check_debug_packages(flavors):
    root = Path(__file__).resolve().parents[1]
    abis = ("arm64-v8a", "x86_64")
    with ZipFile(root / "core/rustbridge/build/outputs/aar/rustbridge-release.aar") as aar:
        with ZipFile(BytesIO(aar.read("classes.jar"))) as classes:
            for name in UNIFFI_CLASSES:
                classes.getinfo(f"com/github/gwx90/revenera/core/rustbridge/{name}.class")
        for abi in abis:
            check_core(aar.read(f"jni/{abi}/librevenera_core.so"))
    for flavor in flavors:
        for abi in abis:
            path = root / f"app/build/outputs/apk/{flavor}/debug/app-{flavor}-{abi}-debug.apk"
            with ZipFile(path) as apk:
                check_apk(apk, abi)
                print(f"{flavor} {abi}: Rust content, layout, reader, source, media and JNA OK")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Verify the Android bridge AAR and debug APKs.")
    parser.add_argument("flavors", nargs="+", choices=("foss", "fcm"))
    args = parser.parse_args()
    check_debug_packages(args.flavors)
