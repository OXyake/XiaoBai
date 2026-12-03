#!/usr/bin/env python3
"""Build an instrumentation-only APK against the frozen core classes."""
from pathlib import Path
import argparse
import hashlib
import json
import os
import subprocess
import sys
import zipfile

ROOT=Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT/'module-api'))
from build_snapshot import InputSnapshot
TOOLS=Path('/opt/android-sdk/build-tools/34.0.0')
SDK=Path('/opt/android-sdk/platforms/android-19/android.jar')

def build(core, output):
    output.mkdir(parents=True, exist_ok=False)
    sources = sorted((ROOT/'device/tests/src').rglob('*.java'))
    manifest = ROOT/'device/tests/AndroidManifest.xml'
    snapshot = InputSnapshot(ROOT, output/'input-snapshot', [*sources, manifest, Path(__file__), ROOT/'module-api/build_snapshot.py'])
    core_receipt = core/'build-receipt.json'
    core_before = {str(p.relative_to(core)):hashlib.sha256(p.read_bytes()).hexdigest()
                   for p in sorted((core/'classes').rglob('*.class'))}
    if not core_before: raise ValueError('Missing frozen core classes')
    classes=output/'classes'; classes.mkdir()
    dex=output/'dex'; dex.mkdir()
    def run(args):
        p=subprocess.run(list(map(str,args)),capture_output=True,text=True,timeout=80)
        if p.returncode: raise RuntimeError(p.stdout+p.stderr)
        return p.stdout+p.stderr
    run(['javac','-parameters','-source','8','-target','8','-encoding','UTF-8','-bootclasspath',SDK,
         '-classpath',core/'classes','-d',classes,*[snapshot.path(p) for p in sources]])
    run([TOOLS/'d8','--min-api','19','--lib',SDK,'--classpath',core/'classes','--output',dex,*classes.rglob('*.class')])
    unsigned=output/'unsigned.apk'
    run([TOOLS/'aapt','package','-f','-M',snapshot.path(manifest),'-I',SDK,'-F',unsigned])
    with zipfile.ZipFile(unsigned,'a',zipfile.ZIP_DEFLATED) as z: z.write(dex/'classes.dex','classes.dex')
    aligned=output/'aligned.apk'; signed=output/'device-acceptance.apk'
    run([TOOLS/'zipalign','-f','4',unsigned,aligned])
    os.environ.setdefault('XIAOBAI_KS_PASSWORD','xiaobai')
    run([TOOLS/'apksigner','sign','--ks',ROOT/'player/keys/debug.keystore','--ks-key-alias','xiaobai',
         '--ks-pass','env:XIAOBAI_KS_PASSWORD','--key-pass','env:XIAOBAI_KS_PASSWORD','--min-sdk-version','19',
         '--v1-signing-enabled','true','--v2-signing-enabled','true','--v3-signing-enabled','false',
         '--v4-signing-enabled','false','--out',signed,aligned])
    verify=run([TOOLS/'apksigner','verify','--verbose','--print-certs','--min-sdk-version','19',signed])
    assert 'Verified using v1 scheme (JAR signing): true' in verify
    (output/'signature.txt').write_text(verify)
    run([TOOLS/'zipalign','-c','4',signed])
    badging = run([TOOLS/'aapt','dump','badging',signed])
    (output/'apk-badging.txt').write_text(badging)
    with zipfile.ZipFile(signed) as z:
        if z.read('classes.dex')[:8] != b'dex\n035\0': raise ValueError('Expected API19 DEX035')
    snapshot.verify()
    core_after = {str(p.relative_to(core)):hashlib.sha256(p.read_bytes()).hexdigest()
                  for p in sorted((core/'classes').rglob('*.class'))}
    if core_before != core_after: raise ValueError('Core classes changed during build')
    receipt={'apk':str(signed),'sha256':hashlib.sha256(signed.read_bytes()).hexdigest(),
             'scope':'instrumentation real app, not a microphone test','installed':False,
             'min_api':19,'dex':'035','v1_signature_verified':True,'source_snapshot_verified':True,
             'source_sha256':snapshot.source_sha256,'core_build':str(core.resolve()),
             'core_receipt_sha256':hashlib.sha256(core_receipt.read_bytes()).hexdigest(),
             'core_classes_sha256':core_before}
    (output/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
    print(json.dumps(receipt))

if __name__=='__main__':
    parser=argparse.ArgumentParser(); parser.add_argument('--core',type=Path,required=True); parser.add_argument('--output',type=Path,required=True)
    args=parser.parse_args(); build(args.core,args.output)
