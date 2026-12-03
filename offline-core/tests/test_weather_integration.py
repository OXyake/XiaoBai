"""Real core/router/controller/WeatherClient; deterministic Android/Binder only.

No device or public weather requests. Existing lifecycle fixtures are copied,
not edited, and their WeatherClient double is replaced with production code.
"""
import importlib.util
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
JAR = ROOT / 'weather-module/tests/lib/android-json-0.0.20131108.vaadin1.jar'


def load(relative, name):
    spec = importlib.util.spec_from_file_location(name, ROOT / relative)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class WeatherIntegrationTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        original_path = sys.path[:]
        sys.path[:0] = [str(ROOT / 'tests'), str(ROOT / 'weather-module/tests')]
        try:
            life = load('tests/test_production_lifecycle.py', 'weather_core_lifecycle_fixtures')
            boundary = load('weather-module/tests/test_weather_boundary.py', 'weather_core_boundary_fixtures')
        finally:
            sys.path[:] = original_path
        stubs = dict(life.STUBS)
        stubs.pop('com/xiaobai/core/WeatherClient.java', None)
        for key in ('android/content/pm/ApplicationInfo.java', 'android/content/pm/ServiceInfo.java',
                    'android/content/pm/ResolveInfo.java', 'android/content/pm/PackageManager.java',
                    'android/content/ComponentName.java', 'android/content/ServiceConnection.java',
                    'android/os/RemoteException.java', 'com/xiaobai/module/IWeatherEvents.java',
                    'com/xiaobai/module/IWeatherModule.java'):
            stubs[key] = boundary.STUBS[key]
        stubs['android/content/Context.java'] = stubs['android/content/Context.java'].replace(
            'public class Context {', '''public class Context {
 public static final int BIND_AUTO_CREATE=1;public int unbinds;
 public android.content.pm.PackageManager pm=new android.content.pm.PackageManager();public ServiceConnection connection;
 public android.content.pm.PackageManager getPackageManager(){return pm;}public String getPackageName(){return "core";}
 public boolean bindService(Intent i,ServiceConnection c,int f){connection=c;return true;}
 public void unbindService(ServiceConnection c){unbinds++;}''')
        stubs['android/content/Intent.java'] = stubs['android/content/Intent.java'].replace(
            'public class Intent {', 'public class Intent {public Intent setComponent(ComponentName n){return this;}')
        stubs['android/os/Handler.java'] = stubs['android/os/Handler.java'].replace(
            'public class Handler {', 'public class Handler {public Looper getLooper(){return Looper.getMainLooper();}')
        if 'boolean contains(' not in stubs['android/content/SharedPreferences.java']:
            stubs['android/content/SharedPreferences.java'] = stubs['android/content/SharedPreferences.java'].replace(
                'public Editor edit()', 'public boolean contains(String k){return data.containsKey(k);}public Editor edit()')
        cls.temp = tempfile.TemporaryDirectory(prefix='core-weather-integration-')
        cls.addClassCleanup(cls.temp.cleanup)
        cls.work = Path(cls.temp.name)
        sources = []
        for name, body in stubs.items():
            p = cls.work / name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(body)
            sources.append(p)
        sources += [ROOT / p for p in life.PRODUCTION]
        sources += [ROOT / 'offline-core/src/com/xiaobai/core/WeatherClient.java',
                    ROOT / 'offline-core/tests/WeatherHourlyIntegrationHarness.java',
                    ROOT / 'offline-core/tests/WeatherIntegrationHarness.java']
        sources += [ROOT / 'weather-module/src/com/xiaobai/weather/WeatherEngine.java',
                    ROOT / 'weather-module/src/com/xiaobai/weather/WeatherBackend.java']
        sources = sorted(set(sources))
        result = subprocess.run(['javac', '-encoding', 'UTF-8', '-cp', str(JAR), '-d', str(cls.work),
                                 *map(str, sources)], capture_output=True, text=True, timeout=45)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def scenario(self, name):
        hourly = name.startswith('hourly:')
        name = name.split(':', 1)[1] if hourly else name
        result = subprocess.run(['java', '-ea', '-Djava.io.tmpdir=' + str(self.work), '-cp',
                                 str(self.work) + os.pathsep + str(JAR),
                                 'com.xiaobai.core.' + ('WeatherHourlyIntegrationHarness' if hourly else 'WeatherIntegrationHarness'), name],
                                capture_output=True, text=True, timeout=10)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('PASS ' + name, result.stdout)


for case in ('auto-today', 'auto-seven', 'auto-stop', 'auto-bad-proof', 'route', 'asr-duplicates', 'asr-negative', 'success', 'seven', 'stale',
             'missing-location', 'configured', 'missing-provider', 'bind-timeout',
             'timeout', 'business-error', 'invalid-result', 'stop-wait', 'new-command',
             'replace-query', 'stop-binding', 'replace-binding', 'destroy', 'audio-loss', 'tts-failure', 'stop-chunks',
             'invalid-date', 'invalid-coordinates', 'explicit-city', 'voice-sleep', 'asr-chain'):
    setattr(WeatherIntegrationTests, 'test_' + case.replace('-', '_'),
            lambda self, case=case: self.scenario(case))


for case in ('success', 'configured', 'explicit', 'auto', 'auto-fallback', 'auto-bad-proof',
             'missing-location', 'stop', 'replace', 'destroy', 'timeout', 'wrong-kind', 'empty',
             'missing-hour', 'mixed', 'bad-time', 'bad-temp', 'bad-rain', 'bad-window', 'stale', 'expired', 'null-rain'):
    setattr(WeatherIntegrationTests, 'test_hourly_' + case.replace('-', '_'),
            lambda self, case=case: self.scenario('hourly:' + case))

if __name__ == '__main__':
    unittest.main(verbosity=2)
