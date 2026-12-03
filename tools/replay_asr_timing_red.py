#!/usr/bin/env python3
"""Replay the five original defects against preserved production source."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
RELEASE = ROOT / 'releases/asr-timing-host-fix'


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=False)
    os.environ['XIAOBAI_LIFECYCLE_SOURCE_ROOT'] = str(RELEASE / 'baseline')
    sys.path.insert(0, str(ROOT / 'tests'))
    import test_asr_capture as capture
    cls = capture.AsrCaptureTests
    rows = []
    try:
        cls.setUpClass()
        command = ['javac', '-encoding', 'UTF-8', '-cp', cls.classpath, '-d', str(cls.work),
                   str(RELEASE / 'red-fixture/AsrTimingHarness.java')]
        compiled = subprocess.run(command, capture_output=True, text=True, timeout=30)
        assert compiled.returncode == 0, compiled.stderr
        cases = {'late-pre-stop': 'pre-stop VAD segment rejected after cooldown',
                 'weather-first-speech': 'first weather speech immediately wipes waiting PCM',
                 'pending-expiry': 'waiting PCM expires while native remains blocked',
                 'result-fairness': 'volume side effect count 1, actual 0',
                 'vad-duck-owner': 'next VAD utterance holds duck after previous ASR completes'}
        for case, marker in cases.items():
            result = subprocess.run(['java', '-Djava.io.tmpdir=' + str(cls.work), '-cp', cls.classpath,
                                     'com.xiaobai.core.AsrTimingHarness', case],
                                    capture_output=True, text=True, timeout=15)
            text = result.stdout + result.stderr
            (args.output / (case+'.log')).write_text(text)
            hit = result.returncode != 0 and marker in text
            rows.append({'case':case, 'expected_failure':hit, 'exit':result.returncode, 'marker':marker})
            assert hit, text
    finally:
        cls.doClassCleanups()
    (args.output / 'summary.json').write_text(json.dumps(rows, indent=2)+'\n')
    print('PASS original defects reproduced: %d/5' % len(rows))

if __name__ == '__main__':
    main()
