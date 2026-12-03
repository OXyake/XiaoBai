"""Additional engine boundaries; these execute Java production code, not a Python substitute."""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest
from test_weather_engine import compile_engine, JAR


class EdgeTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory(prefix='weather-edge-')
        cls.classes = Path(cls.tmp.name)
        compile_engine(cls.classes)
        result = subprocess.run(['javac', '-encoding', 'UTF-8', '-cp',
                                 str(cls.classes) + os.pathsep + str(JAR), '-d', str(cls.classes),
                                 str(Path(__file__).with_name('WeatherEdgeHarness.java'))],
                                capture_output=True, text=True, timeout=30)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def scenario(self, name):
        result = subprocess.run(['java', '-cp', str(self.classes) + os.pathsep + str(JAR),
                                 'WeatherEdgeHarness', name], capture_output=True, text=True, timeout=20)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('PASS ' + name, result.stdout)


for name in ('cancel_fresh', 'cancel_geocode', 'cancel_during_geocode', 'cancel_during_forecast',
             'coverage_refresh', 'timezone_mismatch', 'geo_expiry', 'cache_io_failure'):
    setattr(EdgeTests, 'test_' + name, lambda self, name=name: self.scenario(name))


if __name__ == '__main__':
    unittest.main(verbosity=2)
