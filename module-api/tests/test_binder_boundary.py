"""Real local Binder-service lifecycle using deterministic Android doubles."""
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
STUBS = {
'android/content/pm/ApplicationInfo.java': 'package android.content.pm; public class ApplicationInfo {public int uid=100;}',
'android/content/pm/PackageManager.java': 'package android.content.pm; public class PackageManager {public static final int SIGNATURE_MATCH=0;public int checkSignatures(int a,int b){return a==999?-1:0;}}',
'android/content/Intent.java': 'package android.content; public class Intent {private String action;public Intent(String a){action=a;}public String getAction(){return action;}}',
'android/content/Context.java': 'package android.content; public class Context {public void enforceCallingOrSelfPermission(String p,String m){}public android.content.pm.PackageManager getPackageManager(){return new android.content.pm.PackageManager();}public android.content.pm.ApplicationInfo getApplicationInfo(){return new android.content.pm.ApplicationInfo();}}',
'android/app/Service.java': 'package android.app; public class Service extends android.content.Context {public void onCreate(){}public android.os.IBinder onBind(android.content.Intent i){return null;}public void onDestroy(){}}',
'android/os/RemoteException.java': 'package android.os; public class RemoteException extends Exception {private static final long serialVersionUID=1L;}',
'android/os/IBinder.java': 'package android.os; public interface IBinder {interface DeathRecipient{void binderDied();}void linkToDeath(DeathRecipient d,int f)throws RemoteException;boolean unlinkToDeath(DeathRecipient d,int f);}',
'android/os/Binder.java': 'package android.os; public class Binder implements IBinder {public static int uid=100;public static int getCallingUid(){return uid;}public DeathRecipient death;public void linkToDeath(DeathRecipient d,int f)throws RemoteException{death=d;}public boolean unlinkToDeath(DeathRecipient d,int f){death=null;return true;}}',
'android/os/Looper.java': 'package android.os; public class Looper {private static final Looper MAIN=new Looper();public static Looper getMainLooper(){return MAIN;}}',
'android/os/Handler.java': 'package android.os; public class Handler {public static java.util.List<Runnable> queue=new java.util.ArrayList<Runnable>();public Handler(Looper l){}public boolean post(Runnable r){queue.add(r);return true;}public void removeCallbacksAndMessages(Object t){queue.clear();}public static void drain(){while(!queue.isEmpty())queue.remove(0).run();}}',
'android/os/SystemClock.java': 'package android.os; public class SystemClock {public static long time=1000;public static long elapsedRealtime(){return time;}}',
'android/os/ParcelFileDescriptor.java': 'package android.os;public class ParcelFileDescriptor {public static int openCount;public boolean closed;public ParcelFileDescriptor(){openCount++;}public ParcelFileDescriptor dup()throws java.io.IOException{return new ParcelFileDescriptor();}public void close()throws java.io.IOException{if(!closed){closed=true;openCount--;}}}',
'android/os/Bundle.java': '''package android.os;public class Bundle {private final java.util.Map<String,Object> fields=new java.util.HashMap<String,Object>();public Bundle(){}public Bundle(Bundle b){fields.putAll(b.fields);}public int size(){return fields.size();}public boolean hasFileDescriptors(){return false;}public java.util.Set<String> keySet(){return fields.keySet();}public Object get(String k){return fields.get(k);}public void putInt(String k,int v){fields.put(k,v);}public void putLong(String k,long v){fields.put(k,v);}public void putString(String k,String v){fields.put(k,v);}public void putBoolean(String k,boolean v){fields.put(k,v);}public int getInt(String k){return getInt(k,0);}public int getInt(String k,int d){Object v=fields.get(k);return v instanceof Integer?(Integer)v:d;}public long getLong(String k){return getLong(k,0);}public long getLong(String k,long d){Object v=fields.get(k);return v instanceof Long?(Long)v:d;}public String getString(String k){Object v=fields.get(k);return v instanceof String?(String)v:null;}public boolean getBoolean(String k,boolean d){Object v=fields.get(k);return v instanceof Boolean?(Boolean)v:d;}public boolean getBoolean(String k){return getBoolean(k,false);}}''',
'com/xiaobai/module/ILocalEvents.java': 'package com.xiaobai.module;public interface ILocalEvents {android.os.IBinder asBinder();void onEvent(android.os.Bundle event)throws android.os.RemoteException;}',
'com/xiaobai/module/ILocalModule.java': '''package com.xiaobai.module;public interface ILocalModule {int protocolVersion();int capabilities();boolean open(String session,ILocalEvents events);boolean command(android.os.Bundle request,android.os.ParcelFileDescriptor audio);void close(String session);abstract class Stub extends android.os.Binder implements ILocalModule {}}''',
'BoundaryHarness.java': '''import com.xiaobai.module.*;import android.os.*;import java.util.*;
public class BoundaryHarness {
 static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
 static class Client implements ILocalEvents {final Binder binder=new Binder();List<Integer> states=new ArrayList<Integer>();public IBinder asBinder(){return binder;}public void onEvent(Bundle b){states.add(b.getInt("state"));}}
 static class Provider extends LocalModuleService {int resets;List<Long> executed=new ArrayList<Long>();protected String serviceAction(){return LocalProtocol.AUDIO_SERVICE;}protected int moduleCapabilities(){return LocalProtocol.CAP_PLAY;}protected boolean validate(Bundle b,ParcelFileDescriptor fd){return true;}protected void execute(Bundle b,ParcelFileDescriptor fd){executed.add(b.getLong("generation"));publish(b,LocalProtocol.STARTED,"");}protected void resetOutput(){resets++;}}
 static Bundle req(String session,long g,long seq){Bundle b=new Bundle();b.putInt("version",1);b.putString("session",session);b.putLong("generation",g);b.putLong("sequence",seq);b.putString("request_id","r-"+seq);b.putLong("deadline_ms",6000L);b.putInt("op",LocalProtocol.PLAY);return b;}
 public static void main(String[] args){
  Provider p=new Provider();ILocalModule remote=(ILocalModule)p.onBind(new android.content.Intent(LocalProtocol.AUDIO_SERVICE));Client a=new Client();
  check(remote.open("session-a",a),"open signed session");
  check(remote.command(req("session-a",1,1),new ParcelFileDescriptor()),"accepted first fd");
  check(remote.command(req("session-a",2,2),new ParcelFileDescriptor()),"new generation queued");
  Handler.drain();check(p.executed.equals(Arrays.asList(2L)),"queued old output discarded before effects");
  check(ParcelFileDescriptor.openCount==0,"all receiver descriptors closed");
  remote.close("session-a");check(!remote.open("session-b",new Client()),"new owner waits for old engine reset");
  Handler.drain();check(p.resets==1&&remote.open("session-b",new Client()),"reset completes before next owner");
  Binder.uid=999;ParcelFileDescriptor hostile=new ParcelFileDescriptor();try{remote.command(req("session-b",1,1),hostile);throw new AssertionError("wrong signer accepted");}catch(SecurityException ok){}
  check(hostile.closed&&ParcelFileDescriptor.openCount==0,"security rejection closes incoming fd");Binder.uid=100;
  p.onDestroy();System.out.println("PASS local Binder lifecycle");
 }
}'''
}


