"""Execute production input provider, signed transport and gate on the host."""
from pathlib import Path
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET
from test_binder_boundary import STUBS as BASE

ROOT = Path(__file__).resolve().parents[2]
STUBS = {k: v for k, v in BASE.items() if k != 'BoundaryHarness.java'}
STUBS.update({
'android/content/BroadcastReceiver.java': '''package android.content;public abstract class BroadcastReceiver {public boolean sticky;public boolean isInitialStickyBroadcast(){return sticky;}public abstract void onReceive(Context c,Intent i);}''',
'android/content/IntentFilter.java': 'package android.content;public class IntentFilter {public final String action;public IntentFilter(String a){action=a;}}',
'android/content/ComponentName.java': 'package android.content;public class ComponentName {public ComponentName(String p,String n){}}',
'android/content/ServiceConnection.java': 'package android.content;public interface ServiceConnection {void onServiceConnected(ComponentName c,android.os.IBinder b);void onServiceDisconnected(ComponentName c);}',
'android/content/pm/ServiceInfo.java': 'package android.content.pm;public class ServiceInfo {public boolean enabled=true,exported=true;public String packageName="signed",name="Input",permission=com.xiaobai.module.LocalProtocol.PERMISSION;public ApplicationInfo applicationInfo=new ApplicationInfo();public android.os.Bundle metaData=new android.os.Bundle();}',
'android/content/pm/ResolveInfo.java': 'package android.content.pm;public class ResolveInfo {public ServiceInfo serviceInfo;}',
'android/content/pm/ApplicationInfo.java': 'package android.content.pm;public class ApplicationInfo {public int uid=100;public boolean enabled=true;}',
'android/content/pm/PackageManager.java': '''package android.content.pm;public class PackageManager {public static final int SIGNATURE_MATCH=0,GET_META_DATA=1;public java.util.List<ResolveInfo> matches=new java.util.ArrayList<ResolveInfo>();public int checkSignatures(int a,int b){return a==999?-1:0;}public int checkSignatures(String a,String b){return b.equals("hostile")?-1:0;}public java.util.List<ResolveInfo> queryIntentServices(android.content.Intent i,int f){return matches;}}''',
'android/content/Intent.java': '''package android.content;public class Intent {String action;public Intent(String a){action=a;}public String getAction(){return action;}public Intent setComponent(ComponentName c){return this;}public android.os.Bundle getExtras(){throw new AssertionError("extras read");}}''',
'android/content/Context.java': '''package android.content;
public class Context {
 public static final int BIND_AUTO_CREATE=1;public boolean denyPermission,failRegister;public int unregistered,binds;public android.content.pm.PackageManager packages=new android.content.pm.PackageManager();
 public static class Registration {public BroadcastReceiver r;public String action,permission;Registration(BroadcastReceiver r,String a,String p){this.r=r;action=a;permission=p;}}
 public java.util.List<Registration> registrations=new java.util.ArrayList<Registration>();
 public Intent registerReceiver(BroadcastReceiver r,IntentFilter f,String p,android.os.Handler h){if(failRegister)throw new IllegalStateException();registrations.add(new Registration(r,f.action,p));return null;}
 public void unregisterReceiver(BroadcastReceiver r){for(Registration item:new java.util.ArrayList<Registration>(registrations))if(item.r==r){registrations.remove(item);unregistered++;return;}throw new IllegalArgumentException();}
 public void emit(String action,boolean trusted,boolean sticky){emitPermission(action,trusted?(action.equals(com.xiaobai.module.LocalProtocol.INPUT_WAKE_ACTION)?com.xiaobai.module.LocalProtocol.PERMISSION:"android.permission.DEVICE_POWER"):"",sticky);}
 public void emitPermission(String action,String permission,boolean sticky){for(Registration item:registrations)if(item.action.equals(action)&&(item.permission==null||item.permission.equals(permission))){item.r.sticky=sticky;item.r.onReceive(this,new Intent(action));item.r.sticky=false;}}
 public void enforceCallingOrSelfPermission(String p,String m){if(denyPermission)throw new SecurityException();}
 public android.content.pm.PackageManager getPackageManager(){return packages;}public android.content.pm.ApplicationInfo getApplicationInfo(){return new android.content.pm.ApplicationInfo();}
 public Context getApplicationContext(){return this;}public String getPackageName(){return "core";}public boolean bindService(Intent i,ServiceConnection c,int f){binds++;return true;}public void unbindService(ServiceConnection c){}
}''',
'android/app/Service.java': 'package android.app;public class Service extends android.content.Context {public void onCreate(){}public android.os.IBinder onBind(android.content.Intent i){return null;}public void onDestroy(){}}',
'android/util/Log.java': 'package android.util;public class Log {public static int w(String t,String m){return 0;}}',
'android/os/Handler.java': '''package android.os;public class Handler {public static java.util.List<Runnable> queue=new java.util.ArrayList<Runnable>(),delayed=new java.util.ArrayList<Runnable>();public Handler(Looper l){}public boolean post(Runnable r){queue.add(r);return true;}public boolean postDelayed(Runnable r,long d){delayed.add(r);return true;}public void removeCallbacks(Runnable r){queue.remove(r);delayed.remove(r);}public void removeCallbacksAndMessages(Object t){queue.clear();delayed.clear();}public static void drain(){while(!queue.isEmpty())queue.remove(0).run();}}''',
'com/xiaobai/module/ILocalEvents.java': '''package com.xiaobai.module;public interface ILocalEvents {android.os.IBinder asBinder();void onEvent(android.os.Bundle event)throws android.os.RemoteException;abstract class Stub extends android.os.Binder implements ILocalEvents {public android.os.IBinder asBinder(){return this;}}}''',
'com/xiaobai/module/ILocalModule.java': '''package com.xiaobai.module;public interface ILocalModule {int protocolVersion()throws android.os.RemoteException;int capabilities()throws android.os.RemoteException;boolean open(String session,ILocalEvents events)throws android.os.RemoteException;boolean command(android.os.Bundle request,android.os.ParcelFileDescriptor audio)throws android.os.RemoteException;void close(String session)throws android.os.RemoteException;abstract class Stub extends android.os.Binder implements ILocalModule {public static ILocalModule asInterface(android.os.IBinder b){return (ILocalModule)b;}}}''',
})


class PhysicalInputTransportTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='physical-input-')
        cls.addClassCleanup(cls.temp.cleanup)
        cls.folder = Path(cls.temp.name)
        sources = []
        for relative, body in STUBS.items():
            file = cls.folder / relative
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_text(body)
            sources.append(file)
        sources += [ROOT / p for p in (
            'module-api/src/com/xiaobai/module/LocalProtocol.java',
            'module-api/src/com/xiaobai/module/CommandGate.java',
            'module-api/src/com/xiaobai/module/InputGate.java',
            'module-api/android-src/com/xiaobai/module/LocalModuleService.java',
            'module-api/android-src/com/xiaobai/module/ModuleClient.java',
            'input-module/src/com/xiaobai/input/LocalInputService.java',
            'module-api/tests/java/InputTransportHarness.java')]
        result = subprocess.run(['javac', '-encoding', 'UTF-8', '-d', str(cls.folder), *map(str, sources)],
                                capture_output=True, text=True, timeout=40)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def run_case(self, case):
        result = subprocess.run(['java', '-cp', str(self.folder), 'InputTransportHarness', case],
                                capture_output=True, text=True, timeout=10)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('PASS ' + case, result.stdout)

    def test_manifest_privilege_boundary(self):
        a = '{http://schemas.android.com/apk/res/android}'
        xml = ET.parse(ROOT / 'input-module/AndroidManifest.xml').getroot()
        self.assertEqual({p.get(a+'name') for p in xml.findall('uses-permission')}, {'com.xiaobai.permission.LOCAL_MODULE'})
        service = xml.find('application/service')
        self.assertEqual(service.get(a+'permission'), 'com.xiaobai.permission.LOCAL_MODULE')
        self.assertEqual(service.get(a+'exported'), 'true')
        self.assertEqual(xml.findall('application/receiver'), [])
        self.assertEqual(xml.findall('application/activity'), [])
        source = (ROOT / 'input-module/src/com/xiaobai/input/LocalInputService.java').read_text()
        for forbidden in ('getExtras(', 'sendBroadcast(', 'java.net.', 'Runtime.getRuntime', '/dev/', 'startService('):
            self.assertNotIn(forbidden, source)


for case in ('gate', 'provider-stop', 'provider-wake', 'provider-sticky', 'provider-session',
             'provider-signature', 'provider-destroy', 'provider-register-failure',
             'client-discovery', 'client-session', 'client-bounded', 'client-close'):
    def test(self, case=case):
        self.run_case(case)
    setattr(PhysicalInputTransportTests, 'test_' + case.replace('-', '_'), test)

if __name__ == '__main__':
    unittest.main(verbosity=2)
