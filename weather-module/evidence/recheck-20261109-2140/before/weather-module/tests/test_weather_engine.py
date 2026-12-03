"""Real JVM production-code regression; network smoke test is a separate explicit command."""
from pathlib import Path
import hashlib
import os
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
HERE = Path(__file__).resolve().parent
JAR = HERE / 'lib/android-json-0.0.20131108.vaadin1.jar'
SHA = 'dfb7bae2f404cfe0b72b4d23944698cb716b7665171812a0a4d0f5926c0fac79'


def compile_engine(folder):
    if hashlib.sha256(JAR.read_bytes()).hexdigest() != SHA:
        raise AssertionError('JSON dependency digest mismatch')
    sources = [p for p in (ROOT / 'weather-module/src').rglob('*.java') if p.name != 'WeatherService.java']
    sources += [ROOT / ('module-api/src/com/xiaobai/module/' + name + '.java') for name in ('WeatherContract', 'WeatherDates')]
    sources.append(HERE / 'WeatherHarness.java')
    p = subprocess.run(['javac', '-encoding', 'UTF-8', '-cp', str(JAR), '-d', str(folder), *map(str, sources)],
                       capture_output=True, text=True, timeout=30)
    if p.returncode:
        raise AssertionError(p.stdout + p.stderr)


class EngineTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.scratch = tempfile.TemporaryDirectory(prefix='weather-jvm-')
        cls.folder = Path(cls.scratch.name)
        compile_engine(cls.folder)

    @classmethod
    def tearDownClass(cls):
        cls.scratch.cleanup()

    def scenario(self, name):
        with tempfile.TemporaryDirectory(prefix='weather-cache-') as cache:
            p = subprocess.run(['java', '-cp', str(self.folder) + os.pathsep + str(JAR), 'WeatherHarness', name, cache],
                               capture_output=True, text=True, timeout=20)
            self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
            self.assertIn('PASS ' + name, p.stdout)


for name in ('relative', 'calendar', 'date_invalid', 'multiday', 'fresh', 'force', 'stale', 'rollback',
             'midnight', 'bad_arrays', 'null_temperature', 'null_rain', 'bad_units', 'bad_dates',
             'bad_request', 'date_range', 'geocode', 'corrupt_cache', 'cache_timestamp', 'disk', 'cancel', 'endpoints', 'wmo'):
    setattr(EngineTests, 'test_' + name, lambda self, name=name: self.scenario(name))


if __name__ == '__main__':
    unittest.main(verbosity=2)