class BinderBoundaryTests(unittest.TestCase):
    def test_cancel_queue_death_cleanup_and_fd_ownership(self):
        with tempfile.TemporaryDirectory(prefix='xiaobai-binder-boundary-') as folder:
            sources=[]
            for relative,body in STUBS.items():
                file=Path(folder)/relative;file.parent.mkdir(parents=True,exist_ok=True)
                file.write_text(body,encoding='utf-8');sources.append(str(file))
            sources += [str(ROOT/'module-api/android-src/com/xiaobai/module/LocalModuleService.java'),
                        str(ROOT/'module-api/src/com/xiaobai/module/LocalProtocol.java'),
                        str(ROOT/'module-api/src/com/xiaobai/module/CommandGate.java')]
            result=subprocess.run(['javac','-encoding','UTF-8','-d',folder,*sources],capture_output=True,text=True,timeout=30)
            self.assertEqual(result.returncode,0,result.stdout+result.stderr)
            result=subprocess.run(['java','-cp',folder,'BoundaryHarness'],capture_output=True,text=True,timeout=10)
            self.assertEqual(result.returncode,0,result.stdout+result.stderr)
            self.assertIn('PASS local Binder lifecycle',result.stdout)

if __name__=='__main__':
    unittest.main(verbosity=2)
