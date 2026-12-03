#!/usr/bin/env python3
"""Build and verify a separate API19 local audio or hardware provider APK."""
from pathlib import Path
import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import tempfile
import zipfile
import xml.etree.ElementTree as ET
from build_snapshot import InputSnapshot

ROOT = Path(__file__).resolve().parents[1]
MODULE = ROOT/'module-api'
A = '{http://schemas.android.com/apk/res/android}'
PROVIDERS = {
    'audio': ('player/module-src', 'player/ModuleManifest.xml', 'com.xiaobai.player',
              'xiaobai-local-audio.apk', 'com.xiaobai.module.AUDIO_V1'),
    'hardware': ('hardware-module/src', 'hardware-module/AndroidManifest.xml', 'com.xiaobai.hardware',
                 'xiaobai-local-hardware.apk', 'com.xiaobai.module.HARDWARE_V1'),
    'input': ('input-module/src', 'input-module/AndroidManifest.xml', 'com.xiaobai.input',
              'xiaobai-local-input.apk', 'com.xiaobai.module.INPUT_V1'),
}


def run(argv, env=None):
    result = subprocess.run([str(value) for value in argv], capture_output=True, text=True,
                            timeout=80, env=env)
    if result.returncode:
        raise RuntimeError(Path(str(argv[0])).name+' failed:\n'+result.stdout+result.stderr)
    return result.stdout


