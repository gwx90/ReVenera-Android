#!/usr/bin/env python3
"""Offline release checks. Run in the build worktree with Android SDK command-line tools."""
import argparse
import hashlib
import io
import os
import re
import struct
import subprocess
import tempfile
import zipfile
import zlib
from itertools import product
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = 'com.github.gwx90.revenera'
ABIS = {'arm64-v8a': 183, 'x86_64': 62}
BLOCKED = re.compile(r'com\.google\.(?:firebase|mlkit|android\.(?:gms|play|(?:libraries\.(?:maps\.)?)?places))\b'
                     r'|material[-_]icons[-_]extended')
DRAGON = re.compile(r'LauncherDragon|白龙娘|ic_dragon|ic_alternate|SplashDragon|ic_alt_mark', re.I)


def require(condition, message):
    if not condition:
        raise SystemExit(f'FAIL: {message}')


def sdk_home():
    local = ROOT / 'local.properties'
    if local.exists():
        match = re.search(r'^sdk.dir=(.+)$', local.read_text(), re.M)
        if match:
            return Path(match[1].strip())
    return Path(os.environ.get('ANDROID_HOME') or os.environ['ANDROID_SDK_ROOT'])


SDK = sdk_home()
TOOLS = max((p for p in (SDK / 'build-tools').iterdir() if re.fullmatch(r'\d+\.\d+\.\d+', p.name)),
            key=lambda p: tuple(map(int, p.name.split('.'))))
PROFGEN = SDK / 'cmdline-tools/latest/bin/profgen'


def run(*args):
    return subprocess.check_output(args, text=True)


def native_flags():
    for module in ('jsengine', 'storage'):
        for abi in ABIS:
            base = ROOT / 'core' / module / '.cxx/RelWithDebInfo'
            ninja = max(base.glob(f'*/{abi}/build.ninja'), key=lambda p: p.stat().st_mtime)
            flags = re.findall(r'^  FLAGS = (.*)$', ninja.read_text(), re.M)
            require(flags and all({'-O3', '-flto=thin', '-fvisibility=hidden'} <= set(f.split())
                                  for f in flags), ninja)
            links = re.findall(r'^  LINK_FLAGS = (.*)$', ninja.read_text(), re.M)
            require(links and all('-flto=thin' in f and 'max-page-size=16384' in f for f in links), ninja)
    print('NDK 2 modules x 2 ABIs: -O3 -flto=thin -fvisibility=hidden, 16 KiB')


def check_elf(data, name):
    abi = name.split('/')[1]
    require(data[:6] == b'\x7fELF\x02\x01' and struct.unpack_from('<H', data, 18)[0] == ABIS[abi], name)
    offset, = struct.unpack_from('<Q', data, 32)
    size, count = struct.unpack_from('<HH', data, 54)
    loads = 0
    for i in range(count):
        kind, _, off, address, _, _, _, align = struct.unpack_from('<IIQQQQQQ', data, offset + i * size)
        if kind == 1:
            require(align >= 16384 and (address - off) % 16384 == 0, f'PT_LOAD {name}')
            loads += 1
    require(loads, f'no PT_LOAD in {name}')


def check_bridge(libs, abi, rust):
    names = ('librevenera_core.so', 'libjnidispatch.so')
    found = {path for path in libs if path.endswith(names)}
    expected = {f'lib/{abi}/{name}' for name in names} if rust else set()
    require(found == expected, f'{abi} bridge libraries: expected {expected}, found {found}')


def native_libs(apk, z, flavor, abi, rust):
    run(TOOLS / 'zipalign', '-c', '-P', '16', '4', apk)
    libs = {n for n in z.namelist() if n.endswith('.so')}
    check_bridge(libs, abi, rust)
    require({n.split('/')[1] for n in libs if n.startswith('lib/')} == {abi}, f'{apk.name} ABI')
    for lib in ('librevenera_qjs.so', 'librevenera_7z.so'):
        require(f'lib/{abi}/{lib}' in libs, f'{abi} {lib}')
    require(any(n.startswith(f'lib/{abi}/libcronet.') for n in libs), f'{abi} Cronet')
    # Inspect the pre-strip linker outputs separately from what actually shipped.
    tree = ROOT / 'app/build/intermediates/merged_native_libs' / f'{flavor}Release'
    merged = next(tree.glob('*/out'))
    inputs = {p.relative_to(merged).as_posix() for p in (merged / 'lib' / abi).glob('*.so')}
    require(libs == inputs, 'merged libraries')
    for name in libs:
        require(z.getinfo(name).compress_type == zipfile.ZIP_STORED, f'compressed {name}')
        check_elf((merged / name).read_bytes(), name)
        check_elf(z.read(name), name)
    return len(libs)


