"""Deterministic host interleavings against real ASR service/capture sources."""
import os
from pathlib import Path
import subprocess
import unittest
import test_asr_capture as capture

CASES = ('late-pre-stop', 'weather-first-speech', 'pending-expiry',
         'result-fairness', 'vad-duck-owner', 'read-cancel',
         'worker-age', 'handoff-age', 'pending-replacement-age', 'input-age',
         'result-age-boundary', 'result-age-expired', 'continuous-results',
         'ignored-result-handoff', 'stop-fairness', 'wake-fairness',
         'real-vad-duck', 'old-epoch-duck', 'weather-after-cooldown', 'lock-order')

class AsrTimingTests(capture.AsrCaptureTests):
    @classmethod
    def setUpClass(cls):
        super().setUpClass()
        result = subprocess.run(['javac', '-encoding', 'UTF-8', '-cp', cls.classpath,
                                 '-d', str(cls.work), str(capture.lifecycle.ROOT /
                                 'tests/java/asr-capture/AsrTimingHarness.java')],
                                capture_output=True, text=True, timeout=30)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def run_case(self, case):
        result = subprocess.run(['java', '-Djava.io.tmpdir=' + str(self.work), '-cp', self.classpath,
                                 'com.xiaobai.core.AsrTimingHarness', case],
                                capture_output=True, text=True, timeout=15)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('PASS ' + case, result.stdout)

# Only this suite's scenarios, not inherited capture test entry points.
for name in list(vars(capture.AsrCaptureTests)):
    if name.startswith('test_'):
        setattr(AsrTimingTests, name, None)
for case in CASES:
    def test(self, case=case):
        self.run_case(case)
    setattr(AsrTimingTests, 'test_' + case.replace('-', '_'), test)

if __name__ == '__main__':
    unittest.main(verbosity=2)