def build(args):
    source_dir, manifest_name, package, filename, action = PROVIDERS[args.provider]
    output = args.output.absolute()
    if output.exists() or output.is_symlink():
        raise FileExistsError('Build output must be a new directory: '+str(output))
    tools = args.sdk/'build-tools'/args.build_tools
    jar = args.sdk/'platforms/android-19/android.jar'
    manifest = ROOT/manifest_name
    for file in (jar, args.keystore, manifest):
        if file.is_symlink() or not file.is_file():
            raise FileNotFoundError('Missing regular build input: '+str(file))
    xml = ET.parse(manifest).getroot()
    if xml.get('package') != package:
        raise ValueError('Provider manifest package changed')
    forbidden = {'android.permission.RECORD_AUDIO'} if args.provider == 'audio' else \
                {'android.permission.INTERNET', 'android.permission.ACCESS_NETWORK_STATE',
                 'android.permission.RECORD_AUDIO'}
    if any(p.get(A+'name') in forbidden for p in xml.findall('uses-permission')):
        raise ValueError('Local provider declares forbidden permission')
    service = xml.find('application/service')
    if service is None or service.get(A+'permission') != 'com.xiaobai.permission.LOCAL_MODULE':
        raise ValueError('Local provider requires signature-protected service')
    output.parent.mkdir(parents=True, exist_ok=True)
    temporary = Path(tempfile.mkdtemp(prefix=args.provider+'-build-', dir=str(output.parent)))
    try:
        generated = temporary/'generated'
        aidl = MODULE/'aidl'
        sources = sorted(p for base in (MODULE/'src', MODULE/'android-src', ROOT/source_dir)
                         for p in base.rglob('*.java'))
        aidl_files = sorted(aidl.rglob('*.aidl'))
        snapshot = InputSnapshot(ROOT, temporary/'input-snapshot', sources + aidl_files
            + [manifest, Path(__file__).resolve(), MODULE/'build_snapshot.py'])
        captured_aidl = snapshot.destination/'module-api/aidl'
        run([tools/'aidl', '--lang=java', '--min_sdk_version=19', '-I'+str(captured_aidl),
             '-p'+str(jar.parent/'framework.aidl'), '-o'+str(generated), *[snapshot.path(p) for p in aidl_files]])
        classes = temporary/'classes'; classes.mkdir()
        dex_dir = temporary/'dex'; dex_dir.mkdir()
        # JDK21 emits unnamed synthetic parameters; D8 8.2 requires their names.
        run(['javac', '-parameters', '-source', '8', '-target', '8', '-Xlint:all,-options,-this-escape',
             '-Werror', '-bootclasspath', jar, '-encoding', 'UTF-8', '-d', classes,
             *[snapshot.path(p) for p in sources], *sorted(generated.rglob('*.java'))])
        snapshot.verify()
        run([tools/'d8', '--min-api', '19', '--lib', jar, '--output', dex_dir,
             *sorted(classes.rglob('*.class'))])
        dex = (dex_dir/'classes.dex').read_bytes()
        if dex[:8] != b'dex\n035\x00' or action.encode() not in dex:
            raise ValueError('API19 DEX or module action missing')
        checked_dex = dex
        if args.provider == 'input':
            checked_dex = dex.replace(b'com.gowild.action.clickUp_action', b'')
        if args.provider == 'hardware':
            # Since 2026-11-11 the hardware provider is the sanctioned single
            # owner of the head motor and writes calibrated frames to exactly
            # one device node; every other tty path stays forbidden.
            checked_dex = dex.replace(b'/dev/ttyS3', b'')
        for value in (b'EarManager', b'StandaloneBrain', b'DeviceSteward', b'face_gif',
                      b'/dev/tty', b'set_mark', b'com.gowild.action.', b'Ljava/net/'):
            if value in checked_dex:
                raise ValueError('Provider includes unrelated subsystem: '+value.decode())
        if args.provider == 'hardware' and b'com.gowild' in dex:
            raise ValueError('Display provider invokes vendor implementation')
        unsigned = temporary/'unsigned.apk'
        # aapt requires this basename even for a dedicated provider manifest.
        packaged_manifest = temporary/'AndroidManifest.xml'
        shutil.copyfile(snapshot.path(manifest), packaged_manifest)
        run([tools/'aapt', 'package', '-f', '-M', packaged_manifest, '-I', jar, '-F', unsigned])
        with zipfile.ZipFile(unsigned, 'a', zipfile.ZIP_DEFLATED) as archive:
            archive.write(dex_dir/'classes.dex', 'classes.dex')
        aligned = temporary/'aligned.apk'
        run([tools/'zipalign', '-f', '4', unsigned, aligned])
        signed = temporary/filename
        env = os.environ.copy()
        env.setdefault('XIAOBAI_KS_PASSWORD', 'xiaobai')  # Existing local development key.
        run([tools/'apksigner', 'sign', '--ks', args.keystore, '--ks-key-alias', 'xiaobai',
             '--ks-pass', 'env:XIAOBAI_KS_PASSWORD', '--key-pass', 'env:XIAOBAI_KS_PASSWORD',
             '--min-sdk-version', '19', '--v1-signing-enabled', 'true', '--v2-signing-enabled', 'true',
             '--v3-signing-enabled', 'false', '--v4-signing-enabled', 'false', '--out', signed, aligned], env=env)
        verification = run([tools/'apksigner', 'verify', '--verbose', '--print-certs',
                            '--min-sdk-version', '19', signed])
        if 'Verified using v1 scheme (JAR signing): true' not in verification:
            raise ValueError('KitKat JAR signature verification missing')
        match = re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)', verification)
        if match is None:
            raise ValueError('Signer certificate digest missing')
        run([tools/'zipalign', '-c', '4', signed])
        badging = run([tools/'aapt', 'dump', 'badging', signed])
        if "package: name='"+package+"'" not in badging or "sdkVersion:'19'" not in badging:
            raise ValueError('Provider package or API floor changed')
        with zipfile.ZipFile(signed) as archive:
            names = archive.namelist()
            if len(names) != len(set(names)) or archive.testzip() is not None:
                raise ValueError('APK ZIP integrity failed')
        (temporary/'signature-verification.txt').write_text(verification, encoding='utf-8')
        (temporary/'apk-badging.txt').write_text(badging, encoding='utf-8')
        receipt = {'apk': str(output/filename), 'provider': args.provider, 'package': package,
                   'version_code': int(xml.get(A+'versionCode')), 'bytes': signed.stat().st_size,
                   'sha256': hashlib.sha256(signed.read_bytes()).hexdigest(),
                   'signer_sha256': match.group(1), 'min_api': 19, 'dex': '035',
                   'v1_signature_verified': True,
                   'network_permission': any(p.get(A+'name') == 'android.permission.INTERNET' for p in xml.findall('uses-permission')),
                   'motor_interface': False,
                   'installed': False, 'local_module_contract': True,
                   'source_snapshot_verified': True,
                   'source_sha256': snapshot.source_sha256}
        snapshot.verify()
        (temporary/'build-receipt.json').write_text(json.dumps(receipt, ensure_ascii=False, indent=2)+'\n')
        temporary.rename(output)
        print(json.dumps(receipt, ensure_ascii=False, indent=2))
        return receipt
    finally:
        if temporary.exists():
            shutil.rmtree(temporary)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--provider', choices=tuple(PROVIDERS), required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--sdk', type=Path, default=Path('/opt/android-sdk'))
    parser.add_argument('--build-tools', default='34.0.0')
    parser.add_argument('--keystore', type=Path, default=ROOT/'player/keys/debug.keystore')
    build(parser.parse_args())
