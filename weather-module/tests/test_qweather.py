"""QWeather production code on host fixtures only; no provider network or real credentials."""
from pathlib import Path
import hashlib
import os
import subprocess
import tempfile
import unittest
from test_weather_engine import ROOT, JAR, SHA
from test_weather_boundary import STUBS

HERE = Path(__file__).resolve().parent
SCENARIOS = ('daily', 'geo', 'hourly', 'hour_exact', 'alias', 'hour_rollover', 'hour_probability',
             'hour_bad', 'bad_data', 'cache', 'rollback', 'corrupt_cache', 'disk_failure', 'range',
             'request', 'cancel', 'geo_bad', 'config', 'http_endpoints', 'http_status', 'http_gzip',
             'service', 'ip')


class QWeatherTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if hashlib.sha256(JAR.read_bytes()).hexdigest() != SHA:
            raise AssertionError('JSON dependency digest mismatch')
        cls.tmp = tempfile.TemporaryDirectory(prefix='qweather-host-')
        cls.folder = Path(cls.tmp.name)
        sources = []
        for name, body in STUBS.items():
            p = cls.folder / name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(body)
            sources.append(p)
        sources += list((ROOT / 'weather-module/src').rglob('*.java'))
        sources += [ROOT / ('module-api/src/com/xiaobai/module/' + n + '.java')
                    for n in ('WeatherContract', 'WeatherDates')]
        sources.append(HERE / 'QWeatherHarness.java')
        result = subprocess.run(['javac', '-encoding', 'UTF-8', '-cp', str(JAR), '-d', str(cls.folder),
                                 *map(str, sources)], capture_output=True, text=True, timeout=45)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def scenario(self, name):
        with tempfile.TemporaryDirectory(prefix='qweather-fixture-') as scratch:
            result = subprocess.run(['java', '-cp', str(self.folder) + os.pathsep + str(JAR),
                                     'com.xiaobai.weather.QWeatherHarness', name,
                                     str(HERE / 'fixtures/qweather'), scratch],
                                    capture_output=True, text=True, timeout=20)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn('PASS ' + name, result.stdout)

    def test_android19_compile_and_dex(self):
        sdk = Path('/opt/android-sdk')
        tools = sdk / 'build-tools/34.0.0'
        android = sdk / 'platforms/android-19/android.jar'
        with tempfile.TemporaryDirectory(prefix='qweather-api19-') as scratch:
            work = Path(scratch)
            generated, classes, dex = [work / p for p in ('generated', 'classes', 'dex')]
            for p in (generated, classes, dex):
                p.mkdir()
            aidl = sorted((ROOT / 'module-api/aidl').rglob('IWeather*.aidl'))
            sources = sorted((ROOT / 'weather-module/src').rglob('*.java'))
            sources += [ROOT / ('module-api/src/com/xiaobai/module/' + n + '.java')
                        for n in ('WeatherContract', 'WeatherDates')]
            commands = [[tools / 'aidl', '--lang=java', '--min_sdk_version=19',
                         '-I' + str(ROOT / 'module-api/aidl'),
                         '-p' + str(android.parent / 'framework.aidl'), '-o' + str(generated), *aidl]]
            for command in commands:
                r = subprocess.run(list(map(str, command)), capture_output=True, text=True, timeout=45)
                self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            r = subprocess.run(list(map(str, ['javac', '-source', '8', '-target', '8', '-Xlint:all,-options,-this-escape',
                                             '-Werror', '-encoding', 'UTF-8', '-bootclasspath', android,
                                             '-d', classes, *sources, *generated.rglob('*.java')])),
                               capture_output=True, text=True, timeout=45)
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            r = subprocess.run(list(map(str, [tools / 'd8', '--min-api', '19', '--lib', android, '--output', dex,
                                             *classes.rglob('*.class')])), capture_output=True, text=True, timeout=90)
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            self.assertEqual((dex / 'classes.dex').read_bytes()[:8], b'dex\n035\x00')


for name in SCENARIOS:
    setattr(QWeatherTests, 'test_' + name, lambda self, name=name: self.scenario(name))

if __name__ == '__main__':
    unittest.main(verbosity=2)
