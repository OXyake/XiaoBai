"""An empty recognition after a wake must say so — but noise must stay silent.

Only the pure decision function runs here; the play path is exercised on device.
"""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from test_stream_epoch import method

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'src/com/xiaobai/core/CoreService.java'


class EmptyNudgeTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        scratch = os.environ.get('TMPDIR', '/root/.hermes/cache/scratch')
        cls.work = tempfile.TemporaryDirectory(prefix='empty-nudge-', dir=scratch)
        cls.path = Path(cls.work.name)
        body = method(SOURCE.read_text(), 'static boolean shouldNudgeEmpty(')
        harness = '''
package com.xiaobai.core;
public class NudgeProbe {
    BODY
    static void check(boolean ok, String msg) { if (!ok) throw new AssertionError(msg); }
    public static void main(String[] a) {
        // Woken, listening, nobody talking, not already speaking: nudge once.
        check(shouldNudgeEmpty(false, false, true, true, 7L, 0L, 10_000L, 0L), "listening with speech must nudge");
        check(!shouldNudgeEmpty(true, false, true, true, 7L, 0L, 10_000L, 0L), "media playing must not nudge");
        check(!shouldNudgeEmpty(false, true, true, true, 7L, 0L, 10_000L, 0L), "while speaking must not nudge");
        check(!shouldNudgeEmpty(false, false, false, true, 7L, 0L, 10_000L, 0L), "no listening face must stay silent");
        // The reported defect: ambient noise sets the listening face without any wake.
        check(!shouldNudgeEmpty(false, false, true, false, 0L, 0L, 10_000L, 0L), "noise without a wake must stay silent");
        check(!shouldNudgeEmpty(false, false, true, false, 0L, 0L, 10_000L, 0L), "expired window must stay silent");
        // One apology per wake, not one every few seconds inside the same 18 s window.
        check(!shouldNudgeEmpty(false, false, true, true, 7L, 7L, 30_000L, 0L), "must not repeat inside the same wake");
        check(shouldNudgeEmpty(false, false, true, true, 8L, 7L, 30_000L, 0L), "a new wake may nudge again");
        check(!shouldNudgeEmpty(false, false, true, true, 7L, 0L, 10_000L, 8_000L), "must not repeat within the guard");
        check(shouldNudgeEmpty(false, false, true, true, 8L, 0L, 20_000L, 8_000L), "may nudge again later");
        check(shouldNudgeEmpty(false, false, true, true, 7L, 0L, 5_000L, 0L), "first nudge after boot is fine");
        System.out.println("PASS empty-nudge");
    }
}
'''.replace('BODY', body)
        (cls.path / 'NudgeProbe.java').write_text(harness)
        subprocess.run(['javac', '-encoding', 'UTF-8', '-d', str(cls.path), str(cls.path / 'NudgeProbe.java')],
                       capture_output=True, text=True, check=True)

    @classmethod
    def tearDownClass(cls):
        cls.work.cleanup()

    def test_empty_recognition_nudge_decision(self):
        r = subprocess.run(['java', '-cp', str(self.path), 'com.xiaobai.core.NudgeProbe'],
                           capture_output=True, text=True, timeout=20)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)


if __name__ == '__main__':
    unittest.main()
