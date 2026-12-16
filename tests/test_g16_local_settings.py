"""G16: compile real Activity + Service + WeatherClient, run Java assertions.

Android UI/Binder/audio/storage are boundary doubles. Storage stages Editor
changes and models Android's memory-before-disk-failure semantics, with a real
host file for persistence across JVMs. No Android/device/public network calls.
"""
import hashlib
import importlib.util
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]


def load(relative, name):
    spec = importlib.util.spec_from_file_location(name, ROOT / relative)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


PREFS = r'''package android.content;
import java.util.*;import java.io.*;
public class SharedPreferences {
 static final Map<String,SharedPreferences> stores=new HashMap<String,SharedPreferences>();
 public static boolean failWrites,throwAfterMemory;
 public static int edits,commits,applies,nonOwnerWrites;
 final Map<String,Object> data=new HashMap<String,Object>();final File file;
 SharedPreferences(String name){file=new File(System.getProperty("g16.prefs"),name+".properties");load();}
 public static SharedPreferences named(String n){if(!stores.containsKey(n))stores.put(n,new SharedPreferences(n));return stores.get(n);}
 public static void reloadDisk(){stores.clear();}
 void load(){if(!file.isFile())return;try{Properties p=new Properties();try(InputStream in=new FileInputStream(file)){p.load(in);}for(String k:p.stringPropertyNames()){String s=p.getProperty(k);data.put(k,s.startsWith("B:")?Boolean.valueOf(s.substring(2)):s.startsWith("I:")?Integer.valueOf(s.substring(2)):s.startsWith("L:")?Long.valueOf(s.substring(2)):s.substring(2));}}catch(IOException e){throw new RuntimeException(e);}}
 public boolean contains(String k){return data.containsKey(k);}
 public String getString(String k,String d){Object o=data.get(k);if(o==null)return d;if(!(o instanceof String))throw new ClassCastException(k);return (String)o;}
 public boolean getBoolean(String k,boolean d){Object o=data.get(k);return o==null?d:(Boolean)o;}
 public int getInt(String k,int d){Object o=data.get(k);return o==null?d:(Integer)o;}
 public long getLong(String k,long d){Object o=data.get(k);return o==null?d:(Long)o;}
 public Map<String,Object> snapshot(){return new HashMap<String,Object>(data);}
 public Editor edit(){edits++;return new Editor();}
 public class Editor {
  final Map<String,Object> pending=new HashMap<String,Object>();
  public Editor putString(String k,String v){pending.put(k,v);return this;}
  public Editor putBoolean(String k,boolean v){pending.put(k,v);return this;}
  public Editor putInt(String k,int v){pending.put(k,v);return this;}
  public Editor putLong(String k,long v){pending.put(k,v);return this;}
  public Editor remove(String k){pending.put(k,null);return this;}
  public void apply(){applies++;commit();}
  public boolean commit(){
   commits++;boolean owner=false;for(StackTraceElement s:Thread.currentThread().getStackTrace())if(s.getClassName().equals("com.xiaobai.core.CoreService"))owner=true;
   if(!owner)nonOwnerWrites++;
   for(Map.Entry<String,Object> e:pending.entrySet())if(e.getValue()==null)data.remove(e.getKey());else data.put(e.getKey(),e.getValue());
   if(throwAfterMemory)throw new IllegalStateException("disk fixture");if(failWrites)return false;
   try{file.getParentFile().mkdirs();Properties p=new Properties();for(Map.Entry<String,Object> e:data.entrySet()){Object v=e.getValue();p.setProperty(e.getKey(),(v instanceof Boolean?"B:":v instanceof Integer?"I:":v instanceof Long?"L:":"S:")+v);}try(OutputStream out=new FileOutputStream(file)){p.store(out,"host prefs");}return true;}catch(IOException e){return false;}
  }
 }
}'''

CASES = (
    'network-mode', 'defaults', 'existing', 'save', 'valid-city', 'clear', 'partial-coordinates', 'invalid-city', 'invalid-zone',
    'malformed', 'false-save', 'false-clear', 'throw-commit', 'owner',
    'destroyed', 'ui-roundtrip', 'ui-status', 'ui-disconnect', 'ui-invalid',
    'ui-false-save', 'ui-false-clear', 'pending', 'query-consumes',
    'query-cleared', 'query-explicit', 'timezone-consumes',
)


