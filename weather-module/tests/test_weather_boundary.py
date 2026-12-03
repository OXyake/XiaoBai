"""Production service/client lifecycle on deterministic Android doubles; not device IPC."""
from pathlib import Path
import importlib.util
import os
import subprocess
import tempfile
import unittest
from test_weather_engine import ROOT, JAR

SPEC = importlib.util.spec_from_file_location('boundary_base', ROOT / 'module-api/tests/test_binder_boundary.py')
BASE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(BASE)
STUBS = {k: v for k, v in BASE.STUBS.items() if k.startswith('android/')}
STUBS.update({
'android/content/pm/ApplicationInfo.java': 'package android.content.pm; public class ApplicationInfo {public int uid=100;public boolean enabled=true;}',
'android/content/pm/ServiceInfo.java': 'package android.content.pm; public class ServiceInfo {public boolean exported=true,enabled=true;public String permission,packageName,name;public android.os.Bundle metaData=new android.os.Bundle();public ApplicationInfo applicationInfo=new ApplicationInfo();}',
'android/content/pm/ResolveInfo.java': 'package android.content.pm; public class ResolveInfo {public ServiceInfo serviceInfo;}',
'android/content/pm/PackageManager.java': '''package android.content.pm; public class PackageManager {
public static final int SIGNATURE_MATCH=0,GET_META_DATA=1;public java.util.List<ResolveInfo> matches=new java.util.ArrayList<ResolveInfo>();
public int checkSignatures(int a,int b){return a==999?-1:0;}public int checkSignatures(String a,String b){return b.equals("bad")?-1:0;}
public java.util.List<ResolveInfo> queryIntentServices(android.content.Intent i,int f){return matches;}}''',
'android/content/ComponentName.java': 'package android.content; public class ComponentName {public ComponentName(String p,String n){}}',
'android/content/ServiceConnection.java': 'package android.content; public interface ServiceConnection {void onServiceConnected(ComponentName n,android.os.IBinder b);void onServiceDisconnected(ComponentName n);}',
'android/content/Intent.java': 'package android.content; public class Intent {private String action;public Intent(String a){action=a;}public String getAction(){return action;}public Intent setComponent(ComponentName n){return this;}}',
'android/content/Context.java': '''package android.content; public class Context {
public static final int BIND_AUTO_CREATE=1;public static java.io.File files;public boolean denied;public int unbinds;
public android.content.pm.PackageManager pm=new android.content.pm.PackageManager();public ServiceConnection connection;
public void enforceCallingOrSelfPermission(String p,String m){if(denied)throw new SecurityException();}
public android.content.pm.PackageManager getPackageManager(){return pm;}public String getPackageName(){return "core";}
public android.content.pm.ApplicationInfo getApplicationInfo(){return new android.content.pm.ApplicationInfo();}
public Context getApplicationContext(){return this;}public java.io.File getFilesDir(){return files;}
public boolean bindService(Intent i,ServiceConnection c,int f){connection=c;return true;}public void unbindService(ServiceConnection c){unbinds++;}}''',
'android/app/Service.java': 'package android.app; public class Service extends android.content.Context {public void onCreate(){}public android.os.IBinder onBind(android.content.Intent i){return null;}public void onDestroy(){}}',
'android/os/Looper.java': '''package android.os; public class Looper {private static final Looper MAIN=new Looper();
public static final Thread OWNER=Thread.currentThread();public static Looper getMainLooper(){return MAIN;}
public static Looper myLooper(){return Thread.currentThread()==OWNER?MAIN:null;}}''',
'android/os/Handler.java': '''package android.os; public class Handler {
public static java.util.List<Runnable> queue=new java.util.ArrayList<Runnable>(),delayed=new java.util.ArrayList<Runnable>();
private final Looper looper;public Handler(Looper l){looper=l;}public Looper getLooper(){return looper;}
public boolean post(Runnable r){synchronized(queue){queue.add(r);}return true;}
public boolean postDelayed(Runnable r,long ms){synchronized(delayed){delayed.add(r);}return true;}
public void removeCallbacks(Runnable r){queue.remove(r);synchronized(delayed){delayed.remove(r);}}
public void removeCallbacksAndMessages(Object t){queue.clear();synchronized(delayed){delayed.clear();}}
public static void drain(){while(!queue.isEmpty())queue.remove(0).run();}
public static void expire(){java.util.List<Runnable> copy; synchronized(delayed){copy=new java.util.ArrayList<Runnable>(delayed);delayed.clear();}for(Runnable r:copy)r.run();}}''',
'com/xiaobai/module/IWeatherEvents.java': '''package com.xiaobai.module; public interface IWeatherEvents {
void onResult(String id,String raw)throws android.os.RemoteException;android.os.IBinder asBinder();
abstract class Stub extends android.os.Binder implements IWeatherEvents {public android.os.IBinder asBinder(){return this;}}}''',
'com/xiaobai/module/IWeatherModule.java': '''package com.xiaobai.module;public interface IWeatherModule {
int protocolVersion()throws android.os.RemoteException;boolean query(String id,String raw,IWeatherEvents cb)throws android.os.RemoteException;void cancel(String id)throws android.os.RemoteException;
abstract class Stub extends android.os.Binder implements IWeatherModule {public static IWeatherModule asInterface(android.os.IBinder b){return (IWeatherModule)b;}}}''',
})


class BoundaryTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory(prefix='weather-boundary-')
        cls.folder = Path(cls.tmp.name)
        sources = []
        for name, body in STUBS.items():
            p = cls.folder / name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(body)
            sources.append(p)
        sources += list((ROOT / 'weather-module/src').rglob('*.java'))
        sources += [ROOT / ('module-api/src/com/xiaobai/module/' + n + '.java') for n in ('WeatherContract', 'WeatherDates')]
        sources += [ROOT / 'offline-core/src/com/xiaobai/core/WeatherClient.java', Path(__file__).with_name('BoundaryHarness.java')]
        p = subprocess.run(['javac', '-encoding', 'UTF-8', '-cp', str(JAR), '-d', str(cls.folder), *map(str, sources)], capture_output=True, text=True, timeout=30)
        if p.returncode:
            raise AssertionError(p.stdout + p.stderr)

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def scenario(self, name):
        with tempfile.TemporaryDirectory(prefix='weather-boundary-disk-') as folder:
            p = subprocess.run(['java', '-cp', str(self.folder) + os.pathsep + str(JAR), 'BoundaryHarness', name, folder], capture_output=True, text=True, timeout=15)
            self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
            self.assertIn('PASS ' + name, p.stdout)


for name in ('discovery', 'replace', 'disconnect', 'timeouts', 'thread', 'malformed', 'service_security', 'service_cancel', 'service_death', 'service_bound', 'service_timeout',
             'date_next_week', 'date_rolling_week', 'date_interval', 'date_absolute_interval',
             'date_range_error', 'date_unsupported', 'date_ambiguous'):
    setattr(BoundaryTests, 'test_' + name, lambda self, name=name: self.scenario(name))
