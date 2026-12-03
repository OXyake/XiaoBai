#!/usr/bin/env python3
"""Install verified application modules with backups and installed-byte readback."""
from pathlib import Path
import datetime,hashlib,json,re,shlex,subprocess
ROOT=Path('/root/work/xiaobai-ai'); BASE=ROOT/'releases/repair-20261109-202732'
SOURCE=ROOT/'releases/lifecycle-fix-20261109'
SERIAL='192.168.124.47:5555'; BB='/system/xbin/busybox'; TOOLS=Path('/opt/android-sdk/build-tools/34.0.0')
JOURNAL=BASE/('install-'+datetime.datetime.now().strftime('%H%M%S')+'.json')
report={'started_at':datetime.datetime.now().astimezone().isoformat(),'steps':[],'installed':[]}
def save(): JOURNAL.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
def run(argv,label,timeout=50):
    r=subprocess.run(list(map(str,argv)),capture_output=True,text=True,timeout=timeout)
    report['steps'].append({'label':label,'exit_code':r.returncode,'stdout':r.stdout,'stderr':r.stderr}); save()
    if r.returncode: raise RuntimeError(label+': '+r.stdout+r.stderr)
    return r.stdout+r.stderr
def shell(command,label,timeout=50):
    text=run(['adb','-s',SERIAL,'shell','/system/bin/sh -c '+shlex.quote(command)+'; '+BB+' printf "__INSTALL_RC_%s\\n" "$?"'],label,timeout)
    if '__INSTALL_RC_0' not in text: raise RuntimeError(label+': '+text)
    return text
receipt=json.loads((SOURCE/'delivery-receipt.json').read_text())
artifacts=[a for a in receipt['artifacts'] if '/legacy-player/' not in a['path']]
for artifact in artifacts:
    p=ROOT/artifact['path']
    if hashlib.sha256(p.read_bytes()).hexdigest()!=artifact['sha256']: raise RuntimeError('APK identity mismatch')
    text=run([TOOLS/'apksigner','verify','--verbose','--print-certs','--min-sdk-version','19',p],'verify-'+p.name)
    if 'Verified using v1 scheme (JAR signing): true' not in text or artifact['signer_sha256'] not in text: raise RuntimeError('APK signer mismatch')
# Stage all bytes before stopping the old service.
for artifact in artifacts:
    p=ROOT/artifact['path']; remote='/data/local/tmp/xb-repair-'+p.name
    run(['adb','-s',SERIAL,'push','-Z',p,remote],'push-'+p.name,300)
    if artifact['sha256'] not in shell(BB+' sha256sum '+shlex.quote(remote),'stage-hash-'+p.name): raise RuntimeError('Stage hash mismatch')
    artifact['remote']=remote
shell('am force-stop com.xiaobai.player; '+BB+' tar -czf /data/local/xiaobai-releases/repair-20261109-202732/player-stopped-state.tgz -C /data/data/com.xiaobai.player .; '+BB+' chmod 600 /data/local/xiaobai-releases/repair-20261109-202732/player-stopped-state.tgz','stop-and-final-backup')
run(['adb','-s',SERIAL,'pull','/data/local/xiaobai-releases/repair-20261109-202732/player-stopped-state.tgz',BASE/'player-stopped-state.tgz'],'pull-final-backup')
# Provider owns the signature permission; install it first.
artifacts.sort(key=lambda a: 0 if '/audio/' in a['path'] else 1 if '/hardware/' in a['path'] else 2)
for artifact in artifacts:
    remote=artifact['remote']; p=ROOT/artifact['path']
    text=shell('pm install -r '+shlex.quote(remote),'install-'+p.name,180)
    if not re.search(r'(?m)^Success\s*$',text): raise RuntimeError('Package install did not succeed: '+text)
    package='com.xiaobai.player' if '/audio/' in artifact['path'] else 'com.xiaobai.hardware' if '/hardware/' in artifact['path'] else 'com.xiaobai.core'
    installed=shell('pm path '+package,'package-path-'+package)
    match=re.search(r'package:(/[^\s]+)',installed)
    if not match: raise RuntimeError('Installed path missing')
    readback=shell(BB+' sha256sum '+shlex.quote(match.group(1)),'installed-hash-'+package)
    if artifact['sha256'] not in readback: raise RuntimeError('Installed APK differs')
    report['installed'].append({'package':package,'path':match.group(1),'sha256':artifact['sha256'],'readback_verified':True}); save()
    print('INSTALLED '+package,flush=True)
shell('am start -n com.xiaobai.core/.CoreActivity','start-core-activity')
print(json.dumps({'journal':str(JOURNAL),'installed':report['installed']},indent=2))
