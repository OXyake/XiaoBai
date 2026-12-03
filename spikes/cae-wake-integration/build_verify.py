#!/usr/bin/env python3
"""Host-only: compile against API19, test contracts, D8, package and audit."""
import hashlib, json, pathlib, subprocess, zipfile, shutil
ROOT=pathlib.Path(__file__).resolve().parent
OUT=ROOT/'build'
OUT.mkdir(exist_ok=True)
CLASSES=OUT/'classes'
if CLASSES.exists(): shutil.rmtree(CLASSES)
CLASSES.mkdir()
STUBS=OUT/'stubs'; STUBS.mkdir(exist_ok=True)
subprocess.run(['javac','-d',str(STUBS),*map(str,sorted((ROOT/'tests/stubs').rglob('*.java')))],check=True)
DEX=OUT/'dex'; DEX.mkdir(exist_ok=True)
log=[]
def run(args):
    p=subprocess.run([str(x) for x in args],cwd=ROOT,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
    log.append('$ '+' '.join(map(str,args))+'\n'+p.stdout)
    (OUT/'host-verification.log').write_text('\n'.join(log))
    if p.returncode: raise RuntimeError(p.stdout)
    return p.stdout
sources=sorted((ROOT/'src').rglob('*.java'))
run(['javac','-parameters','-g','-source','8','-target','8','-bootclasspath','/opt/android-sdk/platforms/android-19/android.jar','-d',CLASSES,*sources])
tests=OUT/'tests'; tests.mkdir(exist_ok=True)
run(['javac','-cp',CLASSES,'-d',tests,ROOT/'tests/HostTest.java'])
print(run(['java','-cp',str(CLASSES)+':'+str(tests)+':'+str(STUBS),'HostTest']).strip())
stubs=OUT/'stubs'; stubs.mkdir(exist_ok=True)
run(['javac','-cp',CLASSES,'-d',stubs,*sorted((ROOT/'tests/stubs').rglob('*.java')),ROOT/'tests/PlaybackTest.java'])
print(run(['java','-cp',str(stubs)+':'+str(CLASSES),'PlaybackTest']).strip())
run(['/opt/android-sdk/build-tools/34.0.0/d8','--min-api','19','--lib','/opt/android-sdk/platforms/android-19/android.jar','--output',DEX,*sorted(CLASSES.rglob('*.class'))])
dex=(DEX/'classes.dex').read_bytes()
assert dex[:8]==b'dex\n035\0'
for token in [b'android/content',b'java/net',b'dalvik/system/DexClassLoader',b'FileOutputStream',b'RandomAccessFile',b'ProcessBuilder',b'sendBroadcast',b'com/gowild/action',b'VoiceApp',b'libmsc',b'pcm_is_opened',b'CAESetRealBeam']:
    assert token not in dex,token
source='\n'.join(p.read_text() for p in sources)
assert '.exec(' not in source
assert 'System.loadLibrary' not in source
assert 'CAENew(resource,"ivwCb","audioCb",null,this)' in source
assert '"fo|"+args.model+"|0|"+new File(args.model).length()' in source
assert 'pcm_open(3,96000,this)' in source
assert 'n!=block' in source
for cls in ['com.xiaobai.probe.WakeIntegration','com.iflytek.cae.jni.CAEJni','com.iflytek.alsa.jni.AlsaJni']:
    run(['javap','-classpath',CLASSES,'-s','-private',cls])
artifact=ROOT/'cae-wake-integration.jar'
with zipfile.ZipFile(artifact,'w',compression=zipfile.ZIP_DEFLATED) as z:
    entry=zipfile.ZipInfo('classes.dex',(2026,1,1,0,0,0)); z.writestr(entry,dex)
result={'host_tests':'PASS','forbidden_interfaces':'PASS (new executable DEX only)','min_api':19,'dex_version':'035','artifact_sha256':hashlib.sha256(artifact.read_bytes()).hexdigest(),'artifact_bytes':artifact.stat().st_size,'prompt_sha256':hashlib.sha256((ROOT/'zaine.mp3').read_bytes()).hexdigest(),'device_tested':False}
(OUT/'summary.json').write_text(json.dumps(result,indent=2)+'\n')
print(json.dumps(result,indent=2))