class G16LocalSettingsTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        original = sys.path[:]
        sys.path[:0] = [str(ROOT / 'tests'), str(ROOT / 'weather-module/tests')]
        try:
            life = load('tests/test_production_lifecycle.py', 'g16_lifecycle')
            nav = load('tests/test_g16_console_navigation.py', 'g16_nav')
            boundary = load('weather-module/tests/test_weather_boundary.py', 'g16_boundary')
        finally:
            sys.path[:] = original
        cls.jar = life.JSON_JAR
        if hashlib.sha256(cls.jar.read_bytes()).hexdigest() != life.JSON_SHA256:
            raise AssertionError('JSON dependency digest mismatch')
        stubs = {k: v for k, v in life.STUBS.items() if not k.startswith('com/xiaobai/player/')}
        for key, value in nav.FACE_STUBS.items():
            if key.startswith(('android/view/', 'android/widget/', 'android/graphics/')) or key == 'android/app/Activity.java':
                stubs[key] = value
        for key in ('android/content/pm/ApplicationInfo.java', 'android/content/pm/ServiceInfo.java',
                    'android/content/pm/ResolveInfo.java', 'android/content/pm/PackageManager.java',
                    'android/content/ComponentName.java', 'android/content/ServiceConnection.java',
                    'android/os/RemoteException.java', 'com/xiaobai/module/IWeatherEvents.java',
                    'com/xiaobai/module/IWeatherModule.java'):
            stubs[key] = boundary.STUBS[key]
        stubs.pop('com/xiaobai/core/CoreActivity.java')
        stubs.pop('com/xiaobai/core/WeatherClient.java')
        # Use the SDK's compile-time constants, not stale partial framework declarations.
        for key in ('android/os/BatteryManager.java', 'android/media/AudioFormat.java', 'android/media/MediaRecorder.java'):
            stubs.pop(key)
        stubs['android/media/AudioManager.java'] = stubs['android/media/AudioManager.java'].replace(
            'public void setStreamMute(int stream,boolean mute){}',
            'public void setStreamMute(int stream,boolean mute){throw new AssertionError("unexpected audio change");}')
        stubs['android/content/SharedPreferences.java'] = PREFS
        stubs['android/content/Context.java'] = stubs['android/content/Context.java'].replace(
            'return new SharedPreferences();', 'return SharedPreferences.named(n);').replace(
            'startedActivities++;', 'startedActivities++;lastLaunch=i;if(!displayAvailable)throw new IllegalStateException("no display module");').replace(
            'public class Context {', '''public class Context {
 public boolean displayAvailable=true; public Intent lastLaunch;
 public android.content.res.AssetManager getAssets(){throw new AssertionError("unexpected asset access");}
 public static final int BIND_AUTO_CREATE=1; public int binds,unbinds;
 public android.content.pm.PackageManager pm=new android.content.pm.PackageManager();public ServiceConnection connection;
 public android.content.pm.PackageManager getPackageManager(){return pm;}public String getPackageName(){return "core";}
 public boolean bindService(Intent i,ServiceConnection c,int f){binds++;connection=c;return true;}
 public void unbindService(ServiceConnection c){unbinds++;}''')
        # Keep the console launch extras and explicit display target from the navigation fixture.
        stubs['android/content/Intent.java'] = nav.INTENT.replace('public class Intent {', '''public class Intent {
 public static final String ACTION_BATTERY_CHANGED="android.intent.action.BATTERY_CHANGED";
 private String action; public Intent(String a){action=a;} public String getAction(){return action;}
 public Intent setAction(String a){action=a;return this;} public Intent setComponent(ComponentName n){return this;}
 public Intent putExtra(String k,long v){extras.put(k,v);return this;}
 public long getLongExtra(String k,long d){return extras.containsKey(k)?(Long)extras.get(k):d;}''')
        stubs['android/os/Handler.java'] = stubs['android/os/Handler.java'].replace(
            'public class Handler {', 'public class Handler {public Looper getLooper(){return Looper.getMainLooper();}')
        cls.temp = tempfile.TemporaryDirectory(prefix='g16-java-')
        cls.addClassCleanup(cls.temp.cleanup)
        cls.work = Path(cls.temp.name)
        core = ROOT / 'offline-core/src'
        # A subsequent weather query cancels previous output. Isolate its title-file cleanup as in G08.
        title = 'com/xiaobai/core/NowPlaying.java'
        body = (core / title).read_text(encoding='utf-8')
        device_dir = '"/data/local/tmp/xiaobai-now"'
        if body.count(device_dir) != 1:
            raise AssertionError('Cannot isolate production title path')
        stubs[title] = body.replace(device_dir, '"xiaobai-now"')
        sources = []
        for name, body in stubs.items():
            path = cls.work / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(body, encoding='utf-8')
            sources.append(path)
        sources += [core / 'com/xiaobai/core' / name for name in ('CoreActivity.java', 'CoreService.java', 'WeatherClient.java')]
        sources.append(ROOT / 'tests/java/g16/G16SettingsHarness.java')
        # Resolve transitive core classes (KWS, LLM, controller, etc.) from source, not another frozen file list.
        # android.jar is compile-only; no SDK stub or optional provider runs in the JVM.
        sdk = Path(os.environ.get('ANDROID_HOME', '/opt/android-sdk')) / 'platforms/android-19/android.jar'
        command = ['javac', '--release', '8', '-Xlint:-options', '-encoding', 'UTF-8',
                   '-sourcepath', os.pathsep.join(map(str, (core, ROOT / 'module-api/src'))),
                   '-cp', os.pathsep.join(map(str, (cls.jar, sdk))), '-d', str(cls.work), *map(str, sources)]
        result = subprocess.run(command, capture_output=True, text=True, timeout=60)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)
        print('G16 javac --release 8: real CoreActivity/CoreService/WeatherClient compiled', flush=True)

    def scenario(self, name, directory=None):
        path = self.work / (directory or name)
        path.mkdir(exist_ok=True)
        result = subprocess.run([
            'java', '-ea', '-Djava.io.tmpdir=' + str(self.work), '-Dg16.prefs=' + str(path),
            '-cp', str(self.work) + os.pathsep + str(self.jar),
            'com.xiaobai.core.G16SettingsHarness', name,
        ], cwd=path, capture_output=True, text=True, timeout=15)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('PASS ' + name, result.stdout)
        print(result.stdout.strip(), flush=True)

    def test_cross_jvm_persistence(self):
        self.scenario('disk-write', 'restart')
        self.scenario('disk-read', 'restart')
        self.scenario('disk-clear', 'restart')
        self.scenario('disk-cleared', 'restart')


for case in CASES:
    setattr(G16LocalSettingsTests, 'test_' + case.replace('-', '_'),
            lambda self, case=case: self.scenario(case))

if __name__ == '__main__':
    unittest.main(verbosity=2)