def check_scanner(manifest):
    # Stop at the first child/sibling. Never borrow exported=false from another component.
    activities = re.findall(r'E: activity [^\n]*\n((?:[ \t]+A: [^\n]*\n?)+)', manifest)
    scanner = [a for a in activities if f'="{APP}.push.InviteScanActivity"' in a]
    require(len(scanner) == 1 and re.search(r':exported\(\w+\)=false\b', scanner[0])
            and ':screenOrientation(' not in scanner[0], 'private, adaptive invite scanner')
    require('"android.permission.CAMERA"' in manifest and 'CaptureActivity' not in manifest
            and 'com.journeyapps' not in manifest, 'camera permission and removal of legacy scanner')
    features = re.findall(r'E: uses-feature [^\n]*\n((?:[ \t]+A: [^\n]*\n?)+)', manifest)
    for camera in ('android.hardware.camera', 'android.hardware.camera.autofocus'):
        require(any(f'="{camera}"' in f and re.search(r':required\(\w+\)=false\b', f) for f in features),
                f'optional {camera}')


def check_resources(apk, z, flavor, dragon, artwork):
    def xml(name):
        return run(TOOLS / 'aapt2', 'dump', 'xmltree', apk, '--file', name)

    manifest = xml('AndroidManifest.xml')
    res = run(TOOLS / 'aapt2', 'dump', 'resources', apk)
    package = f'{APP}.{flavor}'
    require(f'package="{package}"' in manifest and ':debuggable(' not in manifest, package)
    aliases = set(re.findall(re.escape(package) + r'\.(Launcher\w+)"', manifest))
    expected = {'LauncherWrite', 'LauncherAlternate'} | ({'LauncherDragon'} if dragon else set())
    require(aliases == expected and manifest.count('E: activity-alias ') == len(expected), aliases)
    service = 'DistributorService' if flavor == 'foss' else 'PrivateMessagingService'
    for component in ('icons.LauncherActivity', f'push.{service}', 'MainActivity'):
        require(f'{APP}.{component}"' in manifest, component)
    check_scanner(manifest)
    files = dict(re.findall(r'resource \w+ (\S+)\n\s+\(.*?\) \(file\) (\S+)', res))
    ref = re.search(r':networkSecurityConfig\(\w+\)=@(\w+)', manifest)
    require(ref and f'resource {ref[1]} xml/network_security_config' in res, 'network policy binding')
    network = xml(files['xml/network_security_config'])
    require(re.search(r'E: base-config[^\n]*\n\s*A: cleartextTrafficPermitted=false\b', network)
            and '10.0.2.2' not in network, 'release cleartext policy')
    if dragon:
        for key in ('drawable/ic_dragon_color', 'drawable/ic_dragon_mono', 'mipmap/ic_alternate'):
            data = z.read(files[key])
            artwork.add((len(data), hashlib.sha256(data).digest()))
    else:
        require(not DRAGON.search(manifest + res + '\n'.join(z.namelist())), 'disabled artwork')
        sizes = {size for size, digest in artwork}
        for entry in z.infolist():
            if entry.file_size in sizes:
                require((entry.file_size, hashlib.sha256(z.read(entry)).digest()) not in artwork, entry.filename)


def check_graph(graph):
    require('fossReleaseRuntimeClasspath' in graph and 'FAILED' not in graph and not BLOCKED.search(graph),
            'FOSS runtime graph')
    require('zxing-android-embedded' not in graph and 'com.journeyapps:' not in graph, 'legacy scanner graph')
    versions = re.findall(r'org\.jetbrains\.kotlin:kotlin-stdlib:([\w.-]+)(?: -> ([\w.-]+))?', graph)
    require({b or a for a, b in versions} == {'2.4.21'}, 'kotlin-stdlib')
    # Core and extended icons share the same package. Compare surviving classes to the resolved core AAR.
    version = re.search(r'androidx.compose.material:material-icons-core-android:([\d.]+)', graph)[1]
    cache = Path(os.environ.get('GRADLE_USER_HOME', Path.home() / '.gradle')) / 'caches/modules-2/files-2.1'
    aar = next((cache / 'androidx.compose.material/material-icons-core-android' / version).glob('*/*.aar'))
    with zipfile.ZipFile(aar) as archive, zipfile.ZipFile(io.BytesIO(archive.read('classes.jar'))) as classes:
        return {n[:-6].replace('/', '.') for n in classes.namelist() if n.endswith('.class')}


