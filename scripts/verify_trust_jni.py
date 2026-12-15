#!/usr/bin/env python3
"""Verify all four installed JNI bridges before assembling the Android flavors."""
import hashlib
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / 'app/src/main/java/io/github/dimasm61/zigether/SeNative.java'
PREFIX = 'Java_io_github_dimasm61_zigether_SeNative_'
CHECKED = 'softether_configure_strict_trust'


def require(ok, message):
    if not ok:
        sys.exit(message)


def symbols(path):
    rows = subprocess.check_output(['readelf', '--dyn-syms', '--wide', path], text=True)
    return {f[7]: (f[4], f[6]) for line in rows.splitlines()
            if len(f := line.split()) >= 8 and f[0].rstrip(':').isdigit()}


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


tag = (ROOT / 'ENGINE_VERSION').read_text().strip()
lock = {name: digest for digest, name in re.findall(r'^([0-9a-f]{64})\s+(\S+)$',
        (ROOT / f'engine-assets/{tag}.sha256').read_text(), re.M)}
natives = {PREFIX + name for name in re.findall(r'\bnative\s+[\w\[\]]+\s+(\w+)\s*\(', JAVA.read_text())}
require(PREFIX + 'configureStrictTrust' in natives, 'missing checked Java native')
for flavor, abi, api, machine in [('legacy', 'armeabi-v7a', 17, 40), ('modern', 'armeabi-v7a', 21, 40),
                                 ('modern', 'arm64-v8a', 21, 183), ('modern', 'x86_64', 21, 62)]:
    base = ROOT / f'app/src/{flavor}/jniLibs/{abi}'
    engine, bridge = base / 'libsoftether.so', base / 'libsejni.so'
    require(sha(engine) == lock.get(f'libsoftether-{abi}-api{api}.so'), f'unpinned {engine}')
    header = bridge.read_bytes()[:20]
    require(header[:4] == b'\x7fELF' and header[4] == (1 if machine == 40 else 2)
            and int.from_bytes(header[18:20], 'little') == machine, f'wrong ABI: {bridge}')
    syms, exports = symbols(bridge), symbols(engine)
    require(syms.get(CHECKED) == ('WEAK', 'UND'), f'{bridge}: missing weak checked binding')
    missing = {n for n in natives if n not in syms or syms[n][1] == 'UND'}
    require(not missing, f'{bridge}: missing Java bindings {missing}')
    for name, (binding, section) in syms.items():
        if section == 'UND' and binding != 'WEAK' and name.startswith('softether_'):
            require(name in exports and exports[name][1] != 'UND', f'{engine}: missing {name}')
    dyn = subprocess.check_output(['readelf', '-Wd', bridge], text=True)
    require(re.search(r'\(NEEDED\).*\[libsoftether\.so\]', dyn), f'{bridge}: no engine dependency')
    strict = CHECKED in exports and exports[CHECKED][1] != 'UND'
    print(f'{sha(bridge)}  {bridge.relative_to(ROOT)}  strict-capable={strict}')
