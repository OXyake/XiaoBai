"""Run the existing real TLS negative controls against the weather TLS implementation."""
import importlib.util
import os
from pathlib import Path
from test_weather_engine import ROOT

spec = importlib.util.spec_from_file_location('weather_tls_controls', ROOT / 'tests/test_verified_tls.py')
controls = importlib.util.module_from_spec(spec)
spec.loader.exec_module(controls)
controls.SOURCE = ROOT / 'weather-module/src/com/xiaobai/weather/WeatherTls.java'
controls.HARNESS = controls.HARNESS.replace('package com.xiaobai.player;', 'package com.xiaobai.weather;').replace('VerifiedTls.', 'WeatherTls.')


class WeatherTlsTests(controls.VerifiedTlsTests):
    def harness_case(self, *args):
        classes = self.compile_module()
        classpath = os.pathsep.join((str(classes), str(controls.WEBSOCKET_JAR)))
        result = controls.run(['java', '-cp', classpath, 'com.xiaobai.weather.VerifiedTlsHarness', *args])
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('PASS|', result.stdout)
        return result.stdout
