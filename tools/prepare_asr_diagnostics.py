#!/usr/bin/env python3
"""Freeze and compile an ASR candidate on the host, without packaging or installation."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'module-api'))
from build_snapshot import InputSnapshot


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--native-library', type=Path, required=True)
    parser.add_argument('--model-dir', type=Path, required=True)
    parser.add_argument('--sdk', type=Path, default=Path('/opt/android-sdk'))
    args = parser.parse_args()
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=False)
    sources = sorted(p for base in ('offline-core/src', 'module-api/src', 'module-api/android-src')
                     for p in (ROOT / base).rglob('*.java'))
    aidls = sorted((ROOT / 'module-api/aidl').rglob('*.aidl'))
    extras = [ROOT / p for p in ('offline-core/AndroidManifest.xml', 'offline-core/build.py',
              'offline-core/package_assets.py', 'offline-core/native/native_asr.cc',
              'module-api/build_snapshot.py', 'tools/prepare_asr_diagnostics.py')]
    snap = InputSnapshot(ROOT, out / 'input-snapshot', sources + aidls + extras)
    tools = args.sdk / 'build-tools/34.0.0'
    jar = args.sdk / 'platforms/android-19/android.jar'
    logs = []

    def run(argv):
        command = list(map(str, argv))
        result = subprocess.run(command, capture_output=True, text=True, timeout=120)
        logs.append({'command': command, 'exit': result.returncode,
                     'stdout': result.stdout, 'stderr': result.stderr})
        (out / 'commands.json').write_text(json.dumps(logs, indent=2) + '\n')
        if result.returncode:
            raise RuntimeError('Host candidate compilation failed: ' + command[0])

    classes, dex, generated = out / 'classes', out / 'dex', out / 'generated'
    classes.mkdir(); dex.mkdir()
    run([tools / 'aidl', '--lang=java', '--min_sdk_version=19',
         '-I' + str(snap.destination / 'module-api/aidl'), '-p' + str(jar.parent / 'framework.aidl'),
         '-o' + str(generated), *[snap.path(p) for p in aidls]])
    run(['javac', '-parameters', '-source', '8', '-target', '8', '-Xlint:all,-options,-this-escape',
         '-Werror', '-bootclasspath', jar, '-encoding', 'UTF-8', '-d', classes,
         *[snap.path(p) for p in sources], *sorted(generated.rglob('*.java'))])
    run([tools / 'd8', '--min-api', '19', '--lib', jar, '--output', dex, *sorted(classes.rglob('*.class'))])
    raw = (dex / 'classes.dex').read_bytes()
    assert raw[:8] == b'dex\n035\x00' and b'ASR_DIAG' in raw and b'ASR_QUEUE' not in raw
    native = args.native_library.resolve()
    raw_native = native.read_bytes()
    assert raw_native[:7] == b'\x7fELF\x01\x01\x01' and int.from_bytes(raw_native[18:20], 'little') == 40
    # Inventory existing local inputs; no model/native code is fetched or rebuilt.
    sys.path.insert(0, str(ROOT / 'offline-core'))
    from package_assets import MODELS, PROMPTS, STORIES
    assets = [args.model_dir / name for name in MODELS]
    assets += [ROOT / 'data' / kind / name for kind, names in (('prompts', PROMPTS), ('stories', STORIES)) for name in names]
    assets += sorted((ROOT / 'offline-core/assets/music').glob('*.mp3'))
    assets += [ROOT / 'weather_cache.json']
    for p in assets:
        if p.is_symlink() or not p.is_file():
            raise ValueError('Missing regular host build input: ' + str(p))
    inputs = {str(p.resolve()): {'bytes': p.stat().st_size, 'sha256': digest(p)} for p in assets}
    snap.verify()
    assert all(digest(ROOT / p) == value for p, value in snap.source_sha256.items())
    receipt = {'scope': 'host candidate preparation: frozen source, API19 classes, DEX035, input inventory',
               'source_sha256': snap.source_sha256, 'source_snapshot_verified': True,
               'dex_sha256': digest(dex / 'classes.dex'), 'native_path': str(native),
               'native_sha256': hashlib.sha256(raw_native).hexdigest(), 'local_asset_inputs': inputs,
               'native_rebuilt': False, 'apk_built': False, 'signed': False,
               'installed': False, 'device_contact': False,
               'limitations': ['No JNI runtime or device performance verification',
                               'Referenced native/assets must be rehashed before future APK packaging',
                               'No signing credentials read; no package published']}
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(json.dumps({k: receipt[k] for k in ('scope', 'dex_sha256', 'native_sha256', 'apk_built', 'device_contact')}, indent=2))


if __name__ == '__main__':
    main()
