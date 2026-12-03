"""Unit tests for P1 Business Closeout:
1. Core music query routing to com.xiaobai.bilimusic
2. Waterfall relay to player (com.xiaobai.player.PLAY) and hardware (104 + gentle_sway / 102 + turn_center)
3. QWeather 2-hour hourly forecast contract alignment & speech synthesis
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


class P1BusinessCloseoutTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        original_path = sys.path[:]
        sys.path[:0] = [str(ROOT / 'tests'), str(ROOT / 'weather-module/tests')]
        try:
            life = load('tests/test_production_lifecycle.py', 'p1_lifecycle_fixtures')
            boundary = load('weather-module/tests/test_weather_boundary.py', 'p1_boundary_fixtures')
        finally:
            sys.path[:] = original_path

        stubs = dict(life.STUBS)
        stubs.pop('com/xiaobai/core/WeatherClient.java', None)
        stubs.pop('com/xiaobai/core/MusicClient.java', None)

        for key in ('android/content/pm/ApplicationInfo.java', 'android/content/pm/ServiceInfo.java',
                    'android/content/pm/ResolveInfo.java',
                    'android/content/ComponentName.java', 'android/content/ServiceConnection.java',
                    'android/os/RemoteException.java', 'com/xiaobai/module/IWeatherEvents.java',
                    'com/xiaobai/module/IWeatherModule.java'):
            stubs[key] = boundary.STUBS[key]

        stubs['android/content/pm/PackageManager.java'] = '''package android.content.pm;
import java.util.*;import android.content.Intent;
public class PackageManager {
 public static final int GET_META_DATA=128, SIGNATURE_MATCH=0;
 public final List<ResolveInfo> matches=new ArrayList<ResolveInfo>();
 public List<ResolveInfo> queryIntentServices(Intent i,int f){
  List<ResolveInfo> filtered = new ArrayList<ResolveInfo>();
  for (ResolveInfo r : matches) {
   if (i != null && i.getAction() != null && r.serviceInfo != null) {
    if (i.getAction().contains("WEATHER") && !r.serviceInfo.name.contains("Weather")) continue;
    if (i.getAction().contains("MUSIC") && !r.serviceInfo.name.contains("Music")) continue;
   }
   filtered.add(r);
  }
  return filtered;
 }
 public int checkSignatures(String a,String b){return SIGNATURE_MATCH;}
}'''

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

        # Provide pure mock stubs for IMusicModule and IMusicEvents matching IWeatherModule pattern
        stubs['com/xiaobai/module/IMusicModule.java'] = '''package com.xiaobai.module;
public interface IMusicModule {
    int protocolVersion() throws android.os.RemoteException;
    boolean query(String id, String keyword, int limit, IMusicEvents events) throws android.os.RemoteException;
    void cancel(String id) throws android.os.RemoteException;
    abstract class Stub extends android.os.Binder implements IMusicModule {
        public static IMusicModule asInterface(android.os.IBinder b) { return (IMusicModule)b; }
    }
}'''
        stubs['com/xiaobai/module/IMusicEvents.java'] = '''package com.xiaobai.module;
public interface IMusicEvents {
    void onResult(String id, String json) throws android.os.RemoteException;
    abstract class Stub extends android.os.Binder implements IMusicEvents {}
}'''

        cls.temp = tempfile.TemporaryDirectory(prefix='core-p1-closeout-')
        cls.addClassCleanup(cls.temp.cleanup)
        cls.work = Path(cls.temp.name)
        sources = []
        for name, body in stubs.items():
            p = cls.work / name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(body, encoding='utf-8')
            sources.append(p)

        sources += [ROOT / p for p in life.PRODUCTION]
        sources += [ROOT / 'offline-core/src/com/xiaobai/core/WeatherClient.java',
                    ROOT / 'offline-core/src/com/xiaobai/core/MusicClient.java',
                    ROOT / 'offline-core/tests/P1BusinessCloseoutHarness.java']
        sources = sorted(set(sources))

        result = subprocess.run(['javac', '-encoding', 'UTF-8', '-cp', str(JAR), '-d', str(cls.work),
                                 *map(str, sources)], capture_output=True, text=True, timeout=60)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def scenario(self, name):
        result = subprocess.run(['java', '-ea', '-Djava.io.tmpdir=' + str(self.work), '-cp',
                                 str(self.work) + os.pathsep + str(JAR),
                                 'com.xiaobai.core.P1BusinessCloseoutHarness', name],
                                capture_output=True, text=True, timeout=15)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('PASS ' + name, result.stdout)


CASES = [
    'motion_control',
    'router_music_query',
    'story_source_relay',
    'music_relay_bili_proxy',
    'music_relay_direct_stream',
    'music_relay_stop_lifecycle',
    'music_relay_completed_lifecycle',
    'music_relay_not_found',
    'qweather_hourly_contract',
    'qweather_hourly_speech_formatting',
]

for case in CASES:
    setattr(P1BusinessCloseoutTests, 'test_' + case,
            lambda self, case=case: self.scenario(case))

if __name__ == '__main__':
    unittest.main(verbosity=2)
