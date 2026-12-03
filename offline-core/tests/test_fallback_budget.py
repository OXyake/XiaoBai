"""The inline local fallback must not start when its result could never be delivered."""
import hoststubs  # android doubles for the host javac harnesses
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from test_stream_epoch import method

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'src/com/xiaobai/core/CoreService.java'
STATE = ROOT / 'src/com/xiaobai/core/CoreState.java'


class FallbackBudgetTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.work = tempfile.TemporaryDirectory(prefix='fallback-budget-',
            dir=os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))
        cls.path = Path(cls.work.name)
        source = SOURCE.read_text()
        extracted = method(source, 'static boolean decodeFitsBudget(')
        harness = r'''
package com.xiaobai.core;
public class CoreService {
    static final long MAX_RESULT_MS=20000L;
    // The device decodes at roughly 1.6 ms of CPU per audio ms.
    static final double DECODE_MS_PER_AUDIO_MS=1.6;
    METHODS
    static void check(boolean ok,String message){ if(!ok) throw new AssertionError(message); }
    public static void main(String[] args){
        // 5 s of audio at 16 kHz = 80 000 samples -> ~8 s decode. 12 s remain: fits.
        check(decodeFitsBudget(0L,8000L,80000),
              "short utterance with enough budget must still fall back");
        // Same audio, only 4 s of budget left: the decode cannot land before the
        // deadline, so starting it would hold the worker for a stale result.
        check(!decodeFitsBudget(0L,16000L,80000),
              "long utterance past the deadline must skip the fallback");
        // Already past the utterance deadline entirely.
        check(!decodeFitsBudget(0L,20500L,24000),
              "expired utterance must skip the fallback");
        // No audio at all: nothing to decode.
        check(!decodeFitsBudget(0L,0L,0),
              "empty audio must skip the fallback");
        System.out.println("PASS fallback-budget");
    }
}
'''.replace('    METHODS', extracted)
        (cls.path / 'CoreService.java').write_text(harness)
        (cls.path / 'CoreState.java').write_bytes(STATE.read_bytes())
        subprocess.run(['javac','-sourcepath', hoststubs.SOURCEPATH, '-encoding','UTF-8','-d',str(cls.path),
                        str(cls.path/'CoreService.java'),str(cls.path/'CoreState.java')],
                       capture_output=True,text=True,check=True)

    @classmethod
    def tearDownClass(cls):
        cls.work.cleanup()

    def test_fallback_skips_when_the_result_cannot_land_in_time(self):
        result = subprocess.run(['java','-cp',str(self.path),'com.xiaobai.core.CoreService'],
                                capture_output=True,text=True,timeout=20)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)


if __name__ == '__main__':
    unittest.main()
