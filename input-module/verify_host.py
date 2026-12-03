#!/usr/bin/env python3
"""Targeted host verification: input tests + SDK19 compile/DEX, no APK/device IO."""
import argparse
import hashlib
import json
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'module-api'))
from build_snapshot import InputSnapshot


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', required=True, type=Path)
    parser.add_argument('--sdk', type=Path, default=Path('/opt/android-sdk'))
    args = parser.parse_args()
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=False)
    files = sorted(p for base in ('module-api/src', 'module-api/android-src', 'module-api/aidl',
                                  'offline-core/src', 'input-module/src')
                   for p in (ROOT / base).rglob('*') if p.suffix in ('.java', '.aidl'))
    files += [ROOT / p for p in ('input-module/AndroidManifest.xml', 'offline-core/AndroidManifest.xml',
        'input-module/verify_host.py', 'module-api/build_provider.py', 'module-api/build_snapshot.py',
        'module-api/tests/test_physical_input.py', 'module-api/tests/java/InputTransportHarness.java',
        'tests/test_production_lifecycle.py', 'tests/java/lifecycle/PhysicalInputHarness.java')]
    snap = InputSnapshot(ROOT, out / 'input-snapshot', files)
    results = []

    def run(name, command, tests=False):
        result = subprocess.run(list(map(str, command)), cwd=ROOT, capture_output=True, text=True, timeout=120)
        log = result.stdout + result.stderr
        (out / (name + '.log')).write_text(log)
        item = {'name': name, 'command': list(map(str, command)), 'exit_code': result.returncode,
                'log': name + '.log', 'log_sha256': hashlib.sha256(log.encode()).hexdigest()}
        if tests:
            count = re.search(r'Ran (\d+) tests?', log)
            item['tests'] = int(count[1]) if count else 0
            item['passed'] = len(re.findall(r' \.\.\. ok$', log, re.MULTILINE))
        results.append(item)
        (out / 'commands.json').write_text(json.dumps(results, indent=2) + '\n')
        print(name + ': exit=' + str(result.returncode), flush=True)
        if result.returncode or tests and (not item['tests'] or item['tests'] != item['passed']):
            raise RuntimeError(name + ' failed; inspect ' + item['log'])

    run('input-transport', [sys.executable, '-m', 'unittest', 'discover', '-s', 'module-api/tests',
                           '-p', 'test_physical_input.py', '-v'], True)
    run('core-input', [sys.executable, '-m', 'unittest', 'discover', '-s', 'tests',
                      '-p', 'test_production_lifecycle.py', '-k', 'input', '-v'], True)
    run('shared-binder', [sys.executable, '-m', 'unittest', 'discover', '-s', 'module-api/tests',
                         '-p', 'test_binder_boundary.py', '-v'], True)
    run('architecture', [sys.executable, '-m', 'unittest', 'discover', '-s', 'module-api/tests',
                        '-p', 'test_core_modules.py', '-v'], True)
    tools = args.sdk / 'build-tools/34.0.0'
    jar = args.sdk / 'platforms/android-19/android.jar'
    aidl = snap.destination / 'module-api/aidl'
    generated = out / 'generated'
    run('aidl', [tools / 'aidl', '--lang=java', '--min_sdk_version=19', '-I'+str(aidl),
                 '-p'+str(jar.parent / 'framework.aidl'), '-o'+str(generated), *sorted(aidl.rglob('*.aidl'))])
    artifacts = {}
    for name, base in (('input', 'input-module/src'), ('core', 'offline-core/src')):
        classes = out / name / 'classes'; classes.mkdir(parents=True)
        dex = out / name / 'dex'; dex.mkdir()
        sources = sorted(p for b in ('module-api/src', 'module-api/android-src', base)
                         for p in (snap.destination / b).rglob('*.java')) + sorted(generated.rglob('*.java'))
        run(name+'-javac', ['javac', '-parameters', '-source', '8', '-target', '8',
            '-Xlint:all,-options,-this-escape', '-Werror', '-bootclasspath', jar, '-encoding', 'UTF-8',
            '-d', classes, *sources])
        run(name+'-dex', [tools / 'd8', '--min-api', '19', '--lib', jar, '--output', dex,
                         *sorted(classes.rglob('*.class'))])
        raw = (dex / 'classes.dex').read_bytes()
        assert raw[:8] == b'dex\n035\0'
        checked = raw.replace(b'com.gowild.action.clickUp_action', b'') if name == 'input' else raw
        for value in (b'com.gowild', b'face_gif', b'/dev/tty', b'set_mark', b'Ljava/net/',
                      b'Ljava/lang/ProcessBuilder;', b'Ljava/lang/Runtime;'):
            assert value not in checked, (name, value)
        assert b'com.xiaobai.module.INPUT_V1' in raw
        if name == 'input':
            assert b'android.permission.DEVICE_POWER' in raw
            assert b'com.gowild.action.clickUp_action' in raw
        artifacts[name] = hashlib.sha256(raw).hexdigest()
    snap.verify()
    unchanged = all(hashlib.sha256((ROOT / p).read_bytes()).hexdigest() == h for p, h in snap.source_sha256.items())
    receipt = {'all_passed': unchanged, 'tests': sum(r.get('tests', 0) for r in results),
               'source_unchanged': unchanged, 'source_sha256': snap.source_sha256,
               'dex_sha256': artifacts, 'apk_built': False, 'adb_run': False, 'installed': False,
               'scope': 'input transport, core input, shared Binder boundary, architecture; no full regression'}
    (out / 'results.json').write_text(json.dumps(receipt, indent=2) + '\n')
    if not unchanged:
        raise RuntimeError('Scoped source changed during verification')
    print(json.dumps({k:v for k,v in receipt.items() if k != 'source_sha256'}, indent=2))


if __name__ == '__main__':
    main()
