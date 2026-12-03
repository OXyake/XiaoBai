#!/usr/bin/env python3
"""Back up explicit APKs, preflight storage and journal partial deployments.

Importing this module has no side effects. See docs/deployment-host-recovery.md
for storage estimates and the intentionally manual APK/private-state recovery.
"""
from pathlib import Path
import argparse
import datetime
import hashlib
import json
import os
import re
import shlex
import shutil
import subprocess
import sys
import uuid
import zipfile

SERIAL = '192.168.124.47:5555'
BB = '/system/xbin/busybox'
TOOLS = Path('/opt/android-sdk/build-tools/34.0.0')
PACKAGES = ('com.xiaobai.player', 'com.xiaobai.hardware', 'com.xiaobai.weather',
            'com.xiaobai.input', 'com.xiaobai.core')
MIB = 1024 * 1024
RESERVE = 64 * MIB


def digest(path):
    sha = hashlib.sha256()
    with Path(path).open('rb') as stream:
        for block in iter(lambda: stream.read(MIB), b''):
            sha.update(block)
    return sha.hexdigest()


def parse_df(text):
    """Read exactly one POSIX df -Pk row; unknown units/formats fail closed."""
    lines = [line.split() for line in text.splitlines() if line.strip()]
    if len(lines) != 2 or lines[0][:2] != ['Filesystem', '1024-blocks']:
        raise RuntimeError('Invalid df -Pk output')
    row = lines[1]
    if (len(row) != 6 or not all(re.fullmatch(r'\d+', n) for n in row[1:4])
            or not re.fullmatch(r'\d+%', row[4]) or not row[5].startswith('/')):
        raise RuntimeError('Invalid df -Pk row')
    total, used, available = map(int, row[1:4])
    if total <= 0 or used > total or available > total:
        raise RuntimeError('Invalid filesystem capacity')
    return {'filesystem': row[0], 'mount': row[5], 'free': available * 1024}


def parse_size(text):
    match = re.fullmatch(r'\s*(\d+)(?:[ \t]+[^\r\n]+)?\s*', text)
    if not match:
        raise RuntimeError('Invalid storage size output')
    return int(match.group(1))


def package_path(text):
    lines = [line.strip() for line in text.splitlines() if line.strip()]
    if not lines:
        return None
    if len(lines) != 1 or not re.fullmatch(r'package:/[^\r\n]+\.apk', lines[0]):
        raise RuntimeError('Expected one installed APK path')
    return lines[0][len('package:'):]


def check_hash(text, expected):
    lines = text.strip().splitlines()
    if len(lines) != 1 or not re.fullmatch(r'[0-9a-f]{64}\s+.+', lines[0]) or lines[0].split()[0] != expected:
        raise RuntimeError('APK/state hash mismatch')


def storage_plan(old_apks, state_sizes, candidates):
    # du is an estimate, not a promise about a live application's future writes.
    # Allow tar/gzip metadata and small files; sparse/growing data needs review.
    states = sum(2 * size + MIB for size in state_sizes)
    old = sum(old_apks)
    stage = sum(c['size'] for c in candidates)
    install = sum(c['size'] + 2 * c['unpacked_size'] for c in candidates)
    return {'apk_backup': old, 'state_backup': states, 'stage': stage,
            'install': install, 'reserve': RESERVE}


