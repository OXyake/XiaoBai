#!/usr/bin/env python3
"""Regression gate for the xiaobai-ai test-repair loop.

The repo is NOT under git, so this script is the only safety net. It keeps a
per-test ledger, a snapshot of every file the loop is allowed to touch, and a
hash manifest of product sources (which the loop must never touch).

Sub-commands
  baseline            run every suite, write ledger + product manifest
  check               run every suite, fail (exit 2) on any regression
  snapshot LABEL      copy the mutable test tree aside before an edit
  restore LABEL       put that copy back (used after a regression)
  src                 verify product sources still match the manifest

Regression = a test that passed at baseline now fails, a module that was fully
green now has any failure/error, or a hard gate (lifecycle suite size + status)
broke. New tests and tests that were already red may change freely.
"""
from __future__ import annotations

import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

REPO = Path('/root/work/xiaobai-ai')
STATE = REPO / '.fixloop'
SUITES = [('tests', 'test_*.py'), ('offline-core/tests', 'test_*.py')]
SNAP_DIRS = ['tests', 'offline-core/tests']
SKIP_DIRS = {'__pycache__', '.fixloop', 'releases', 'build', 'out'}
# Files the loop is forbidden to edit: product sources for the robot runtime.
SOURCE_GLOBS = ['*/src/**/*.java', 'src/**/*.java', '*/module-src/**/*.java',
                'install-recovery.sh', 'device/**/*.sh']
GATES = {
    'tests::test_production_lifecycle': (44, 0),
    'tests::test_player_lifecycle': (8, 0),
}

FAIL_RE = re.compile(r'^(FAIL|ERROR): (\S+) \((.*?)\)', re.M)
LINE_RE = re.compile(r'^(\S+) \(([^)]+)\)(?: \[.*?\])? \.\.\. (ok|FAIL|ERROR|skipped.*|expected failure|unexpected success)$', re.M)
RAN_RE = re.compile(r'^Ran (\d+) tests? in', re.M)
SUM_RE = re.compile(r'^(OK|FAILED.*)$', re.M)


def _run_suite(directory: str, pattern: str) -> dict:
    started = time.time()
    try:
        p = subprocess.run(
            [sys.executable, '-m', 'unittest', 'discover', '-v', '-s', directory, '-p', pattern],
            cwd=str(REPO), capture_output=True, text=True, timeout=900)
        out = p.stdout + p.stderr
        rc = p.returncode
    except subprocess.TimeoutExpired as exc:
        out = (exc.stdout or '') + (exc.stderr or '')
        rc = 124
    ran = RAN_RE.search(out)
    results = {}
    for name, dotted, state in LINE_RE.findall(out):
        module = dotted.split('.')[0]
        key = f'{module}::{name}'
        results[key] = 'OK' if state == 'ok' else ('SKIP' if state.startswith('skipped') else
                                                  ('XF' if 'failure' in state else 'FAIL'))
    # verbose lines are the primary source; the summary lines catch anything the
    # verbose format printed differently (e.g. setUpClass errors).
    for kind, name, dotted in FAIL_RE.findall(out):
        module = dotted.split('(')[0].split('.')[0]
        results[f'{module}::{name}'] = kind
    summary = SUM_RE.findall(out)
    return {
        'dir': directory,
        'rc': rc,
        'ran': int(ran.group(1)) if ran else 0,
        'results': results,
        'summary': summary[-1] if summary else '',
        'seconds': round(time.time() - started, 1),
    }


def collect() -> dict:
    ledger = {}
    detail = {}
    for directory, pattern in SUITES:
        r = _run_suite(directory, pattern)
        label = directory.replace('/', '_')
        detail[label] = {k: v for k, v in r.items() if k != 'results'}
        for key, kind in r['results'].items():
            ledger[f'{label}::{key}'] = kind
        # one entry per module that ran at all, so a green module can be detected
        detail[label]['modules'] = sorted({f'{label}::{k.split("::")[0]}' for k in r['results']})
    return {'when': time.strftime('%Y-%m-%dT%H:%M:%S'), 'ledger': ledger, 'detail': detail}


def module_of(key: str) -> str:
    """ledger keys are <suite>::<module>::<test>"""
    parts = key.split('::')
    return '::'.join(parts[:2])


def is_red(status: str) -> bool:
    return status in ('FAIL', 'ERROR')


def module_reds(ledger: dict) -> dict:
    reds = {}
    for key, status in ledger.items():
        if not is_red(status):
            continue
        mod = module_of(key)
        reds[mod] = reds.get(mod, 0) + 1
    return reds


def src_manifest() -> dict:
    out = {}
    for pattern in SOURCE_GLOBS:
        for path in REPO.glob(pattern):
            if not path.is_file() or any(part in SKIP_DIRS for part in path.parts):
                continue
            out[str(path.relative_to(REPO))] = hashlib.sha256(path.read_bytes()).hexdigest()
    return out


def load(path: Path, default=None):
    if not path.exists():
        return default
    return json.loads(path.read_text())


def write(path: Path, data) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(path.suffix + '.tmp')
    tmp.write_text(json.dumps(data, ensure_ascii=False, indent=1, sort_keys=True))
    tmp.replace(path)


def cmd_baseline() -> int:
    snap = collect()
    snap['src'] = src_manifest()
    write(STATE / 'baseline.json', snap)
    reds = module_reds(snap['ledger'])
    red_total = sum(1 for v in snap['ledger'].values() if is_red(v))
    print(f"baseline: {sum(d['ran'] for d in snap['detail'].values())} tests, "
          f"{red_total} red, {len(reds)} affected modules, "
          f"{len(snap['src'])} product files hashed")
    for label, d in snap['detail'].items():
        print(f"  {label}: rc={d['rc']} ran={d['ran']} {d['summary']} ({d['seconds']}s)")
    return 0


