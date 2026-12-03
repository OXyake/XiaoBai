#!/usr/bin/env python3
"""Seal voice release evidence and source; never include credentials/keystores."""
from pathlib import Path
import difflib
import hashlib
import json
import shutil
import tarfile
import zipfile

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / 'releases/voice-asr-fix'


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    receipt = json.loads((OUT/'candidate/build-receipt.json').read_text())
    apk = OUT/'candidate/xiaobai-voice.apk'
    assert digest(apk) == receipt['sha256']
    for name, expected in receipt['source_sha256'].items():
        assert digest(ROOT/name) == expected, name
    with zipfile.ZipFile(apk) as archive:
        assert archive.testzip() is None
        assert archive.read('classes.dex')[:8] == b'dex\n035\0'
        assert not any('config.json' in name or name.endswith('.keystore') for name in archive.namelist())
    tests = (OUT/'tests-release.log').read_text()
    assert 'Ran 21 tests' in tests and tests.rstrip().endswith('OK')
    mutations = json.loads((OUT/'mutations/summary.json').read_text())
    assert len(mutations) == 6 and all(x['killed_behaviorally'] for x in mutations)
    live = json.loads((OUT/'tests/live-command.json').read_text())
    assert live['returncode'] == 0 and json.loads(live['stdout'])['expected_match']
    source = OUT/'source'
    for directory in ('src', 'libs', 'tests'):
        shutil.copytree(ROOT/'voice-module'/directory, source/'voice-module'/directory,
                        dirs_exist_ok=True, ignore=shutil.ignore_patterns('__pycache__', '*.pyc'))
    for name in ('AndroidManifest.xml', 'build.py', 'README.md'):
        destination = source/'voice-module'/name
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(ROOT/'voice-module'/name, destination)
    aidl = 'module-api/aidl/com/xiaobai/module/IVoiceModule.aidl'
    (source/aidl).parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(ROOT/aidl, source/aidl)
    patch = []
    for old in sorted((OUT/'before').rglob('*')):
        if not old.is_file() or old.suffix == '.apk':
            continue
        relative = old.relative_to(OUT/'before')
        new = ROOT/'voice-module'/relative
        if new.exists():
            patch += difflib.unified_diff(old.read_text().splitlines(True), new.read_text().splitlines(True),
                                          fromfile='a/voice-module/'+str(relative), tofile='b/voice-module/'+str(relative))
    (OUT/'changes.patch').write_text(''.join(patch))
    # Publish the same tested artifact at the conventional module build path.
    for file in (OUT/'candidate').iterdir():
        if file.is_file():
            shutil.copy2(file, ROOT/'voice-module/build'/file.name)
    summary = {'apk_sha256': digest(apk), 'source_hashes_match_receipt': True,
               'apk_zip_and_dex_valid': True, 'tests': 21, 'failures': 0, 'mutants_killed': 6,
               'live_command_expected_match': True, 'device_installed': False,
               'device_asr_action_verified': False}
    (OUT/'verification-summary.json').write_text(json.dumps(summary, indent=2)+'\n')
    hashes = []
    for file in sorted(OUT.rglob('*')):
        if file.is_file() and file.name != 'SHA256SUMS':
            hashes.append(digest(file)+'  '+str(file.relative_to(OUT)))
    (OUT/'SHA256SUMS').write_text('\n'.join(hashes)+'\n')
    package = OUT.with_suffix('.tar.gz')
    with tarfile.open(package, 'w:gz') as archive:
        archive.add(OUT, arcname=OUT.name)
    with tarfile.open(package) as archive:
        members = [m.name for m in archive.getmembers() if m.isfile()]
        assert len(members) == len(hashes) + 1
        assert not any(n.endswith(('/config.json', '.keystore')) for n in members)
    package.with_suffix(package.suffix+'.sha256').write_text(digest(package)+'  '+package.name+'\n')
    print(json.dumps(dict(summary, archive=str(package), archive_sha256=digest(package), files=len(members)), indent=2))

if __name__ == '__main__':
    main()
