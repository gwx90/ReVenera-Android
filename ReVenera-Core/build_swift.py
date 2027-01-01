"""Build a standalone Swift module and optionally package its iOS device and simulator slices."""
import argparse
import json
from pathlib import Path
import platform
import plistlib
import subprocess
import sys
import tempfile

from build_bindings import CARGO_ENV, ROOT, TARGET, cargo

BINDINGS = TARGET / "bindings"
MODULE = "ReVeneraCore"
LIBRARY = "librevenera_core.a"
IOS = "16.0"
SLICES = {
    "iphoneos": {"arm64": "aarch64-apple-ios"},
    "iphonesimulator": {"arm64": "aarch64-apple-ios-sim", "x86_64": "x86_64-apple-ios"},
}


def run(*args):
    subprocess.run(args, check=True, cwd=ROOT)


def prepare(feature):
    run(sys.executable, "build_bindings.py", *([f"--{feature}"] if feature else []))
    # UniFFI 0.29.5 exposes cross-crate helpers that take a C RustBuffer. Keep those and the
    # Clang module private in the framework build only. The unmodified bindings remain available.
    source = (BINDINGS / "swift/ReVeneraCore.swift").read_text(encoding="utf-8")
    source = source.replace("import ReVeneraCoreFFI", "@_implementationOnly import ReVeneraCoreFFI")
    for kind in ("struct", "func"):
        source = source.replace(f"public {kind} FfiConverterType", f"{kind} FfiConverterType")
    (BINDINGS / "ReVeneraCore.swift").write_text(source, encoding="utf-8")


def compile_module(binary, stem, archive, *, flags=(), install_name=None, sdk=None):
    interface = f"{stem}.swiftinterface"
    link = ["-Xlinker", "-install_name", "-Xlinker", install_name] if install_name else []
    compiler = ["xcrun", "--sdk", sdk, "swiftc"] if sdk else ["swiftc"]
    # Keep the emitted interface and its verification in the same language mode on Xcode 27.
    run(*compiler, *flags, "-swift-version", "5", "-parse-as-library", "-enable-library-evolution",
        "-module-name", MODULE,
        "-emit-library", "-emit-module", "-emit-module-path", f"{stem}.swiftmodule",
        "-emit-module-interface-path", interface,
        "-Xcc", f"-fmodule-map-file={BINDINGS}/swift/ReVeneraCoreFFI.modulemap",
        BINDINGS / "ReVeneraCore.swift", archive, *link, "-o", binary)
    if "ReVeneraCoreFFI" in Path(interface).read_text(encoding="utf-8"):
        raise SystemExit(f"Private Clang module leaked into {interface}")


def verify_host(sources):
    host = BINDINGS / "host"
    darwin = sys.platform == "darwin"
    name = "libReVeneraCore.dylib" if darwin else "libReVeneraCore.so"
    # swiftc may default to the build Mac's version even when Cargo targets macOS 14.
    flags = ("-target", f"{platform.machine()}-apple-macosx14.0") if darwin else ()
    compile_module(host / name, host / MODULE, TARGET / "debug" / LIBRARY,
                   flags=flags,
                   install_name=f"@rpath/{name}" if darwin else None)
    # Compile a real consumer without any C headers, module map or Swift binding sources.
    test = BINDINGS / "verify-swift"
    run("swiftc", "-I", host, "-L", host, "-lReVeneraCore", "-Xlinker", "-rpath", "-Xlinker", host,
        "tests/main.swift", "-o", test)
    run(test, "tests/bindings.json")
    if sources:
        script_test = BINDINGS / "verify-sources"
        run("swiftc", "-I", host, "-L", host, "-lReVeneraCore", "-Xlinker", "-rpath", "-Xlinker", host,
            "tests/sources.swift", "-o", script_test)
        run(script_test, "../protocol/source/v1")


def build_rust(feature):
    features = f"ffi,{feature}" if feature else "ffi"
    for targets in SLICES.values():
        for target in targets.values():
            cargo("rustc", "--lib", "--release", "--features", features, "--target", target,
                  "--crate-type", "staticlib", env={**CARGO_ENV, "IPHONEOS_DEPLOYMENT_TARGET": IOS})
            print(TARGET / target / "release" / LIBRARY, flush=True)


def build_slice(stage, sdk, targets, version):
    simulator = sdk == "iphonesimulator"
    suffix = "-simulator" if simulator else ""
    sdkroot = subprocess.check_output(["xcrun", "--sdk", sdk, "--show-sdk-path"], text=True).strip()
    framework = stage / sdk / f"{MODULE}.framework"
    modules = framework / "Modules" / f"{MODULE}.swiftmodule"
    modules.mkdir(parents=True)
    with (framework / "Info.plist").open("wb") as fp:
        plistlib.dump({
            "CFBundleIdentifier": "com.github.gwx90.revenera.core",
            "CFBundleName": MODULE, "CFBundleExecutable": MODULE, "CFBundlePackageType": "FMWK",
            "CFBundleInfoDictionaryVersion": "6.0", "CFBundleShortVersionString": version,
            "CFBundleVersion": "1", "MinimumOSVersion": IOS, "DTPlatformName": sdk,
            "CFBundleSupportedPlatforms": ["iPhoneSimulator" if simulator else "iPhoneOS"],
        }, fp)

    binaries = []
    for arch, target in targets.items():
        binary = stage / target
        compile_module(binary, modules / f"{arch}-apple-ios{suffix}", TARGET / target / "release" / LIBRARY,
                       sdk=sdk, flags=["-O", "-sdk", sdkroot, "-target", f"{arch}-apple-ios{IOS}{suffix}"],
                       install_name=f"@rpath/{MODULE}.framework/{MODULE}")
        binaries.append(binary)
    # Arm64 device code and arm64 simulator code must never share a fat binary.
    run("xcrun", "lipo", "-create", *binaries, "-output", framework / MODULE)
    for arch in targets:
        run("xcrun", "--sdk", sdk, "swiftc", "-sdk", sdkroot, "-target", f"{arch}-apple-ios{IOS}{suffix}", "-F", framework.parent,
            "-framework", MODULE, "tests/main.swift", "-o", stage / f"probe-{sdk}-{arch}")
    return framework


def build_apple():
    metadata = subprocess.check_output(["cargo", "metadata", "--locked", "--no-deps", "--format-version", "1"],
                                       cwd=ROOT, env=CARGO_ENV)
    version = json.loads(metadata)["packages"][0]["version"]
    output = TARGET / "apple" / f"{MODULE}.xcframework"
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as tmp:
        stage = Path(tmp)
        args = []
        for sdk, targets in SLICES.items():
            args.extend(["-framework", build_slice(stage, sdk, targets, version)])
        run("xcodebuild", "-create-xcframework", *args, "-output", stage / output.name)
        if output.exists():
            output.rename(stage / "previous.xcframework")
        (stage / output.name).rename(output)
    print(output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--shelf", action="store_true", help="include the source and account manager")
    parser.add_argument("--sources", action="store_true", help="opt into the source host for testing")
    parser.add_argument("--apple", action="store_true", help="also build the iOS XCFramework with Xcode")
    parser.add_argument("--rust-only", action="store_true", help="build only the three iOS Rust archives")
    args = parser.parse_args()
    feature = "shelf" if args.shelf else "sources" if args.sources else None
    if args.rust_only:
        build_rust(feature)
        sys.exit(0)
    if args.apple and sys.platform != "darwin":
        parser.error("iOS packaging requires macOS and Xcode. Use --rust-only to check the Rust archives.")
    prepare(feature)
    verify_host(feature)
    if args.apple:
        build_rust(feature)
        build_apple()