def cmd_check(verbose: bool = True) -> int:
    base = load(STATE / 'baseline.json')
    if base is None:
        print('no baseline.json - run: guard.py baseline')
        return 3
    now = collect()
    base_ledger = base['ledger']
    problems = []

    for key, status in base_ledger.items():
        if not status == 'OK':
            continue
        now_status = now['ledger'].get(key)
        if now_status is None:
            problems.append(f'test disappeared: {key}')
        elif is_red(now_status):
            problems.append(f'green -> {now_status}: {key}')

    base_reds = module_reds(base_ledger)
    base_modules = set()
    for label, d in base['detail'].items():
        for mod in (d.get('modules') or []):
            base_modules.add(mod if '::' in mod else f'{label}::{mod}')
    now_reds = module_reds(now['ledger'])

    for mod in sorted(base_modules):
        if base_reds.get(mod, 0) == 0 and now_reds.get(mod, 0) > 0:
            problems.append(f'module regressed: {mod} 0 -> {now_reds[mod]} red')

    for gate, (_want_ran, want_red) in GATES.items():
        label = gate.split('::')[0]
        ran = now['detail'].get(label, {}).get('ran')
        if ran is None:
            problems.append(f'gate missing suite: {label}')
            continue
        red = sum(1 for k, v in now['ledger'].items() if k.startswith(gate + '::') and is_red(v))
        base_red = sum(1 for k, v in base_ledger.items() if k.startswith(gate + '::') and is_red(v))
        if base_red != want_red:
            problems.append(f'gate {gate}: baseline itself is {base_red} red; rebaseline first')
        elif red != want_red:
            problems.append(f'gate {gate}: expected {want_red} red, got {red}')

    drift = []
    for path, digest in base.get('src', {}).items():
        full = REPO / path
        if not full.exists():
            drift.append(f'product file deleted: {path}')
        elif hashlib.sha256(full.read_bytes()).hexdigest() != digest:
            drift.append(f'product file edited: {path}')

    report = {
        'when': now['when'],
        'problems': problems,
        'src_drift': drift,
        'detail': now['detail'],
        'red_total': sum(1 for v in now['ledger'].values() if is_red(v)),
        'baseline_red_total': sum(1 for v in base_ledger.values() if is_red(v)),
    }
    write(STATE / 'last-check.json', report)

    if verbose:
        for label, d in now['detail'].items():
            print(f"  {label}: rc={d['rc']} ran={d['ran']} {d['summary']} ({d['seconds']}s)")

    blocking = problems + drift
    if blocking:
        print(f'REGRESSION: {len(blocking)} problem(s)')
        for item in blocking[:20]:
            print('  -', item)
        return 2
    print(f'OK: no regression. red {report["baseline_red_total"]} -> {report["red_total"]}')
    return 0


def _snapshot_paths() -> list[Path]:
    files = []
    for rel in SNAP_DIRS:
        root = REPO / rel
        for path in root.rglob('*'):
            if not path.is_file():
                continue
            if any(part in SKIP_DIRS for part in path.parts):
                continue
            if '.bak-' in path.name:
                continue
            files.append(path)
    return files


def cmd_snapshot(label: str) -> int:
    target = STATE / 'snap' / label
    if target.exists():
        print(f'snapshot exists: {target}')
        return 1
    count = 0
    for path in _snapshot_paths():
        dest = target / path.relative_to(REPO)
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(path, dest)
        count += 1
    write(STATE / 'snap' / f'{label}.json', {'when': time.strftime('%Y-%m-%dT%H:%M:%S'), 'files': count})
    print(f'snapshot {label}: {count} files -> {target}')
    return 0


def cmd_restore(label: str) -> int:
    target = STATE / 'snap' / label
    if not target.exists():
        print(f'no such snapshot: {target}')
        return 1
    count = 0
    for path in target.rglob('*'):
        if path.is_file():
            dest = REPO / path.relative_to(target)
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(path, dest)
            count += 1
    print(f'restored {count} files from {label}')
    return 0


def cmd_src(verbose: bool = False) -> int:
    base = load(STATE / 'baseline.json', {}) or {}
    drift = []
    for path, digest in base.get('src', {}).items():
        full = REPO / path
        if not full.exists():
            drift.append(f'deleted: {path}')
        elif hashlib.sha256(full.read_bytes()).hexdigest() != digest:
            drift.append(f'edited: {path}')
    if drift:
        print(f'product source drift: {len(drift)}')
        for item in drift[:20]:
            print('  -', item)
        return 2
    print(f'product sources unchanged ({len(base.get("src", {}))} files)')
    return 0


def main(argv: list[str]) -> int:
    cmd = argv[1] if len(argv) > 1 else 'check'
    if cmd == 'baseline':
        return cmd_baseline()
    if cmd == 'check':
        return cmd_check(verbose='--quiet' not in argv)
    if cmd == 'snapshot':
        return cmd_snapshot(argv[2] if len(argv) > 2 else time.strftime('%Y%m%d-%H%M%S'))
    if cmd == 'restore':
        return cmd_restore(argv[2] if len(argv) > 2 else '')
    if cmd == 'src':
        return cmd_src()
    print(__doc__)
    return 1


if __name__ == '__main__':
    sys.exit(main(sys.argv))
