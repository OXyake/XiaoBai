#!/usr/bin/env python3
"""Build a standalone signed API19 weather APK; compile captured source bytes only."""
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

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'module-api'))
from build_snapshot import InputSnapshot


def run(*args, env=None):
    p = subprocess.run(list(map(str, args)), capture_output=True, text=True, timeout=90, env=env)
    if p.returncode:
        raise RuntimeError(p.stdout + p.stderr)
    return p.stdout


def build(args):
    output = args.output.absolute()
    if output.exists() or output.is_symlink():
        raise FileExistsError(output)
    sdk = args.sdk
    tools = sdk / 'build-tools' / args.build_tools
    jar = sdk / 'platforms/android-19/android.jar'
    for f in (jar, args.keystore):
        if not f.is_file() or f.is_symlink():
            raise ValueError('Missing regular input: ' + str(f))
    sources = sorted((ROOT / 'weather-module/src').rglob('*.java'))
    sources += [ROOT / ('module-api/src/com/xiaobai/module/' + n + '.java')
                for n in ('WeatherContract', 'WeatherDates')]
    aidl = sorted((ROOT / 'module-api/aidl').rglob('IWeather*.aidl'))
    manifest = ROOT / 'weather-module/AndroidManifest.xml'
    output.parent.mkdir(parents=True, exist_ok=True)
    temp = Path(tempfile.mkdtemp(prefix='weather-build-', dir=output.parent))
    try:
        snap = InputSnapshot(ROOT, temp / 'input-snapshot', sources + aidl +
                             [manifest, Path(__file__).resolve(), ROOT / 'module-api/build_snapshot.py'])
        generated = temp / 'generated'
        run(tools / 'aidl', '--lang=java', '--min_sdk_version=19',
            '-I' + str(snap.destination / 'module-api/aidl'), '-p' + str(jar.parent / 'framework.aidl'),
            '-o' + str(generated), *[snap.path(p) for p in aidl])
        classes = temp / 'classes'; classes.mkdir()
        dex = temp / 'dex'; dex.mkdir()
        run('javac', '-source', '8', '-target', '8', '-Xlint:all,-options,-this-escape', '-Werror',
            '-bootclasspath', jar, '-encoding', 'UTF-8', '-d', classes,
            *[snap.path(p) for p in sources], *sorted(generated.rglob('*.java')))
        run(tools / 'd8', '--min-api', '19', '--lib', jar, '--output', dex, *sorted(classes.rglob('*.class')))
        raw = (dex / 'classes.dex').read_bytes()
        if raw[:8] != b'dex\n035\x00' or b'com.xiaobai.module.WEATHER_V1' not in raw:
            raise ValueError('API19/weather DEX validation failed')
        for forbidden in (b'com.gowild', b'/dev/tty', b'Landroid/media/', b'CoreService', b'StandaloneBrain', b'Ljava/lang/ProcessBuilder;'):
            if forbidden in raw:
                raise ValueError('Unrelated subsystem in weather DEX')
        unsigned = temp / 'unsigned.apk'
        run(tools / 'aapt', 'package', '-f', '-M', snap.path(manifest), '-I', jar, '-F', unsigned)
        with zipfile.ZipFile(unsigned, 'a', zipfile.ZIP_DEFLATED) as archive:
            archive.write(dex / 'classes.dex', 'classes.dex')
        aligned = temp / 'aligned.apk'
        run(tools / 'zipalign', '-f', '4', unsigned, aligned)
        signed = temp / 'xiaobai-weather.apk'
        env = os.environ.copy()
        env.setdefault('XIAOBAI_KS_PASSWORD', 'xiaobai')
        run(tools / 'apksigner', 'sign', '--ks', args.keystore, '--ks-key-alias', 'xiaobai',
            '--ks-pass', 'env:XIAOBAI_KS_PASSWORD', '--key-pass', 'env:XIAOBAI_KS_PASSWORD',
            '--min-sdk-version', '19', '--v1-signing-enabled', 'true', '--v2-signing-enabled', 'true',
            '--v3-signing-enabled', 'false', '--v4-signing-enabled', 'false', '--out', signed, aligned, env=env)
        verification = run(tools / 'apksigner', 'verify', '--verbose', '--print-certs', '--min-sdk-version', '19', signed)
        if 'Verified using v1 scheme (JAR signing): true' not in verification:
            raise ValueError('KitKat signature missing')
        signer = re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)', verification).group(1)
        run(tools / 'zipalign', '-c', '4', signed)
        badging = run(tools / 'aapt', 'dump', 'badging', signed)
        if "package: name='com.xiaobai.weather'" not in badging or "sdkVersion:'19'" not in badging:
            raise ValueError('Package or API mismatch')
        if 'android.permission.INTERNET' not in badging or 'android.permission.RECORD_AUDIO' in badging:
            raise ValueError('Permission mismatch')
        with zipfile.ZipFile(signed) as archive:
            if archive.testzip() or len(archive.namelist()) != len(set(archive.namelist())):
                raise ValueError('APK integrity failed')
        snap.verify()
        receipt = dict(apk=str(output / signed.name), package='com.xiaobai.weather', version_code=1,
                       bytes=signed.stat().st_size, sha256=hashlib.sha256(signed.read_bytes()).hexdigest(),
                       signer_sha256=signer, min_api=19, dex='035', v1_signature_verified=True,
                       network_permission=True, installed=False, source_snapshot_verified=True,
                       source_sha256=snap.source_sha256)
        (temp / 'signature-verification.txt').write_text(verification)
        (temp / 'apk-badging.txt').write_text(badging)
        (temp / 'build-receipt.json').write_text(json.dumps(receipt, ensure_ascii=False, indent=2) + '\n')
        temp.rename(output)
        print(json.dumps(receipt, ensure_ascii=False, indent=2))
    finally:
        if temp.exists():
            shutil.rmtree(temp)


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--output', type=Path, required=True)
    p.add_argument('--sdk', type=Path, default=Path('/opt/android-sdk'))
    p.add_argument('--build-tools', default='34.0.0')
    p.add_argument('--keystore', type=Path, default=ROOT / 'player/keys/debug.keystore')
    build(p.parse_args())
