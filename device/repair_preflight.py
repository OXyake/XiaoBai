#!/usr/bin/env python3
"""Read-only device state plus private rollback backup for application repair."""
from pathlib import Path
import datetime
import hashlib
import json
import os
import re
import shlex
import subprocess

ROOT = Path(__file__).resolve().parents[1]
SERIAL = '192.168.124.47:5555'
BB = '/system/xbin/busybox'

def main():
    os.umask(0o077)
    stamp = datetime.datetime.now().strftime('%Y%m%d-%H%M%S')
    out = ROOT / 'releases' / ('repair-' + stamp)
    out.mkdir(parents=True, mode=0o700)
    report = {'created_at': datetime.datetime.now().astimezone().isoformat(),
              'serial': SERIAL, 'commands': [], 'backup': {}, 'installed': False}
    def save():
        (out / 'preflight.json').write_text(json.dumps(report, ensure_ascii=False, indent=2)+'\n')
    def run(args, label, timeout=30):
        result = subprocess.run(args, capture_output=True, timeout=timeout)
        (out / (label+'.txt')).write_bytes(result.stdout+result.stderr)
        report['commands'].append({'label':label,'exit_code':result.returncode})
        save()
        if result.returncode:
            raise RuntimeError(label + ' exit=' + str(result.returncode))
        return result.stdout.decode('utf-8','replace')
    def shell(command,label,timeout=30):
        marker = '__REPAIR_RC__'
        wrapped = '/system/bin/sh -c '+shlex.quote(command)+'; '+BB+' printf "'+marker+'%s\\n" "$?"'
        text=run(['adb','-s',SERIAL,'shell',wrapped],label,timeout)
        if not re.search(marker+'0(?:\r?\n|$)',text):
            raise RuntimeError(label+' device command failed')
        return text
    run(['adb','devices','-l'],'adb')
    shell('id; getprop ro.build.version.sdk; getprop ro.product.cpu.abi; date; '+BB+' df -k /data; pm list packages -d; dumpsys activity services com.xiaobai; dumpsys package com.xiaobai.player','device-state')
    paths=shell('pm path com.xiaobai.player','installed-path')
    match=re.search(r'package:(/data/app/[^\s]+\.apk)',paths)
    if not match:
        raise RuntimeError('Installed player path missing')
    installed=match.group(1)
    run(['adb','-s',SERIAL,'pull',installed,str(out/'rollback-player.apk')],'pull-player',45)
    digest=hashlib.sha256((out/'rollback-player.apk').read_bytes()).hexdigest()
    remote_hash=shell(BB+' sha256sum '+shlex.quote(installed),'installed-hash')
    if digest not in remote_hash:
        raise RuntimeError('Rollback APK hash mismatch')
    report['backup']={'apk':str(out/'rollback-player.apk'),'sha256':digest,'original_path':installed}
    backup='/data/local/xiaobai-releases/'+out.name
    shell('set -e; '+BB+' mkdir -p '+shlex.quote(backup)+'; '+BB+' chmod 700 '+shlex.quote(backup)+'; '+BB+' cp '+shlex.quote(installed)+' '+shlex.quote(backup+'/rollback-player.apk')+'; '+BB+' tar -czf '+shlex.quote(backup+'/player-state.tgz')+' -C /data/data/com.xiaobai.player .; '+BB+' chmod 600 '+shlex.quote(backup)+'/*; '+BB+' sha256sum '+shlex.quote(backup)+'/*','device-backup',60)
    run(['adb','-s',SERIAL,'pull',backup+'/player-state.tgz',str(out/'player-state.tgz')],'pull-player-state',60)
    report['backup']['private_state_archive']=str(out/'player-state.tgz')
    report['backup']['state_sha256']=hashlib.sha256((out/'player-state.tgz').read_bytes()).hexdigest()
    report['backup']['remote_directory']=backup
    report['backup']['note']='Live file backup; pre-update force-stop and final snapshot required before migration.'
    shell(BB+' sha256sum /system/etc/install-recovery.sh; '+BB+' cat /system/etc/install-recovery.sh','boot-script')
    shell('dumpsys audio; dumpsys media.audio_flinger','audio-state',35)
    run(['/opt/android-sdk/build-tools/34.0.0/apksigner','verify','--verbose','--print-certs','--min-sdk-version','19',str(out/'rollback-player.apk')],'rollback-signature')
    save()
    print(json.dumps({'release':str(out),'rollback_apk_sha256':digest,'backup_complete':True,'installed':False},ensure_ascii=False))

if __name__=='__main__':
    main()
