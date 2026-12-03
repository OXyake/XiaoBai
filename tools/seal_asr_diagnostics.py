#!/usr/bin/env python3
"""Seal host-only diagnostics evidence and reviewable diff, without device tooling."""
import difflib
import hashlib
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'releases/asr-diagnostics-host'


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    baseline = json.loads((OUT / 'baseline-sha256.json').read_text())
    changed = sorted(p for p, digest in baseline.items() if sha(ROOT / p) != digest)
    expected = ['offline-core/src/com/xiaobai/core/CoreService.java',
                'tests/test_device_acceptance_production.py', 'tests/test_production_lifecycle.py']
    assert changed == expected, changed
    additions = ['offline-core/src/com/xiaobai/core/AsrDiagnostics.java',
                 'tests/test_decode_diagnostics.py', 'tests/java/asr-capture/AsrDiagnosticsHarness.java',
                 'tools/verify_asr_diagnostics.py', 'tools/prepare_asr_diagnostics.py',
                 'tools/seal_asr_diagnostics.py', 'docs/asr-diagnostics-host.md']
    patches = []
    for name in changed + additions:
        original = (OUT / 'before' / name).read_text() if name in changed else ''
        current = (ROOT / name).read_text()
        patches.extend(difflib.unified_diff(original.splitlines(True), current.splitlines(True),
                                           fromfile='a/' + name if name in changed else '/dev/null', tofile='b/' + name))
    (OUT / 'changes.patch').write_text(''.join(patches))
    verification = json.loads((OUT / 'verified-release/summary.json').read_text())
    timing = json.loads((OUT / 'timing-release/summary.json').read_text())
    candidate = json.loads((OUT / 'candidate/receipt.json').read_text())
    assert verification['ok'] and verification['passed'] == 266 and verification['skipped'] == 4
    assert len(timing['mutants']) == 9 and all(m['killed'] for m in timing['mutants'])
    for name, digest in verification['source_sha256'].items():
        assert sha(ROOT / name) == digest, name
    for name, digest in candidate['source_sha256'].items():
        assert sha(ROOT / name) == digest and sha(OUT / 'candidate/input-snapshot' / name) == digest, name
    assert not candidate['apk_built'] and not candidate['device_contact']
    protected = ['MicCapture.java', 'PcmVad.java', 'CoreController.java', 'CoreState.java', 'LocalRouter.java', 'NativeAsr.java']
    unchanged = ['offline-core/src/com/xiaobai/core/' + p for p in protected]
    unchanged += ['offline-core/native/native_asr.cc', 'offline-core/AndroidManifest.xml']
    assert all(sha(ROOT / p) == baseline[p] for p in unchanged)
    receipt = {'scope': 'host-only diagnostic delivery; no APK, device or performance claim',
               'changed_existing': changed, 'added': additions,
               'changed_sha256': {p: sha(ROOT / p) for p in changed + additions},
               'protected_unchanged_sha256': {p: sha(ROOT / p) for p in unchanged},
               'verified_tests': verification['tests'], 'passed': verification['passed'],
               'skipped_opt_in_apk': verification['skipped'], 'timing_mutants_killed': 9,
               'candidate_dex_sha256': candidate['dex_sha256'],
               'evidence_sha256': {p: sha(OUT / p) for p in ('changes.patch', 'verified-release/summary.json',
                                     'timing-release/summary.json', 'candidate/receipt.json')},
               'device_contact': False, 'apk_built': False}
    (OUT / 'delivery.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(json.dumps(receipt, indent=2))


if __name__ == '__main__':
    main()
