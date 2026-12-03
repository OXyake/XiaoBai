"""Navi-only host regression: real core/IPC client, no device/network/audio IO."""
import os
from pathlib import Path
import subprocess
import unittest

import test_p1_business_closeout as fixtures

ROOT = Path(__file__).resolve().parents[2]
CASES = (
    'route_generic', 'route_named', 'route_sources', 'route_boundaries',
    'route_stories', 'route_legacy', 'service_default', 'natural', 'exclusion', 'pause_resume',
    'paused_completion', 'volume', 'next', 'previous', 'control_completed',
    'stop', 'sleep', 'replace', 'alarm', 'failure', 'rejected', 'stopped',
    'disconnect', 'destroy', 'continuation_stop', 'continuation_timeout',
    'continuation_empty', 'wrong_source', 'missing_source', 'before_started',
    'online_story',
)


class NaviMusicTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        # Reuse only setup; do not inherit/re-run the legacy scenario tests.
        fixtures.P1BusinessCloseoutTests.setUpClass.__func__(cls)
        cls.cp = os.pathsep.join((str(cls.work), str(fixtures.JAR)))
        result = subprocess.run([
            'javac', '-encoding', 'UTF-8', '-cp', cls.cp, '-d', str(cls.work),
            str(ROOT / 'offline-core/tests/NaviMusicHarness.java'),
        ], capture_output=True, text=True, timeout=40)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def scenario(self, name):
        result = subprocess.run([
            'java', '-ea', '-Djava.io.tmpdir=' + str(self.work), '-cp', self.cp,
            'com.xiaobai.core.NaviMusicHarness', name,
        ], capture_output=True, text=True, timeout=20)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('PASS ' + name, result.stdout)


for name in CASES:
    setattr(NaviMusicTests, 'test_' + name,
            lambda self, name=name: self.scenario(name))


if __name__ == '__main__':
    unittest.main(verbosity=2)
