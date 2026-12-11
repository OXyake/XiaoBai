"""Idle sleep must save power without ever blanking a busy robot.

The rule is pure Java, so the truth table runs on the host: a song or an open
conversation window always wins over the idle clock.
"""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'src/com/xiaobai/core/PowerPolicy.java'


class PowerPolicyTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        scratch = os.environ.get('TMPDIR', '/root/.hermes/cache/scratch')
        cls.work = tempfile.TemporaryDirectory(prefix='power-policy-', dir=scratch)
        cls.path = Path(cls.work.name)
        body = SOURCE.read_text().replace('package com.xiaobai.core;', '')
        harness = '''
package com.xiaobai.core;
BODY
public class PowerProbe {
    static void check(boolean ok, String msg) { if (!ok) throw new AssertionError(msg); }
    public static void main(String[] a) {
        long idle = PowerPolicy.DEFAULT_IDLE_MS;
        // Silent, idle, enabled: sleep only once the full window has passed.
        check(!PowerPolicy.shouldSleep(0L, 0L, true, false, false, idle), "fresh activity must not sleep");
        check(!PowerPolicy.shouldSleep(idle - 1L, 0L, true, false, false, idle), "one ms early must not sleep");
        check(PowerPolicy.shouldSleep(idle, 0L, true, false, false, idle), "full idle window must sleep");
        // Never sleep over a song or a spoken answer; a paused song may sleep.
        check(!PowerPolicy.shouldSleep(999999L, 0L, true, false, true, idle), "output must not sleep");
        // A paused song is silent: it must not hold the panel awake. Measured 12-11: a paused
        // track left media=true for 46 min and the robot never slept.
        check(PowerPolicy.busy(true, false, false), "playing media is busy");
        check(PowerPolicy.busy(true, true, false) == false, "a paused song is not activity");
        check(PowerPolicy.busy(false, true, true), "pending speech still blocks sleep");
        check(PowerPolicy.busy(true, true, true), "paused song with pending speech still blocks");
        check(PowerPolicy.shouldSleep(999999L, 0L, true, false,
                PowerPolicy.busy(true, true, false), idle), "paused media must let the robot sleep");
        // Disabled listening or an already-dark panel: no repeated work.
        check(!PowerPolicy.shouldSleep(999999L, 0L, false, false, false, idle), "disabled must not sleep");
        check(!PowerPolicy.shouldSleep(999999L, 0L, true, true, false, idle), "already asleep must not re-sleep");
        // A too-short or garbage preference must not blank the panel while thinking.
        check(PowerPolicy.idleMs(0L) == idle, "zero preference must fall back to default");
        check(PowerPolicy.idleMs(5000L) == idle, "five seconds is too short");
        check(PowerPolicy.idleMs(PowerPolicy.MIN_IDLE_MS) == PowerPolicy.MIN_IDLE_MS, "minimum is honoured");
        check(PowerPolicy.idleMs(600000L) == 600000L, "a longer preference is honoured");
        System.out.println("PASS power-policy");
    }
}
'''.replace('BODY', body)
        (cls.path / 'PowerProbe.java').write_text(harness)
        subprocess.run(['javac', '-encoding', 'UTF-8', '-d', str(cls.path), str(cls.path / 'PowerProbe.java')],
                       capture_output=True, text=True, check=True)

    @classmethod
    def tearDownClass(cls):
        cls.work.cleanup()

    def test_idle_sleep_truth_table(self):
        r = subprocess.run(['java', '-cp', str(self.path), 'com.xiaobai.core.PowerProbe'],
                           capture_output=True, text=True, timeout=20)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)


if __name__ == '__main__':
    unittest.main()
