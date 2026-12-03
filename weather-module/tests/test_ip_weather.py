"""Host JVM closed-loop tests. Public network smoke is a separate command."""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest
from test_weather_engine import compile_engine, JAR

CASES = ('configured-fallback', 'fallback-cancel', 'today', 'seven', 'tomorrow', 'timezone', 'midnight', 'cache', 'switch',
         'ip-failure', 'forecast-failure', 'stale', 'rollback', 'bad-ip',
         'bad-request', 'bad-date', 'force', 'cancel-before', 'cancel-ip',
         'cancel-forecast', 'malformed-forecast', 'endpoint')

class IpWeatherTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory(prefix='ip-weather-jvm-')
        cls.addClassCleanup(cls.tmp.cleanup)
        cls.folder = Path(cls.tmp.name)
        compile_engine(cls.folder)
        cls.cp = str(cls.folder) + os.pathsep + str(JAR)
        p = subprocess.run(['javac', '-encoding', 'UTF-8', '-cp', cls.cp, '-d',
                            str(cls.folder), str(Path(__file__).with_name('IpWeatherHarness.java'))],
                           capture_output=True, text=True, timeout=30)
        if p.returncode:
            raise AssertionError(p.stdout + p.stderr)

    def scenario(self, name):
        p = subprocess.run(['java', '-ea', '-cp', self.cp, 'IpWeatherHarness', name],
                           capture_output=True, text=True, timeout=20)
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn('PASS ' + name, p.stdout)

for name in CASES:
    setattr(IpWeatherTests, 'test_' + name.replace('-', '_'),
            lambda self, name=name: self.scenario(name))
