#!/usr/bin/env python3
"""Host-only verification. Invoke under flock; mutants live outside production."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
SERVICE = 'offline-core/src/com/xiaobai/core/CoreService.java'
MIC = 'offline-core/src/com/xiaobai/core/MicCapture.java'
MUTANTS = [
    ('relabel-at-enqueue', SERVICE,
     '// Never acquire controller while holding the service monitor.',
     'epoch = captureEpoch; // BUG: relabel delayed PCM at enqueue.', 'late-pre-stop', 'pre-stop VAD segment rejected after cooldown'),
    ('keep-vad-across-epoch', MIC,
     'java.util.Arrays.fill(frame, (short)0); duck(false, vadEpoch); vad.reset();',
     'java.util.Arrays.fill(frame, (short)0); duck(false, vadEpoch);',
     'read-cancel', 'cross-epoch partial VAD is reset before old tail'),
    ('speech-no-invalidation', SERVICE,
     'if (!media) invalidateCapture();', 'if (false) invalidateCapture();',
     'weather-first-speech', 'first weather speech immediately wipes waiting PCM'),
    ('waiting-no-timer', SERVICE,
     'owner.decodeExpired++; owner.clearPendingDecode(); owner.updateDuck();',
     'owner.decodeExpired++; owner.updateDuck();',
     'pending-expiry', 'waiting PCM expires while native remains blocked'),
    ('worker-no-age', SERVICE,
     'revision == currentRevision && fresh(endedAt, SystemClock.elapsedRealtime(), MAX_WAIT_MS)',
     'revision == currentRevision', 'worker-age', 'worker rechecks full queue age'),
    ('result-no-age', SERVICE,
     '&& fresh(result.task.endedAt, SystemClock.elapsedRealtime(), MAX_RESULT_MS)',
     '&& true', 'result-age-expired', 'volume side effect count 0, actual 1'),
    ('pending-starves-result', SERVICE,
     'deliver = !suppressMic() && result.task.epoch == captureEpoch',
     'deliver = pendingDecode == null && !suppressMic() && result.task.epoch == captureEpoch',
     'result-fairness', 'volume side effect count 1, actual 0'),
    ('asr-clears-vad-owner', SERVICE,
     'decodeCompleted++;', 'decodeCompleted++; vadDuck = false;',
     'real-vad-duck', 'real partial B keeps duck after A empty result'),
    ('reverse-lock-order', SERVICE,
     'private void decoded(Decoded result)', 'private synchronized void decoded(Decoded result)',
     'lock-order', 'ASSERT lock-order controller-service deadlock'),
]


def run(command, log, env=None):
    result = subprocess.run(command, cwd=ROOT, env=env, capture_output=True, text=True, timeout=180)
    text = result.stdout + result.stderr
    log.write_text(text)
    return result.returncode, text


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--repeat', type=int, default=5)
    parser.add_argument('--focused-only', action='store_true', help='Use API19 contract instead of asset-dependent offline-core discovery')
    args = parser.parse_args()
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=False)
    sys.path.insert(0, str(ROOT / 'tests'))
    import test_asr_timing as timing
    import test_asr_capture as capture
    import test_production_lifecycle as lifecycle
    sources = {p: (ROOT / p).read_bytes() for p in lifecycle.PRODUCTION}
    hashes = {p: hashlib.sha256(body).hexdigest() for p, body in sources.items()}
    report = {'scope': 'host-only; Android/JNI/IPC doubled; no APK or device',
              'source_sha256': hashes, 'cases': list(timing.CASES), 'runs': [], 'mutants': []}
    for n in range(args.repeat):
        command = [sys.executable, '-m', 'unittest', 'discover', '-s', 'tests', '-p', 'test_asr_*.py', '-v']
        code, text = run(command, out / ('asr-%d.log' % (n+1)))
        count = len(timing.CASES) + len(capture.CASES)
        assert code == 0 and ('Ran %d tests' % count) in text, text
        report['runs'].append({'suite': 'asr', 'round': n+1, 'tests': count, 'exit': code})
    extra_suites = [('lifecycle', 'tests', 'test_production_lifecycle.py')]
    extra_suites.append(('api19', 'offline-core/tests', 'test_android_contract.py') if args.focused_only
                       else ('offline-core', 'offline-core/tests', 'test*.py'))
    for suite, folder, pattern in extra_suites:
        command = [sys.executable, '-m', 'unittest', 'discover', '-s', folder, '-p', pattern, '-v']
        code, text = run(command, out / (suite + '.log'))
        assert code == 0, text
        report['runs'].append({'suite': suite, 'exit': code, 'log': suite + '.log'})
    for name, path, old, new, case, marker in MUTANTS:
        target = out / 'mutants' / name
        for relative, body in sources.items():
            dest = target / relative
            dest.parent.mkdir(parents=True, exist_ok=True)
            if relative == path:
                text = body.decode()
                assert text.count(old) == 1, (name, text.count(old))
                body = text.replace(old, new).encode()
            dest.write_bytes(body)
        env = dict(os.environ, XIAOBAI_LIFECYCLE_SOURCE_ROOT=str(target), PYTHONPATH=str(ROOT / 'tests'))
        command = [sys.executable, '-m', 'unittest', '-v',
                   'test_asr_timing.AsrTimingTests.test_' + case.replace('-', '_')]
        code, text = run(command, target / 'result.log', env)
        killed = code != 0 and marker in text and 'Ran 1 test' in text and 'FAIL: test_' in text
        report['mutants'].append({'name': name, 'path': path, 'case': case, 'marker': marker,
                                  'killed': killed, 'exit': code, 'log': str((target/'result.log').relative_to(out))})
        (out / 'summary.json').write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n')
        assert killed, text
    assert len(report['mutants']) == len(MUTANTS)
    assert all((ROOT / p).read_bytes() == b for p, b in sources.items()), 'production changed during validation'
    report['source_unchanged'] = True
    (out / 'summary.json').write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n')
    print(json.dumps({'asr_cases': len(timing.CASES)+len(capture.CASES), 'new_timing_cases':len(timing.CASES),
                      'repeat': args.repeat, 'mutants_killed':len(report['mutants']), 'output':str(out)}))

if __name__ == '__main__':
    main()
