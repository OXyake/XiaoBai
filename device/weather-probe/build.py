"""Build a small quiet probe against a frozen installed weather build."""
from pathlib import Path
import argparse, hashlib, json, os, subprocess, zipfile
ROOT=Path(__file__).resolve().parents[2]
TOOLS=Path('/opt/android-sdk/build-tools/34.0.0')
SDK=Path('/opt/android-sdk/platforms/android-19/android.jar')
def main():
    p=argparse.ArgumentParser();p.add_argument('--weather',type=Path,required=True);p.add_argument('--output',type=Path,required=True);args=p.parse_args()
    out=args.output.resolve();out.mkdir(parents=True,exist_ok=False)
    weather=args.weather.resolve();sources=sorted((ROOT/'device/weather-probe/src').rglob('*.java'));manifest=ROOT/'device/weather-probe/AndroidManifest.xml'
    inputs=sources+[manifest,Path(__file__)]+sorted((weather/'classes').rglob('*.class'))
    sha=lambda: {str(f):hashlib.sha256(f.read_bytes()).hexdigest() for f in inputs}
    before=sha();snap=out/'input-snapshot';snap.mkdir()
    frozen=[]
    for f in sources+[manifest]:
        dest=snap/f.name;dest.write_bytes(f.read_bytes())
        if f in sources:frozen.append(dest)
    classes=out/'classes';classes.mkdir();dex=out/'dex';dex.mkdir()
    def run(cmd):
        r=subprocess.run(list(map(str,cmd)),capture_output=True,text=True,timeout=90)
        if r.returncode:raise RuntimeError(r.stdout+r.stderr)
        return r.stdout+r.stderr
    run(['javac','-parameters','-source','8','-target','8','-encoding','UTF-8','-bootclasspath',SDK,'-classpath',weather/'classes','-d',classes,*frozen])
    run([TOOLS/'d8','--min-api','19','--lib',SDK,'--classpath',weather/'classes','--output',dex,*classes.rglob('*.class')])
    unsigned=out/'unsigned.apk';aligned=out/'aligned.apk';signed=out/'weather-probe.apk'
    run([TOOLS/'aapt','package','-f','-M',snap/manifest.name,'-I',SDK,'-F',unsigned])
    with zipfile.ZipFile(unsigned,'a',zipfile.ZIP_DEFLATED) as z:z.write(dex/'classes.dex','classes.dex')
    os.environ.setdefault('XIAOBAI_KS_PASSWORD','xiaobai')
    run([TOOLS/'zipalign','-f','4',unsigned,aligned])
    run([TOOLS/'apksigner','sign','--ks',ROOT/'player/keys/debug.keystore','--ks-key-alias','xiaobai','--ks-pass','env:XIAOBAI_KS_PASSWORD','--key-pass','env:XIAOBAI_KS_PASSWORD','--min-sdk-version','19','--v1-signing-enabled','true','--v2-signing-enabled','true','--v3-signing-enabled','false','--v4-signing-enabled','false','--out',signed,aligned])
    verify=run([TOOLS/'apksigner','verify','--verbose','--print-certs','--min-sdk-version','19',signed]);(out/'signature.txt').write_text(verify)
    assert 'Verified using v1 scheme (JAR signing): true' in verify
    run([TOOLS/'zipalign','-c','4',signed]);assert before==sha()
    with zipfile.ZipFile(signed) as z:assert z.read('classes.dex')[:8]==b'dex\n035\0'
    receipt={'apk':str(signed),'sha256':hashlib.sha256(signed.read_bytes()).hexdigest(),'input_sha256':before,'source_unchanged':True,'installed':False}
    (out/'receipt.json').write_text(json.dumps(receipt,indent=2))
    print(signed)
if __name__=='__main__':main()
