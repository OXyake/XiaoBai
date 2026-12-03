#!/usr/bin/env python3
"""Host-only: compile against API19, test contracts, D8, package and audit."""
import hashlib, json, pathlib, subprocess, zipfile
ROOT=pathlib.Path(__file__).resolve().parent
OUT=ROOT/'build'
OUT.mkdir(exist_ok=True)
CLASSES=OUT/'classes'; CLASSES.mkdir(exist_ok=True)
DEX=OUT/'dex'; DEX.mkdir(exist_ok=True)
log=[]
def run(args):
    p=subprocess.run([str(x) for x in args],cwd=ROOT,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
    log.append('$ '+' '.join(map(str,args))+'\n'+p.stdout)
    (OUT/'host-verification.log').write_text('\n'.join(log))
    if p.returncode: raise RuntimeError(p.stdout)
    return p.stdout
COMMON=ROOT.parent/'cae-ready-common'
sources=sorted((ROOT/'src').rglob('*.java'))+sorted((COMMON/'src').rglob('*.java'))
print(run(['python3','-m','unittest','discover','-s',ROOT/'tests','-p','test_lifecycle.py','-v']).strip())
run(['javac','-parameters','-source','8','-target','8','-bootclasspath','/opt/android-sdk/platforms/android-19/android.jar','-d',CLASSES,*sources])
tests=OUT/'tests'; tests.mkdir(exist_ok=True)
run(['javac','-cp',CLASSES,'-d',tests,*sorted((ROOT/'tests').glob('*.java'))])
print(run(['java','-cp',str(CLASSES)+':'+str(tests),'com.xiaobai.probe.MemoryTest']).strip())

stubs=OUT/'stubs'; stubs.mkdir(exist_ok=True)
run(['javac','-cp',CLASSES,'-d',stubs,*sorted((ROOT.parent/'cae-wake-integration/tests/stubs').rglob('*.java')),*sorted((COMMON/'tests').glob('*.java'))])
for test in ['ReadyTest','ReadyPlaybackTest']:
    print(run(['java','-cp',str(stubs)+':'+str(CLASSES),test]).strip())
run(['/opt/android-sdk/build-tools/34.0.0/d8','--min-api','19','--lib','/opt/android-sdk/platforms/android-19/android.jar','--output',DEX,*sorted(CLASSES.rglob('*.class'))])
dex=(DEX/'classes.dex').read_bytes()
assert dex[:8]==b'dex\n035\0'
for token in [b'android/content',b'android/media/AudioRecord',b'android/media/AudioTrack',b'java/net',b'dalvik/system/DexClassLoader',b'FileOutputStream',b'RandomAccessFile',b'ProcessBuilder',b'sendBroadcast',b'com/gowild/action',b'VoiceApp',b'libmsc',b'pcm_is_opened',b'CAESetRealBeam']:
    assert token not in dex,token
source='\n'.join(p.read_text() for p in sources)
assert '.exec(' not in source
assert (ROOT/'src/com/xiaobai/core/NativeAsr.java').read_bytes()==(ROOT.parent.parent/'offline-core/src/com/xiaobai/core/NativeAsr.java').read_bytes()
assert 'CAENew(resource,"ivwCb","audioCb",null,this)' in source
assert '"fo|"+args.model+"|0|"+new File(args.model).length()' in source
assert 'pcm_open(3,96000,this)' in source
assert 'n!=block' in source
probe=(ROOT/'src/com/xiaobai/probe/WakeMinimal.java').read_text()
assert probe.index('pcm_start_record(block,block*4)') < probe.index('ready.started(') < probe.index('pcm_read(data,block)') < probe.index('ready.read(') < probe.index('CAEAudioWrite(caeHandle,data,n)')
assert 'if(!admit){Arrays.fill(data,(byte)0);continue;}' in probe
assert 'if(!feeding) timeLeft(deadline-(Math.max(12,args.seconds)+2L)*1000000000L)' in probe
for native in ['com/iflytek/cae/jni/CAEJni.java','com/iflytek/alsa/jni/AlsaJni.java']:
    assert (ROOT/'src'/native).read_bytes()==(ROOT.parent/'cae-wake-integration/src'/native).read_bytes()

for cls in ['com.xiaobai.probe.WakeMinimal','com.iflytek.cae.jni.CAEJni','com.iflytek.alsa.jni.AlsaJni']:
    run(['javap','-classpath',CLASSES,'-s','-private',cls])
artifact=ROOT/'cae-asr-memory-probe.jar'
with zipfile.ZipFile(artifact,'w',compression=zipfile.ZIP_DEFLATED) as z:
    entry=zipfile.ZipInfo('classes.dex',(2026,1,1,0,0,0)); z.writestr(entry,dex)
result={'host_tests':'PASS','forbidden_interfaces':'PASS (new executable DEX only)','min_api':19,'dex_version':'035','artifact_sha256':hashlib.sha256(artifact.read_bytes()).hexdigest(),'artifact_bytes':artifact.stat().st_size,'device_tested':False}
(OUT/'summary.json').write_text(json.dumps(result,indent=2)+'\n')
print(json.dumps(result,indent=2))
