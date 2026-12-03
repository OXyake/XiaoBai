#!/usr/bin/env python3
"""Run bounded file ASR on the robot, with explicit synthetic provenance."""
from pathlib import Path
import hashlib,json,re,shlex,subprocess
BASE=Path('/root/work/xiaobai-ai/releases/repair-20261109-202732')
SERIAL='192.168.124.47:5555'
BB='/system/xbin/busybox'
REMOTE='/data/local/tmp/xiaobai-offline-core-native'

def run(argv,timeout=60):
    r=subprocess.run(argv,capture_output=True,text=True,timeout=timeout)
    if r.returncode: raise RuntimeError(r.stdout+r.stderr)
    return r.stdout+r.stderr

entries=json.loads((BASE/'asr-fixtures/manifest.json').read_text())
for row in entries:
    print(run(['adb','-s',SERIAL,'push','-Z',row['wav'],REMOTE+'/'+row['name']+'.wav'],30),flush=True)
script='CLASSPATH='+REMOTE+'/native-probe.jar '+BB+' timeout -s KILL 80 '+BB+' chpst -u 10053:10053 /system/bin/app_process -Djava.library.path='+REMOTE+' /system/bin com.xiaobai.core.NativeFileProbe '+REMOTE+' '+' '.join(REMOTE+'/'+e['name']+'.wav' for e in entries)+'; '+BB+' printf "__SYNTHETIC_ASR_RC_%s\\n" "$?"'
text=run(['adb','-s',SERIAL,'shell',script],90)
(BASE/'synthetic-asr-device.txt').write_text(text)
print(text)
observed=[]
for name,samples,ms,transcript in re.findall(r'JNI_FILE_RESULT name=(\S+) samples=(\d+) elapsed_ms=(\d+) text=([^\r\n]*)',text):
    observed.append({'name':name,'samples':int(samples),'elapsed_ms':int(ms),'transcript':transcript})
report={'scope':'on-device JNI, synthetic spoken WAV inputs, app UID without INET group; no microphone/speaker acceptance',
        'expected_count':len(entries),'observed_count':len(observed),'observed':observed,
        'completed':'JNI_PROBE_OK' in text and '__SYNTHETIC_ASR_RC_0' in text}
(BASE/'synthetic-asr-device.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
if len(observed)!=len(entries) or not report['completed']: raise RuntimeError('Incomplete ASR probe')
