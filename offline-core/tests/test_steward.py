"""P3 host suite: real Java policy + production service, mocked Android transport."""
import importlib.util
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
JAR = ROOT / 'weather-module/tests/lib/android-json-0.0.20131108.vaadin1.jar'
CASES = '''parse-chinese parse-period parse-invalid parse-negative parse-relative midnight
create-list-delete capacity durable-restart storage-failure corrupt-store schema due-duplicate
missed grace-boundary audio-unavailable daily-next daily-missed snooze daily-snooze same-time
dismiss hourly-default hourly-once hourly-busy hourly-stale hourly-alarm-priority dnd-boundary
dnd-output goodnight route-gate timezone dst schedule-failure'''.split()
INTEGRATION = '''schedule cancel store-restart corrupt-store receiver boot ring-stop ring-snooze
ring-repeat ring-timeout ring-failure ring-new-command ring-no-asr hourly-busy dnd-duck dnd-wake
stale-audio destroy'''.split()


class StewardTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        original = sys.path[:]
        sys.path.insert(0, str(ROOT / 'tests'))
        try:
            spec = importlib.util.spec_from_file_location('p3_lifecycle', ROOT / 'tests/test_production_lifecycle.py')
            life = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(life)
        finally:
            sys.path[:] = original
        cls.tmp = tempfile.TemporaryDirectory(prefix='p3-steward-')
        cls.addClassCleanup(cls.tmp.cleanup)
        cls.work = Path(cls.tmp.name)
        stubs = {k: v for k, v in life.STUBS.items() if not k.startswith('org/json/')}
        # The production service owns music transport, but music is not P3 behavior.
        stubs['com/xiaobai/core/MusicClient.java'] = '''package com.xiaobai.core;
public class MusicClient {
 public interface Listener {void connected();void unavailable(String r);void result(long t,org.json.JSONObject v);void failed(long t,String r);}
 public final Listener listener;public boolean connected,closed;
 public MusicClient(android.content.Context c,android.os.Handler h,Listener l){listener=l;}
 public boolean connect(){return true;}public boolean ready(){return connected&&!closed;}
 public void query(String k,long t){listener.failed(t,"music_unavailable");}
 public void cancel(){}public void close(){closed=true;}
}'''
        sources = []
        for name, body in stubs.items():
            path = cls.work / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(body)
            sources.append(path)
        sources += [ROOT / p for p in life.PRODUCTION]
        sources += [ROOT / 'tests/java/lifecycle/CoreLifecycleHarness.java']
        sources += [ROOT / 'offline-core/tests' / f for f in ('StewardHarness.java', 'StewardIntegrationHarness.java')]
        result = subprocess.run(['javac', '-encoding', 'UTF-8', '-cp', str(JAR), '-d', str(cls.work), *map(str, sources)],
                                capture_output=True, text=True, timeout=60)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def scenario(self, case, integration=False):
        with tempfile.TemporaryDirectory(prefix='state-', dir=self.work) as private:
            result = subprocess.run(['java', '-ea', '-Djava.io.tmpdir=' + private, '-cp',
                                     str(self.work) + os.pathsep + str(JAR), 'com.xiaobai.core.' +
                                     ('StewardIntegrationHarness' if integration else 'StewardHarness'), case],
                                    capture_output=True, text=True, timeout=15)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn('PASS ' + case, result.stdout)


for case in CASES:
    setattr(StewardTests, 'test_policy_' + case.replace('-', '_'), lambda self, c=case: self.scenario(c))
for case in INTEGRATION:
    setattr(StewardTests, 'test_integration_' + case.replace('-', '_'), lambda self, c=case: self.scenario(c, True))

if __name__ == '__main__':
    unittest.main(verbosity=2)