def main(argv=None):
    parser = argparse.ArgumentParser()
    parser.add_argument('--release', type=Path, required=True)
    parser.add_argument('--install', nargs='*', type=Path)
    parser.add_argument('--packages', nargs='+', choices=PACKAGES,
                        help='Explicit subset to back up and quiesce')
    args = parser.parse_args(argv)
    packages = tuple(pkg for pkg in PACKAGES if not args.packages or pkg in args.packages)
    base = args.release.resolve()
    base.mkdir(parents=True, exist_ok=True)
    base.chmod(0o700)
    stamp = datetime.datetime.now().strftime('%Y%m%d-%H%M%S-') + uuid.uuid4().hex[:12]
    backup = base / ('backup-' + stamp)
    backup.mkdir(mode=0o700)
    remote = '/data/local/xiaobai-releases/' + base.name + '/' + stamp
    # PackageManager needs to traverse APK staging; private snapshots stay 0700.
    stage_dir = '/data/local/tmp/xb-stage-' + stamp
    report = {'at': datetime.datetime.now().astimezone().isoformat(), 'serial': SERIAL,
              'remote_backup': remote, 'status': 'running', 'phase': 'candidates',
              'steps': [], 'backup': [], 'installed': [], 'install_attempts': [],
              'quiesce_attempted': [], 'quiesced': [], 'staged': [], 'cleanup': [],
              'storage_checks': [], 'state_consistency': 'live-provisional'}
    journal = backup / 'journal.json'

    def save():
        temp = journal.with_suffix('.json.tmp')
        fd = os.open(temp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, 'w') as stream:
            json.dump(report, stream, ensure_ascii=False, indent=2)
            stream.write('\n')
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temp, journal)

    def phase(name):
        report['phase'] = name
        save()

    def run(argv, label, timeout=90):
        step = {'label': label, 'status': 'started'}
        report['steps'].append(step)
        save()  # Persist intent before any external command, including pm install.
        try:
            result = subprocess.run(list(map(str, argv)), capture_output=True,
                                    text=True, timeout=timeout)
        except (Exception, KeyboardInterrupt) as exc:
            step.update(status='error', error=type(exc).__name__, detail=str(exc))
            try:
                save()
            except (Exception, KeyboardInterrupt) as journal_error:
                print('Journal save failed: ' + str(journal_error), file=sys.stderr)
            raise
        step.update(status='finished', rc=result.returncode,
                    output=result.stdout + result.stderr)
        save()
        if result.returncode:
            raise RuntimeError(label + ': ' + result.stdout + result.stderr)
        return result.stdout

    def shell(cmd, label, timeout=90):
        wrapped = ('/system/bin/sh -c ' + shlex.quote(cmd) + '; ' + BB
                   + ' printf "\\n__XB_RC_%s\\n" "$?"')
        out = run(['adb', '-s', SERIAL, 'shell', wrapped], label, timeout)
        lines = out.rstrip('\r\n').splitlines()
        if not lines or lines[-1].strip() != '__XB_RC_0':
            raise RuntimeError(label + ': device command failed: ' + out)
        return '\n'.join(lines[:-1]).rstrip('\r\n')

    def signer(path):
        text = run([TOOLS / 'apksigner', 'verify', '--verbose', '--print-certs',
                    '--min-sdk-version', '19', path], 'signer-' + path.name)
        cert = re.search(r'(?m)^Signer #1 certificate SHA-256 digest: ([0-9a-f]{64})\s*$', text)
        if 'Verified using v1 scheme (JAR signing): true' not in text or not cert:
            raise RuntimeError('Missing v1 signature or signer digest')
        return cert.group(1)

    def filesystem(path, label):
        # The per-run directory does not exist at initial preflight. Query its
        # nearest existing ancestor, not a different hard-coded mount point.
        cmd = ('p=' + shlex.quote(path) + '; while [ ! -d "$p" ]; do '
               'p=${p%/*}; [ -n "$p" ] || p=/; done; ' + BB + ' df -Pk "$p"')
        return parse_df(shell(cmd, label))

    def preflight(name, host_bytes, backup_bytes, stage_bytes, install_bytes):
        host = {'free': shutil.disk_usage(backup).free, 'required': host_bytes + RESERVE}
        groups = {}
        for index, (path, needed) in enumerate(((remote, backup_bytes),
                                               (stage_dir, stage_bytes),
                                               ('/data', install_bytes))):
            if not needed:
                continue
            fs = filesystem(path, 'storage-' + name + '-' + str(index))
            group = groups.setdefault(fs['filesystem'], dict(fs, required=RESERVE, paths=[]))
            group['free'] = min(group['free'], fs['free'])
            group['required'] += needed
            group['paths'].append(path)
        check = {'phase': name, 'host': host, 'device': list(groups.values())}
        check['passed'] = all(row['free'] >= row['required'] for row in [host, *groups.values()])
        report['storage_checks'].append(check)
        save()
        if not check['passed']:
            raise RuntimeError('Insufficient storage at ' + name + '; see journal storage_checks')

    candidates = []
    staged = []
    stage_dir_created = False
    failure = None
    try:
        save()
        for apk in args.install or []:
            apk = apk.resolve(strict=True)
            badge = run([TOOLS / 'aapt', 'dump', 'badging', apk], 'badging-' + apk.name)
            match = re.search(r"package: name='([^']+)'", badge)
            if not match or match.group(1) not in packages:
                raise RuntimeError('Candidate not included in backup package selection')
            pkg = match.group(1)
            if any(c['package'] == pkg for c in candidates):
                raise RuntimeError('Duplicate candidate package: ' + pkg)
            with zipfile.ZipFile(apk) as archive:
                unpacked = sum(info.file_size for info in archive.infolist())
            candidates.append({'package': pkg, 'file': str(apk), 'size': apk.stat().st_size,
                               'unpacked_size': unpacked, 'sha256': digest(apk), 'signer': signer(apk)})
        if candidates and len({c['signer'] for c in candidates}) != 1:
            raise RuntimeError('Different signers')
        candidates.sort(key=lambda c: PACKAGES.index(c['package']))
        report['candidates'] = candidates
        phase('inventory')
        inventory = []
        for pkg in packages:
            source = package_path(shell('pm path ' + pkg, 'path-' + pkg))
            if source is None:
                continue
            size = parse_size(shell(BB + ' stat -c %s ' + shlex.quote(source), 'size-' + pkg))
            state = parse_size(shell(BB + ' du -sk ' + shlex.quote('/data/data/' + pkg), 'state-size-' + pkg)) * 1024
            inventory.append({'package': pkg, 'source': source, 'size': size, 'state_size': state})
        report['inventory'] = inventory
        plan = storage_plan([row['size'] for row in inventory],
                            [row['state_size'] for row in inventory], candidates)
        report['storage_plan'] = plan
        phase('preflight')
        preflight('initial', plan['apk_backup'] + plan['state_backup'],
                  plan['apk_backup'] + plan['state_backup'], plan['stage'], plan['install'])
        phase('apk-backup')
        shell(BB + ' mkdir -p ' + shlex.quote(remote) + ' && ' + BB + ' chmod 700 ' + shlex.quote(remote), 'backup-dir')
        for item in inventory:
            pkg, source = item['package'], item['source']
            apk = backup / (pkg + '.apk')
            run(['adb', '-s', SERIAL, 'pull', '-Z', source, apk], 'pull-' + pkg, 300)
            apk.chmod(0o600)
            sha = digest(apk)
            check_hash(shell(BB + ' sha256sum ' + shlex.quote(source), 'readback-' + pkg), sha)
            cert = signer(apk)
            for candidate in candidates:
                if candidate['package'] == pkg and candidate['signer'] != cert:
                    raise RuntimeError('Signer migration needed')
            target = remote + '/' + pkg + '.apk'
            check_hash(shell(BB + ' cp ' + shlex.quote(source) + ' ' + shlex.quote(target)
                             + ' && ' + BB + ' chmod 600 ' + shlex.quote(target)
                             + ' && ' + BB + ' sha256sum ' + shlex.quote(target), 'remote-backup-' + pkg), sha)
            report['backup'].append({'package': pkg, 'local': str(apk), 'remote': target,
                                     'original_path': source, 'sha256': sha, 'signer': cert,
                                     'apk_verified': True, 'state_verified': False})
            save()
        phase('staging')
        if candidates:
            report['stage_directory'] = stage_dir
            shell(BB + ' mkdir ' + shlex.quote(stage_dir), 'stage-dir')
            stage_dir_created = True
            shell(BB + ' chmod 755 ' + shlex.quote(stage_dir), 'stage-dir-mode')
        for candidate in candidates:
            # Recheck frozen input in case it changed since the signature check.
            if digest(candidate['file']) != candidate['sha256']:
                raise RuntimeError('Candidate changed after verification')
            target = stage_dir + '/' + candidate['package'] + '.apk'
            candidate['stage'] = target
            staged.append(target)  # Includes a partially written/failed push.
            report['staged'].append({'path': target, 'verified': False})
            save()
            run(['adb', '-s', SERIAL, 'push', '-Z', candidate['file'], target], 'stage-' + candidate['package'], 300)
            check_hash(shell(BB + ' chmod 644 ' + shlex.quote(target) + ' && ' + BB
                             + ' sha256sum ' + shlex.quote(target), 'stage-hash-' + candidate['package']), candidate['sha256'])
            report['staged'][-1]['verified'] = True
            save()
        preflight('before-quiesce', plan['state_backup'], plan['state_backup'], 0, plan['install'])
        if candidates:
            phase('quiescing')
            report['state_consistency'] = 'partially-quiesced'
            for pkg in reversed(packages):
                report['quiesce_attempted'].append(pkg)
                save()
                shell('am force-stop ' + pkg, 'quiesce-' + pkg)
                report['quiesced'].append(pkg)
                save()
            report['state_consistency'] = 'quiesced'
        phase('state-backup')
        for row in report['backup']:
            pkg = row['package']
            target = remote + '/' + pkg + '-state.tgz'
            local = backup / (pkg + '-state.tgz')
            row.update(state_local=str(local), state_remote=target)
            save()
            shell(BB + ' tar -czf ' + shlex.quote(target) + ' -C ' + shlex.quote('/data/data/' + pkg)
                  + ' . && ' + BB + ' chmod 600 ' + shlex.quote(target), 'state-' + pkg)
            run(['adb', '-s', SERIAL, 'pull', target, local], 'pull-state-' + pkg, 300)
            local.chmod(0o600)
            sha = digest(local)
            check_hash(shell(BB + ' sha256sum ' + shlex.quote(target), 'state-hash-' + pkg), sha)
            row.update(state_sha256=sha, state_verified=True)
            save()
        if candidates:
            preflight('before-install', 0, 0, 0, plan['install'])
        phase('installing')
        for candidate in candidates:
            attempt = {'package': candidate['package'], 'status': 'attempted'}
            report['install_attempts'].append(attempt)
            save()
            out = shell('pm install -r ' + shlex.quote(candidate['stage']), 'install-' + candidate['package'], 180)
            if not re.search(r'(?m)^Success\s*$', out):
                raise RuntimeError('Install failed: ' + out)
            attempt['status'] = 'command-succeeded'
            save()
            installed = package_path(shell('pm path ' + candidate['package'], 'installed-path-' + candidate['package']))
            if installed is None:
                raise RuntimeError('Installed path missing')
            check_hash(shell(BB + ' sha256sum ' + shlex.quote(installed), 'installed-hash-' + candidate['package']), candidate['sha256'])
            candidate.update(installed_path=installed, readback_verified=True)
            report['installed'].append(dict(candidate))
            attempt['status'] = 'verified'
            save()
            print('INSTALLED ' + candidate['package'], flush=True)
        report['status'] = 'cleanup-pending'
    except (Exception, KeyboardInterrupt) as exc:
        failure = exc
        report['status'] = 'failed'
        report['failure'] = {'phase': report['phase'], 'type': type(exc).__name__, 'message': str(exc)}
    finally:
        # Remove only this invocation's candidate files. Never delete snapshots,
        # uninstall a new package, downgrade blindly or auto-start stopped apps.
        for target in reversed(staged):
            cleanup = {'path': target, 'removed': False}
            report['cleanup'].append(cleanup)
            try:
                shell(BB + ' rm -f ' + shlex.quote(target), 'cleanup-' + Path(target).name)
                cleanup['removed'] = True
            except (Exception, KeyboardInterrupt) as exc:
                cleanup['error'] = str(exc)
                if failure is None:
                    failure = exc
                    report['status'] = 'cleanup-failed'
                    report['failure'] = {'phase': 'cleanup', 'type': type(exc).__name__, 'message': str(exc)}
        if stage_dir_created:
            try:
                shell(BB + ' rmdir ' + shlex.quote(stage_dir), 'cleanup-stage-dir')
                report['stage_directory_removed'] = True
            except (Exception, KeyboardInterrupt) as exc:
                report['stage_directory_removed'] = False
                report['stage_directory_cleanup_error'] = str(exc)
                if failure is None:
                    failure = exc
                    report['status'] = 'cleanup-failed'
                    report['failure'] = {'phase': 'cleanup', 'type': type(exc).__name__, 'message': str(exc)}
        rows = {row['package']: row for row in report['backup']}
        # Installation/readback completion is not runtime activation. Even a
        # successful deployment deliberately leaves selected apps stopped.
        report['activation_required'] = bool(report['quiesce_attempted'])
        report['recovery'] = {
            'required': failure is not None and bool(report['quiesce_attempted'] or report['install_attempts']),
            'policy': 'manual-review-no-automatic-downgrade-uninstall-or-start',
            'possibly_stopped': report['quiesce_attempted'],
            'packages': [{'package': attempt['package'], 'install_status': attempt['status'],
                          'backup': rows.get(attempt['package']),
                          'action': 'review-apk-and-private-state' if attempt['package'] in rows else 'review-new-install-no-prior-backup'}
                         for attempt in report['install_attempts']],
            'staging_remaining': [row['path'] for row in report['cleanup'] if not row['removed']],
            'stage_directory_remaining': report.get('stage_directory')
                if not report.get('stage_directory_removed') else None,
        }
        if failure is None:
            report['status'] = 'complete'
        report['finished_at'] = datetime.datetime.now().astimezone().isoformat()
        try:
            save()
        except (Exception, KeyboardInterrupt) as exc:
            print('Journal save failed: ' + str(exc), file=sys.stderr)
            if failure is None:
                failure = exc
        print('JOURNAL ' + str(journal), file=sys.stderr)
    if failure is not None:
        raise failure
    print(json.dumps({'journal': str(journal), 'installed': report['installed'],
                      'backup_count': len(report['backup'])}, indent=2))


if __name__ == '__main__':
    main()