def dex_types(data):
    _, strings, count, types = struct.unpack_from('<4I', data, 56)
    for i in range(count):
        index, = struct.unpack_from('<I', data, types + 4 * i)
        pos, = struct.unpack_from('<I', data, strings + 4 * index)
        while data[pos] & 128:  # skip the ULEB128 UTF-16 length
            pos += 1
        name = data[pos + 1:data.index(b'\0', pos + 1)].lstrip(b'[')
        if name.startswith(b'L'):
            yield name[1:-1].decode('utf-8', 'replace').replace('/', '.')


def dump_profile(z, apk, dex):
    # AGP emits the P-format profile with matching S metadata. Bind it to these DEX files.
    prof = z.read('assets/dexopt/baseline.prof')
    meta = z.read('assets/dexopt/baseline.profm')
    require(prof[:8] == b'pro\0' + b'010\0' and prof[8] == len(dex), 'profile header')
    require(meta[:8] == b'prm\0' + b'002\0' and int.from_bytes(meta[8:10], 'little') == len(dex),
            'metadata header')
    body = zlib.decompress(prof[17:])
    require(len(zlib.decompress(meta[18:])) == struct.unpack_from('<I', meta, 10)[0], 'profile metadata')
    pos = 0
    for name in dex:
        length, _, _, crc, _ = struct.unpack_from('<HHIII', body, pos)
        pos += 16
        require(body[pos:pos + length].endswith(name.encode()) and crc == z.getinfo(name).CRC, name)
        pos += length
    # Read real post-shrink signatures. R8 can move methods onto another class.
    with tempfile.TemporaryDirectory(dir=ROOT / 'app/build') as tmp:
        binary, text = Path(tmp) / 'baseline.prof', Path(tmp) / 'dump.txt'
        binary.write_bytes(prof)
        run(PROFGEN, 'dumpProfile', '-p', binary, '-a', apk, '-o', text)
        rules = text.read_text().replace('/', '.')
    classes = set(re.findall(r'^L([^;]+);$', rules, re.M))
    hot = set(re.findall(r'^H[SP]*L([^;]+);->([^(]+)\(', rules, re.M))
    return classes, hot


def check_dex(apk, z, mapping, icons, dragon, rust):
    dex = sorted((n for n in z.namelist() if n.endswith('.dex')), key=lambda n: (len(n), n))
    require(dex and all(re.fullmatch(r'classes\d*\.dex', n) for n in dex), 'unexpected DEX layout')
    classes, hot = dump_profile(z, apk, dex)
    types, ids = set(), set()
    for name in dex:
        data = z.read(name)
        types.update(dex_types(data))
        ids.update(re.findall(rb'~~R8\{[^}]*"pg-map-id":"([^"]+)"', data))
        if not dragon:
            for marker in (b'LauncherDragon', '白龙娘'.encode(), b'\x06dragon\0', b'ic_dragon', b'SplashDragon'):
                require(marker not in data, f'disabled icon in {name}')
        if icons is not None:
            require(b'material-icons-extended' not in data, 'extended icons')
    # Match source owners as well as method names. A different load() must not
    # satisfy the cover-loading check after R8 has renamed or moved methods.
    required = {APP + '.' + symbol for symbol in (
        'Hilt_ReVeneraApplication.onCreate', 'ReVeneraAppShellKt.ReVeneraAppShell',
        'ReVeneraAppShellKt.MainTabs', 'core.designsystem.ThemeRevealKt.ThemeReveal',
        'feature.home.ui.HomeRouteKt.HomeRoute', 'core.database.ReVeneraDatabase_Impl.createOpenDelegate',
        'core.datastore.AppSettingsStore.current', 'core.image.ImageDownloader.load',
        'feature.reader.ReaderRouteKt.ReaderRoute', 'feature.reader.NativeReaderCanvasKt.NativeReaderCanvas',
    )} | {'coil3.RealImageLoader.execute'}
    callbacks = {'onSyncMessage', 'onAsyncMessage', 'onNativePromise', 'isClosing'}
    targets, app_classes, found = set(), set(), set()
    originals = set()
    mapping_id = None
    with mapping.open() as lines:
        for line in lines:
            if line.startswith('# pg_map_id: '):
                mapping_id = line.split()[-1].encode()
            if not line.startswith((' ', '#')) and line.endswith(':\n'):
                owner, dest = line[:-2].split(' -> ')
                if dest in types:
                    originals.add(owner)
                if owner.startswith(APP + '.') and dest in classes:
                    app_classes.add(dest)
            elif line.startswith('    ') and '(' in line and ' -> ' in line:
                method = line.partition('(')[0].split()[-1]
                original = method if '.' in method else owner + '.' + method
                if owner == APP + '.core.jsengine.QuickJsRuntime' and method in callbacks:
                    if line.rstrip().endswith(' -> ' + method):
                        callbacks.remove(method)
                if original in required:
                    key = (dest, line.rsplit(' -> ', 1)[1].strip())
                    if key in hot:
                        targets.add(key)
                        found.add(original)
    require(not any(c.startswith(('com.journeyapps.', 'com.google.zxing.client.android.'))
                    for c in types | originals), 'legacy scanner DEX')
    require(ids == {mapping_id} and app_classes, 'unmapped R8 DEX/profile')
    for component in ('ReVeneraApplication', 'MainActivity'):
        key = (APP + '.' + component, 'onCreate')
        require(key in hot, component)
        targets.add(key)
    require(not callbacks, f'missing JNI callbacks: {callbacks}')
    for cls in (APP + '.core.rustbridge.Revenera_coreKt', 'com.sun.jna.Native'):
        require((cls in types) == rust, f'unexpected bridge state for {cls}, rust={rust}')
    for cls in (APP + '.core.jsengine.QuickJsNative', APP + '.core.storage.SevenZipNative',
                'org.chromium.net.impl.NativeCronetProvider',
                'coil3.network.okhttp.internal.OkHttpNetworkFetcherServiceLoaderTarget'):
        require(cls in types, f'missing runtime entry point: {cls}')
    require(required <= found, f'missing hot methods: {required - found}')
    if not dragon:
        require(APP + '.icons.ExtraIconKt' not in originals, 'disabled icon object')
    if icons is not None:
        for cls in types | originals:
            require(not BLOCKED.search(cls), f'forbidden FOSS type {cls}')
            if cls.startswith('androidx.compose.material.icons.'):
                require(cls in icons, f'icon outside core: {cls}')
    print(f'  DEX={len(dex)}, {sum(z.getinfo(d).file_size for d in dex)} bytes, '
          f'profile={len(app_classes)} app classes, {len(targets)} mapped hot entries')


