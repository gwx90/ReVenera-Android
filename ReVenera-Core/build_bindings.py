"""Build one locked UniFFI library and generator for both clients."""
import argparse
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parent
TARGET = Path(os.environ.get("REVENERA_CORE_TARGET", ROOT / "target")).resolve()
CARGO_ENV = dict(os.environ, CARGO_TARGET_DIR=str(TARGET))
ANDROID = {"arm64-v8a": "aarch64-linux-android", "x86_64": "x86_64-linux-android"}


def cargo(*args, env=CARGO_ENV):
    subprocess.run(["cargo", *args, "--locked"], check=True, cwd=ROOT, env=env)


def build_android(ndk, api, output):
    host = {"darwin": "darwin-x86_64", "linux": "linux-x86_64", "win32": "windows-x86_64"}[sys.platform]
    tools = ndk / "toolchains/llvm/prebuilt" / host / "bin"
    for abi, target in ANDROID.items():
        linker = tools / f"{target}{api}-clang"
        if os.name == "nt":
            linker = linker.with_suffix(".cmd")
        if not linker.is_file():
            raise SystemExit(f"Missing NDK linker {linker}")
        key = "CARGO_TARGET_" + target.upper().replace("-", "_")
        # The package signature verifier also needs the target C toolchain.
        archiver = tools / ("llvm-ar.exe" if os.name == "nt" else "llvm-ar")
        env = {**CARGO_ENV, key + "_LINKER": str(linker),
               "CC_" + target: str(linker), "AR_" + target: str(archiver),
               key + "_RUSTFLAGS": "-C link-arg=-Wl,-z,max-page-size=16384"}
        cargo("build", "--release", "--no-default-features", "--lib", "--features", "ffi", "--target", target, env=env)
        dest = output / "jni" / abi
        dest.mkdir(parents=True)
        shutil.copy2(TARGET / target / "release/librevenera_core.so", dest)


def generate(output, android, sources=False, shelf=False):
    # Android already has ComicPages. Match the host binding API to the NDK libraries.
    features = ["--no-default-features"] if android else []
    if shelf or sources:
        features.extend(["--features", "shelf" if shelf else "sources"])
    cargo("build", *features, "--lib", "--features", "ffi")
    cargo("build", *features, "--features", "cli", "--bin", "uniffi-bindgen")
    filename = {"Linux": "librevenera_core.so", "Darwin": "librevenera_core.dylib",
                "Windows": "revenera_core.dll"}[platform.system()]
    lib = TARGET / "debug" / filename
    (output / "host").mkdir()
    shutil.copy2(lib, output / "host")
    generator = TARGET / "debug" / ("uniffi-bindgen.exe" if os.name == "nt" else "uniffi-bindgen")
    for language in ("kotlin", "swift"):
        subprocess.run([generator, "generate", "--library", lib, "--language", language,
                        "--no-format", "--metadata-no-deps", "--out-dir", output / language], check=True, cwd=ROOT, env=CARGO_ENV)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=TARGET / "bindings")
    parser.add_argument("--shelf", action="store_true", help="include the source and account manager")
    parser.add_argument("--sources", action="store_true", help="enable the portable QuickJS-NG source host")
    parser.add_argument("--ndk", type=Path)
    parser.add_argument("--api", type=int)
    parser.add_argument("--version")
    args = parser.parse_args()
    metadata = json.loads(subprocess.check_output(
        ["cargo", "metadata", "--no-deps", "--locked", "--format-version", "1"], cwd=ROOT, env=CARGO_ENV))
    version = metadata["packages"][0]["version"]
    if args.version and args.version != version:
        parser.error(f"Android requests core {args.version}, found {version}")
    if args.ndk and (args.sources or args.shelf):
        parser.error("Android already embeds QuickJS-NG. Use core:jsengine on Android.")
    if args.ndk and not args.api:
        parser.error("--ndk requires --api")
    dest = args.output.resolve()
    dest.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=dest) as tmp:
        stage = Path(tmp)
        generate(stage, android=bool(args.ndk), sources=args.sources, shelf=args.shelf)
        if args.ndk:
            build_android(args.ndk.resolve(), args.api, stage)
        # Replace only the files produced by this build, even for a custom output directory.
        for source in stage.rglob("*"):
            if source.is_file():
                target = dest / source.relative_to(stage)
                target.parent.mkdir(parents=True, exist_ok=True)
                source.replace(target)


if __name__ == "__main__":
    main()
