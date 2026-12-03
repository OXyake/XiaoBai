#!/usr/bin/env python3
"""Build the API19 offline orchestrator with versioned local module transport."""
from pathlib import Path
import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

from package_assets import stage

ROOT = Path(__file__).resolve().parent
MODULE = ROOT.parent / 'module-api'
sys.path.insert(0, str(MODULE))
from build_snapshot import InputSnapshot
sys.path.pop(0)


def run(argv, env=None):
    result = subprocess.run([str(value) for value in argv], capture_output=True,
                            text=True, timeout=80, env=env)
    if result.returncode:
        raise RuntimeError(Path(str(argv[0])).name + ' failed:\n' + result.stdout + result.stderr)
    return result.stdout


def build(args):
    output = args.output.absolute()
    if output.exists() or output.is_symlink():
        raise FileExistsError('Build output must be a new directory: ' + str(output))
    tools = args.sdk / 'build-tools' / args.build_tools
    jar = args.sdk / 'platforms/android-19/android.jar'
    for file in (jar, args.keystore, args.native_library):
        if file.is_symlink() or not file.is_file():
            raise FileNotFoundError('Missing regular build input: ' + str(file))
    native = args.native_library.read_bytes()
    if native[:7] != b'\x7fELF\x01\x01\x01' or int.from_bytes(native[18:20], 'little') != 40:
        raise ValueError('Native recognizer must be an ELF32 little-endian ARM library')
    output.parent.mkdir(parents=True, exist_ok=True)
    temporary = Path(tempfile.mkdtemp(prefix='core-build-', dir=str(output.parent)))
    try:
        aidl = MODULE / 'aidl'
        sources = sorted(p for base in (ROOT / 'src', MODULE / 'src', MODULE / 'android-src')
                         for p in base.rglob('*.java'))
        aidl_files = sorted(aidl.rglob('*.aidl'))
        snapshot = InputSnapshot(ROOT.parent, temporary / 'input-snapshot',
            sources + aidl_files + [ROOT / 'AndroidManifest.xml', ROOT / 'build.py',
                                    ROOT / 'package_assets.py', MODULE / 'build_snapshot.py',
                                    ROOT.parent / 'device/data/xiaobai-qa.json'])
        stage(args.model_dir, temporary / 'assets',
              qa_source=snapshot.path(ROOT.parent / 'device/data/xiaobai-qa.json'))
        shutil.copytree(ROOT / "assets/notices", temporary / "assets/notices")
        kws_assets = ROOT / "assets/kws"
        if kws_assets.is_dir():
            shutil.copytree(kws_assets, temporary / "assets/kws")
        classes = temporary / 'classes'
        dex = temporary / 'dex'
        classes.mkdir()
        dex.mkdir()
        generated = temporary / 'generated'
        captured_aidl = snapshot.destination / 'module-api/aidl'
        run([tools / 'aidl', '--lang=java', '--min_sdk_version=19',
             '-I' + str(captured_aidl), '-p' + str(jar.parent / 'framework.aidl'),
             '-o' + str(generated), *[snapshot.path(p) for p in aidl_files]])
        # JDK21 emits unnamed synthetic parameters; D8 8.2 requires their names.
        run(['javac', '-parameters', '-source', '8', '-target', '8', '-Xlint:all,-options,-this-escape', '-Werror',
             '-bootclasspath', jar, '-encoding', 'UTF-8', '-d', classes,
             *[snapshot.path(p) for p in sources], *sorted(generated.rglob('*.java'))])
        snapshot.verify()
        run([tools / 'd8', '--min-api', '19', '--lib', jar, '--output', dex,
             *sorted(classes.rglob('*.class'))])
        dex_bytes = (dex / 'classes.dex').read_bytes()
        if dex_bytes[:8] != b'dex\n035\x00':
            raise ValueError('Unexpected DEX format for KitKat')
        for forbidden in (b'com.gowild', b'com.xiaobai.player', b'/dev/tty',
                          b'Landroid/media/MediaPlayer;', b'LocalSpeech'):
            if forbidden in dex_bytes:
                raise ValueError('DEX contains an out-of-bound device interface')
        if b'com.xiaobai.module.AUDIO_V1' not in dex_bytes or b'com.xiaobai.module.HARDWARE_V1' not in dex_bytes:
            raise ValueError('Versioned local module transport missing from DEX')
        unsigned = temporary / 'unsigned.apk'
        run([tools / 'aapt', 'package', '-f', '-M', snapshot.path(ROOT / 'AndroidManifest.xml'),
             '-I', jar, '-A', temporary / 'assets', '-F', unsigned])
        with zipfile.ZipFile(unsigned, 'a', zipfile.ZIP_DEFLATED) as archive:
            archive.write(dex / 'classes.dex', 'classes.dex')
            archive.writestr('lib/armeabi-v7a/libxiaobai_asr.so', native)
            for name in ('libonnxruntime.so', 'libsherpa-onnx-jni.so'):
                library = ROOT / 'libs/armeabi-v7a' / name
                if not library.is_file():
                    raise ValueError('Missing native library ' + str(library))
                archive.write(library, 'lib/armeabi-v7a/' + name)
        aligned = temporary / 'aligned.apk'
        run([tools / 'zipalign', '-f', '4', unsigned, aligned])
        signed = temporary / 'xiaobai-offline-core.apk'
        signing_env = os.environ.copy()
        signing_env.setdefault('XIAOBAI_KS_PASSWORD', 'xiaobai')  # Existing local development key.
        run([tools / 'apksigner', 'sign', '--ks', args.keystore,
             '--ks-key-alias', 'xiaobai', '--ks-pass', 'env:XIAOBAI_KS_PASSWORD',
             '--key-pass', 'env:XIAOBAI_KS_PASSWORD', '--min-sdk-version', '19',
             '--v1-signing-enabled', 'true', '--v2-signing-enabled', 'true',
             '--v3-signing-enabled', 'false', '--v4-signing-enabled', 'false',
             '--out', signed, aligned], env=signing_env)
        verification = run([tools / 'apksigner', 'verify', '--verbose', '--print-certs',
                            '--min-sdk-version', '19', signed])
        if 'Verified using v1 scheme (JAR signing): true' not in verification:
            raise ValueError('KitKat JAR signing verification missing')
        run([tools / 'zipalign', '-c', '4', signed])
        badging = run([tools / 'aapt', 'dump', 'badging', signed])
        if "package: name='com.xiaobai.core'" not in badging or "sdkVersion:'19'" not in badging:
            raise ValueError('APK package or API19 floor changed')
        if 'android.permission.INTERNET' in badging and not args.allow_network:
            raise ValueError('Offline APK declares a network permission (pass --allow-network for the cloud-chat build)')
        with zipfile.ZipFile(signed) as archive:
            names = archive.namelist()
            if len(names) != len(set(names)) or archive.testzip() is not None:
                raise ValueError('APK ZIP verification failed')
            if hashlib.sha256(archive.read('lib/armeabi-v7a/libxiaobai_asr.so')).digest() != hashlib.sha256(native).digest():
                raise ValueError('Packaged native library differs from validated input bytes')
            catalog = json.loads(archive.read('assets/bundle.json'))
            for entry in catalog['files']:
                raw = archive.read('assets/' + entry['file'])
                if len(raw) != entry['bytes'] or hashlib.sha256(raw).hexdigest() != entry['sha256']:
                    raise ValueError('Packaged asset integrity mismatch: ' + entry['file'])
        (temporary / 'signature-verification.txt').write_text(verification, encoding='utf-8')
        (temporary / 'apk-badging.txt').write_text(badging, encoding='utf-8')
        snapshot.verify()
        # The receipt used to hard-code 31 here, so it never described the APK it shipped.
        receipt_version_code = int(re.search(r"versionCode='(\d+)'", badging).group(1))
        receipt = {'apk': str(output / signed.name), 'bytes': signed.stat().st_size,
                   'sha256': hashlib.sha256(signed.read_bytes()).hexdigest(),
                   'package': 'com.xiaobai.core', 'version_code': receipt_version_code, 'min_api': 19,
                   'abi': 'armeabi-v7a', 'dex': '035', 'v1_signature_verified': True,
                   'network_permission': 'android.permission.INTERNET' in badging,
                   'vendor_motion_ipc': False,
                   'local_module_contract': True,
                   'bundled_files': len(catalog['files']), 'bundled_audio': sum(e['file'].endswith(('.mp3', '.wav', '.ogg')) for e in catalog['files']),
                   'qa_rows': catalog['qa']['rows'], 'qa_aliases': catalog['qa']['aliases'],
                   'weather_date': catalog['weather']['date'], 'installed': False,
                   'native_sha256': hashlib.sha256(native).hexdigest(),
                   'source_snapshot_verified': True,
                   'source_sha256': snapshot.source_sha256}
        (temporary / 'build-receipt.json').write_text(json.dumps(receipt, ensure_ascii=False, indent=2) + '\n')
        temporary.rename(output)
        print(json.dumps(receipt, ensure_ascii=False, indent=2))
    finally:
        if temporary.exists():
            shutil.rmtree(temporary)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--model-dir', type=Path, required=True)
    parser.add_argument('--native-library', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--sdk', type=Path, default=Path('/opt/android-sdk'))
    parser.add_argument('--build-tools', default='34.0.0')
    parser.add_argument('--keystore', type=Path, default=ROOT.parent / 'player/keys/debug.keystore')
    parser.add_argument('--allow-network', action='store_true',
                        help='云端对话构建：允许 INTERNET 权限（默认禁止，保护纯离线底座）')
    build(parser.parse_args())
