#!/usr/bin/env python3
"""Targeted negative controls: every mutant must compile and fail its behavioral test."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
ENGINE = 'voice-module/src/com/xiaobai/voice/XfyunEngine.java'
SERVICE = 'voice-module/src/com/xiaobai/voice/VoiceService.java'
MUTANTS = [
    ('repeat-first-status', ENGINE, 'offset == 0 ? 0 : 1', '0', 'test_01_multi_frame_real_websocket'),
    ('drop-pacing', ENGINE, 'session.latch.await(40, TimeUnit.MILLISECONDS)', 'session.latch.await(0, TimeUnit.MILLISECONDS)', 'test_01_multi_frame_real_websocket'),
    ('partial-on-failure', ENGINE, 'parts.clear();', '// mutant: retain partials', 'test_05_errors_close_timeout_discard_partial'),
    ('disable-cooldown', ENGINE, 'cooldownMs = backoffMs;', 'cooldownMs = 0;', 'test_08_failure_cooldown_and_expiry'),
    ('offline-connects', SERVICE, 'current == null || !networkAvailable()', 'current == null', 'test_09_service_offline_fast_skip'),
    ('exclusive-replacement', ENGINE, 'parts.subMap(start, end + 1).clear()', 'parts.subMap(start, end).clear()', 'test_11_session_aggregation'),
]

def main():
    evidence = ROOT / 'releases/voice-asr-fix/mutations'
    evidence.mkdir(parents=True, exist_ok=True)
    results = []
    for name, source, old, new, test in MUTANTS:
        with tempfile.TemporaryDirectory(prefix='voice-mutant-') as temp:
            work = Path(temp)
            shutil.copytree(ROOT / 'voice-module/src', work / 'voice-module/src')
            shutil.copytree(ROOT / 'voice-module/libs', work / 'voice-module/libs')
            target = work / source
            text = target.read_text()
            assert text.count(old) == 1, name
            text = text.replace(old, new)
            if name == 'partial-on-failure':
                text = text.replace('if (!success) return "";', 'if (!terminal) return "";')
            target.write_text(text)
            env = dict(os.environ, VOICE_SOURCE_ROOT=temp)
            p = subprocess.run(['python3', str(ROOT / 'voice-module/tests/test_voice.py'), 'VoiceTests.' + test], capture_output=True, text=True, env=env, timeout=60)
            output = p.stdout + p.stderr
            (evidence / (name + '.log')).write_text(output)
            killed = p.returncode != 0 and 'FAIL:' in output and 'setUpClass' not in output
            results.append({'mutant': name, 'test': test, 'returncode': p.returncode, 'killed_behaviorally': killed})
    (evidence / 'summary.json').write_text(json.dumps(results, indent=2) + '\n')
    print(json.dumps(results, indent=2))
    assert len(results) == len(MUTANTS) and all(r['killed_behaviorally'] for r in results)

if __name__ == '__main__':
    main()