def verify(out, rust=False):
    native_flags()
    expected = {}
    artwork = set()
    total = 0
    signing = set()
    for mode in ('default', 'no-dragon'):
        graph = out / mode / 'foss/runtime.txt'
        icons = check_graph(graph.read_text())
        for flavor, abi in product(('foss', 'fcm'), ABIS):
            folder = out / mode / flavor
            apk, = folder.glob(f'app-{flavor}-{abi}-release*.apk')
            mapping = folder / 'mapping.txt'
            for file in (apk, mapping, graph):
                expected[file.relative_to(out).as_posix()] = hashlib.sha256(file.read_bytes()).hexdigest()
            print(f'{mode}/{flavor}: {apk.name} {apk.stat().st_size} bytes')
            with zipfile.ZipFile(apk) as z:
                require(z.testzip() is None, 'APK CRC')
                if apk.name.endswith('-unsigned.apk'):
                    with apk.open('rb') as src:
                        src.seek(z.start_dir - 16)
                        require(src.read(16) != b'APK Sig Block 42', 'unexpected signing block')
                    require(not any(n.endswith(('.SF', '.RSA', '.DSA', '.EC')) for n in z.namelist()),
                            'unexpected JAR signing')
                    signing.add('unsigned')
                else:
                    signature = run(TOOLS / 'apksigner', 'verify', '--print-certs', apk)
                    signing.add(re.search(r'certificate SHA-256 digest: (\w+)', signature)[1])
                total += native_libs(apk, z, flavor, abi, rust)
                check_resources(apk, z, flavor, mode == 'default', artwork)
                check_dex(apk, z, mapping, icons if flavor == 'foss' else None, mode == 'default', rust)
    require(len(signing) == 1, 'inconsistent signing')
    apks = {out / name for name in expected if name.endswith('.apk')}
    require(set(out.glob('*/*/*.apk')) == apks, 'unexpected release APK')
    sums = (out / 'SHA256SUMS').read_text().splitlines()
    require(sorted(sums) == sorted(f'{v}  {p}' for p, v in expected.items()), 'invalid SHA256SUMS')
    print(f'PASS: {len(apks)} APKs ({signing.pop()}, rust={rust}), {total} packaged + {total} pre-strip ELF64, '
          'ZIP/ELF 16 KiB, FOSS DEX & graphs clean, stdlib 2.4.21, icons, network, profiles and SHA-256')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--rust', action='store_true', help='Require Rust and JNA in every release APK')
    parser.add_argument('out', type=Path, nargs='?')
    args = parser.parse_args()
    default = 'phase5-release-rust' if args.rust else 'phase5-release'
    verify(args.out.resolve() if args.out else ROOT / 'app/build' / default, args.rust)
