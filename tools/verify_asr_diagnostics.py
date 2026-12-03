#!/usr/bin/env python3
"""Record focused host-source diagnostics checks; never invokes device tooling."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
SUITES = (
    ('diagnostics', 'tests', 'test_decode_diagnostics.py'),
    ('asr', 'tests', 'test_asr_*.py'),
    ('lifecycle', 'tests', 'test_production_lifecycle.py'),
    ('acceptance-source', 'tests', 'test_device_acceptance*.py'),
    ('runner-mocked', 'tests', 'test_acceptance_runner_failfast.py'),
    ('offline-core', 'offline-core/tests', 'test*.py'),
)


def fingerprints():
    return {str(p.relative_to(ROOT)): hashlib.sha256(p.read_bytes()).hexdigest()
            for folder in ('offline-core', 'tests', 'module-api', 'device/tests', 'tools')
            for p in sorted((ROOT / folder).rglob('*'))
            if p.is_file() and p.suffix in ('.java', '.py', '.cc', '.aidl', '.xml')
            and '__pycache__' not in p.parts}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=False)
    before = fingerprints()
    env = dict(os.environ, XIAOBAI_TEST_APK='0')
    env.pop('XIAOBAI_LIFECYCLE_SOURCE_ROOT', None)
    report = {'scope': 'host-source only; Android/JNI/IPC doubles; API19 compilation',
              'device_contact': False, 'source_sha256': before, 'suites': []}
    for name, folder, pattern in SUITES:
        command = [sys.executable, '-m', 'unittest', 'discover', '-s', folder, '-p', pattern, '-v']
        result = subprocess.run(command, cwd=ROOT, env=env, capture_output=True, text=True, timeout=300)
        log = result.stdout + result.stderr
        (out / (name + '.log')).write_text(log)
        count = re.search(r'^Ran (\d+) tests? in ', log, re.MULTILINE)
        statuses = re.findall(r'\.\.\. (ok|FAIL|ERROR|skipped[^\n]*)$', log, re.MULTILINE)
        item = {'name': name, 'command': command, 'exit': result.returncode,
                'tests': int(count[1]) if count else 0, 'passed': statuses.count('ok'),
                'skipped': sum(s.startswith('skipped') for s in statuses),
                'log_sha256': hashlib.sha256(log.encode()).hexdigest()}
        item['ok'] = result.returncode == 0 and item['tests'] > 0 and item['tests'] == len(statuses)
        report['suites'].append(item)
        (out / 'summary.json').write_text(json.dumps(report, indent=2) + '\n')
        print(json.dumps(item), flush=True)
    report['source_unchanged'] = before == fingerprints()
    report['passed'] = sum(s['passed'] for s in report['suites'])
    report['skipped'] = sum(s['skipped'] for s in report['suites'])
    report['tests'] = sum(s['tests'] for s in report['suites'])
    report['ok'] = report['source_unchanged'] and all(s['ok'] for s in report['suites'])
    (out / 'summary.json').write_text(json.dumps(report, indent=2) + '\n')
    return 0 if report['ok'] else 1


if __name__ == '__main__':
    sys.exit(main())
