"""Run production LocalSpeech initialization; only Android/vendor JNI are doubles.

Vendor classes live in a separate JAR loaded through the DexClassLoader double,
not on the application's classpath. No pre-injected synth, device, or real PCM.
The utility double models the unguarded ConnectivityManager query observed in
com/iflytek/cloud/b/c.java:87-98 in the local factory SDK decompilation.
"""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
SOURCE = Path(os.environ.get('XIAOBAI_LOCAL_SPEECH_SOURCE',
    ROOT / 'player/module-src/com/xiaobai/player/LocalSpeech.java'))
STUBS = {
    'android/content/Context.java': '''package android.content;
public class Context {
 public static final int MODE_PRIVATE=0;public static final String CONNECTIVITY_SERVICE="connectivity";
 public static int realNetworkLookups,registers,unregisters;
 public Context getApplicationContext(){return this;}
 public Object getSystemService(String name){if(CONNECTIVITY_SERVICE.equals(name)){realNetworkLookups++;return new android.net.ConnectivityManager(null);}return "delegated:"+name;}
 public ClassLoader getClassLoader(){return getClass().getClassLoader();}
 public android.content.pm.PackageManager getPackageManager(){return new android.content.pm.PackageManager();}
 public java.io.File getDir(String name,int mode){java.io.File f=new java.io.File(System.getProperty("fixture.root"),name);f.mkdirs();return f;}
 public java.io.File getCacheDir(){return getDir("cache",0);}
 public Intent registerReceiver(BroadcastReceiver r,IntentFilter f){registers++;return null;}
 public Intent registerReceiver(BroadcastReceiver r,IntentFilter f,String p,android.os.Handler h){registers++;return null;}
 public void unregisterReceiver(BroadcastReceiver r){unregisters++;throw new IllegalArgumentException("not registered");}
}''',
    'android/content/ContextWrapper.java': '''package android.content;
public class ContextWrapper extends Context {private final Context base;public ContextWrapper(Context c){base=c;}
 public Context getApplicationContext(){return base.getApplicationContext();}public Object getSystemService(String n){return base.getSystemService(n);}
 public ClassLoader getClassLoader(){return base.getClassLoader();}public android.content.pm.PackageManager getPackageManager(){return base.getPackageManager();}
 public java.io.File getDir(String n,int m){return base.getDir(n,m);}public java.io.File getCacheDir(){return base.getCacheDir();}
 public Intent registerReceiver(BroadcastReceiver r,IntentFilter f){return base.registerReceiver(r,f);}
 public Intent registerReceiver(BroadcastReceiver r,IntentFilter f,String p,android.os.Handler h){return base.registerReceiver(r,f,p,h);}
 public void unregisterReceiver(BroadcastReceiver r){base.unregisterReceiver(r);}
}''',
    'android/content/Intent.java': 'package android.content;public class Intent {}',
    'android/content/IntentFilter.java': 'package android.content;public class IntentFilter {}',
    'android/content/BroadcastReceiver.java': 'package android.content;public class BroadcastReceiver {}',
    'android/content/pm/ApplicationInfo.java': 'package android.content.pm;public class ApplicationInfo {public String sourceDir,nativeLibraryDir;}',
    'android/content/pm/PackageManager.java': '''package android.content.pm;
public class PackageManager {public ApplicationInfo getApplicationInfo(String p,int f)throws Exception {
 if(!p.equals("com.gowild.voiceserver.man"))throw new AssertionError("package");
 if(Boolean.getBoolean("missing.package"))throw new Exception("package missing");
 ApplicationInfo a=new ApplicationInfo();a.sourceDir=System.getProperty("vendor.jar");a.nativeLibraryDir=System.getProperty("fixture.root")+"/native";return a;
}}''',
    'android/net/NetworkInfo.java': 'package android.net;public class NetworkInfo {}',
    'android/net/IConnectivityManager.java': '''package android.net;public interface IConnectivityManager {
 NetworkInfo getActiveNetworkInfo();NetworkInfo[] getAllNetworkInfo();NetworkInfo getNetworkInfo(int type);boolean setRadio(int type,boolean on);
}''',
    'android/net/ConnectivityManager.java': '''package android.net;public class ConnectivityManager {
 private final IConnectivityManager service;public ConnectivityManager(IConnectivityManager s){service=s;}
 public NetworkInfo getActiveNetworkInfo(){if(service==null)throw new SecurityException("ACCESS_NETWORK_STATE");return service.getActiveNetworkInfo();}
 public NetworkInfo[] getAllNetworkInfo(){return service.getAllNetworkInfo();}public NetworkInfo getNetworkInfo(int n){return service.getNetworkInfo(n);}
 public boolean setRadio(int type,boolean on){return service.setRadio(type,on);}
}''',
    'android/os/Handler.java': '''package android.os;import java.util.*;
public class Handler {
 private final List<Runnable> now=new ArrayList<Runnable>(),later=new ArrayList<Runnable>();
 public boolean post(Runnable r){now.add(r);return true;}public boolean postDelayed(Runnable r,long ms){later.add(r);return true;}
 public void removeCallbacks(Runnable r){now.remove(r);later.remove(r);}public int pending(){return later.size();}
 public void drain(){while(!now.isEmpty())now.remove(0).run();}public void expire(){List<Runnable> copy=new ArrayList<Runnable>(later);later.clear();for(Runnable r:copy)r.run();drain();}
}''',
    'android/util/Log.java': '''package android.util;import java.util.*;public class Log {
 public static final List<String> entries=new ArrayList<String>();
 public static int e(String t,String m){entries.add(m);return 0;}public static int w(String t,String m){entries.add(m);return 0;}
 public static int i(String t,String m){entries.add(m);return 0;}
}''',
    'dalvik/system/DexClassLoader.java': '''package dalvik.system;public class DexClassLoader extends java.net.URLClassLoader {
 public static int created;public static DexClassLoader latest;
 public DexClassLoader(String apk,String opt,String lib,ClassLoader parent)throws java.net.MalformedURLException {
 super(new java.net.URL[]{new java.io.File(apk).toURI().toURL()},parent);latest=this;created++;
 if(!lib.equals(System.getProperty("fixture.root")+"/native"))throw new AssertionError("native path");
 if(!new java.io.File(opt).isDirectory())throw new AssertionError("private dex dir");
 }
}''',
}
VENDOR = {
    'com/iflytek/cloud/InitListener.java': 'package com.iflytek.cloud;public interface InitListener {void onInit(int code);}',
    'com/iflytek/cloud/SynthesizerListener.java': 'package com.iflytek.cloud;public interface SynthesizerListener {void onCompleted(SpeechError error);}',
    'com/iflytek/cloud/SpeechError.java': 'package com.iflytek.cloud;public class SpeechError {public int getErrorCode(){return 24006;}}',
    'com/iflytek/msc/MSC.java': '''package com.iflytek.msc;public class MSC {
 public static boolean isLoaded(){return !Boolean.getBoolean("native.missing");}
}''',
    'com/iflytek/cloud/SpeechUtility.java': '''package com.iflytek.cloud;
import android.content.*;import android.net.*;
public class SpeechUtility {
 public static int calls;public static Context context;private static SpeechUtility instance;
 public static SpeechUtility createUtility(Context c,String params){calls++;context=c;
 if(instance!=null)return instance;
 if(!params.contains("engine_mode=msc")||!params.contains("force_login=true"))throw new AssertionError("MSC process setup");
 // Same unguarded dereference as the factory SDK, before its native login.
 ConnectivityManager manager=(ConnectivityManager)c.getApplicationContext().getSystemService("connectivity");
 if(manager.getActiveNetworkInfo()!=null)throw new AssertionError("must be offline");
 if(manager.getAllNetworkInfo().length!=0||manager.getNetworkInfo(1)!=null)throw new AssertionError("offline queries");
 if(c.getApplicationContext()!=c)throw new AssertionError("context identity");
 if(!"delegated:audio".equals(c.getSystemService("audio")))throw new AssertionError("unrelated service delegation");
 if(Boolean.getBoolean("utility.null"))return null;
 if(Boolean.getBoolean("utility.linkage"))throw new UnsatisfiedLinkError("native fixture failure");
 BroadcastReceiver r=new BroadcastReceiver();IntentFilter f=new IntentFilter();
 c.registerReceiver(r,f);c.registerReceiver(r,f,null,new android.os.Handler());c.unregisterReceiver(r);
 instance=new SpeechUtility();return instance;
 }
}''',
    'com/iflytek/cloud/SpeechSynthesizer.java': '''package com.iflytek.cloud;
import java.util.*;import java.io.*;
public class SpeechSynthesizer {
 public static SpeechSynthesizer instance;public static int creates,destroys,stops,renders;public static final List<SynthesizerListener> listeners=new ArrayList<SynthesizerListener>();
 public static final List<String> paths=new ArrayList<String>();public final Map<String,String> params=new HashMap<String,String>();
 public static SpeechSynthesizer createSynthesizer(android.content.Context c,InitListener l){creates++;if(Boolean.getBoolean("synth.null"))return null;if(instance==null)instance=new SpeechSynthesizer();return instance;}
 public boolean setParameter(String k,String v){params.put(k,v);return !k.equals(System.getProperty("reject.parameter"));}
 public int synthesizeToUri(String text,String path,SynthesizerListener listener)throws Exception {
 renders++;if(!"local".equals(params.get("engine_type"))||!"xiaocao".equals(params.get("voice_name"))||!"neutral".equals(params.get("emot"))||!"wav".equals(params.get("audio_format"))||!"false".equals(params.get("request_audio_focus")))throw new AssertionError("local-only params");
 for(String res:params.get("tts_res_path").split(";")){String[] p=res.split("\\\\|");if(!"fo".equals(p[0])||!"0".equals(p[2])||new File(p[1]).length()!=Long.parseLong(p[3]))throw new AssertionError("resources");}
 if(!new File(path).getParentFile().getName().equals("cache"))throw new AssertionError("private cache");
 listener.hashCode();if(!listener.equals(listener)||listener.equals(null)||listener.toString()==null)throw new AssertionError("proxy object methods");
 listeners.add(listener);paths.add(path);
 if(Boolean.getBoolean("render.linkage"))throw new UnsatisfiedLinkError("render fixture");
 if(Boolean.getBoolean("render.error"))return 24006;
 if(Boolean.getBoolean("render.inline"))complete(listeners.size()-1,0);
 return 0;
 }
 public static void complete(int index,int error)throws Exception {if(error==0){try(FileOutputStream f=new FileOutputStream(paths.get(index))){f.write(new byte[100]);}}listeners.get(index).onCompleted(error==0?null:new SpeechError());}
 public static void invalid(int index)throws Exception {try(FileOutputStream f=new FileOutputStream(paths.get(index))){f.write(new byte[44]);}listeners.get(index).onCompleted(null);}
 public void stopSpeaking(){stops++;if(Boolean.getBoolean("stop.linkage"))throw new UnsatisfiedLinkError("stop fixture");}
 public boolean destroy(){destroys++;instance=null;return true;}
}''',
}
HARNESS = r'''package com.xiaobai.player;
import android.content.Context;import android.os.Handler;import java.io.*;import java.lang.reflect.*;import java.util.*;
public class LocalSpeechHarness {
 static class Result implements LocalSpeech.Callback {int ready,failed;long token;File wav;public void ready(File f,long t){ready++;token=t;wav=f;}public void failed(long t){failed++;token=t;}}
 static void check(boolean ok,String msg){if(!ok)throw new AssertionError(msg);}
 static Class<?> vendor(String name)throws Exception{return dalvik.system.DexClassLoader.latest.loadClass("com.iflytek.cloud."+name);}
 static int count(String name)throws Exception{return vendor("SpeechSynthesizer").getField(name).getInt(null);}
 static void complete(int index,int error)throws Exception{vendor("SpeechSynthesizer").getMethod("complete",int.class,int.class).invoke(null,index,error);}
 static void log(String part){check(android.util.Log.entries.toString().contains(part),"missing diagnostic "+part+": "+android.util.Log.entries);}
 static LocalSpeech create(Context c,Handler h,File common,File voice)throws Exception {
 try{Constructor<LocalSpeech> constructor=LocalSpeech.class.getDeclaredConstructor(Context.class,Handler.class,File.class,File.class);constructor.setAccessible(true);return constructor.newInstance(c,h,common,voice);}
 catch(NoSuchMethodException original){return new LocalSpeech(c,h);}
 }
 public static void main(String[] args)throws Exception {
 String mode=args[0];Context context=new Context();Handler h=new Handler();File root=new File(System.getProperty("fixture.root"));
 File common=new File(root,"common.jet"),voice=new File(root,"xiaocaoNeutral.jet");
 try(FileOutputStream f=new FileOutputStream(common)){f.write(new byte[10]);}try(FileOutputStream f=new FileOutputStream(voice)){f.write(new byte[20]);}
 LocalSpeech speech=create(context,h,common,voice);Result a=new Result();
 if(mode.equals("context-query")){Field field=LocalSpeech.class.getDeclaredField("context");field.setAccessible(true);Context sdk=(Context)field.get(speech);android.net.ConnectivityManager manager=(android.net.ConnectivityManager)sdk.getApplicationContext().getSystemService("connectivity");check(manager.getActiveNetworkInfo()==null,"offline query");check(Context.realNetworkLookups==0,"no real service query");return;}
 if(mode.equals("resources")){voice.delete();speech.render("动态天气",9,a);check(a.failed==1&&dalvik.system.DexClassLoader.created==0,"missing resources fail before loader");return;}
 if(mode.equals("package")){System.setProperty("missing.package","true");speech.render("动态天气",9,a);check(a.failed==1&&dalvik.system.DexClassLoader.created==0,"missing package");return;}
 if(mode.equals("invalid-text")){speech.render("   ",9,a);check(a.failed==1&&dalvik.system.DexClassLoader.created==0,"blank text");return;}
 if(mode.equals("null-utility"))System.setProperty("utility.null","true");
 if(mode.equals("utility-linkage"))System.setProperty("utility.linkage","true");
 if(mode.equals("missing-native"))System.setProperty("native.missing","true");
 if(mode.equals("null-synth"))System.setProperty("synth.null","true");
 if(mode.equals("parameter"))System.setProperty("reject.parameter","engine_type");
 if(mode.equals("render-error"))System.setProperty("render.error","true");
 if(mode.equals("render-linkage"))System.setProperty("render.linkage","true");
 if(mode.equals("inline"))System.setProperty("render.inline","true");
 speech.render("动态天气：今天二十三度。",9,a);h.drain();
 if(mode.equals("null-utility")||mode.equals("utility-linkage")||mode.equals("missing-native")||mode.equals("null-synth")||mode.equals("parameter")){
 check(a.failed==1&&a.ready==0&&h.pending()==0,"init failure exactly once");check(count("renders")==0,"no render after failed init");
 if(mode.equals("utility-linkage"))log("UnsatisfiedLinkError");
 if(mode.equals("parameter"))check(count("destroys")==1,"partial synth cleanup");
 if(mode.equals("missing-native")){log("stage=native");return;}
 System.clearProperty("utility.null");System.clearProperty("utility.linkage");System.clearProperty("native.missing");System.clearProperty("synth.null");System.clearProperty("reject.parameter");
 Result b=new Result();speech.render("修复条件后的下一轮",9,b);check(count("renders")==1,"retry enters real init/render");check(dalvik.system.DexClassLoader.created==1,"retry preserves JNI classloader identity");complete(0,0);h.drain();check(b.ready==1&&a.failed==1,"retry succeeds once");
 }else if(mode.equals("render-error")||mode.equals("render-linkage")){
 check(a.failed==1&&h.pending()==0,"render failure terminal");if(mode.equals("render-error"))log("24006");else log("UnsatisfiedLinkError");
 }else{
 check(a.failed==0&&count("renders")==1,"real dynamic initialization reaches synthesizeToUri");
 check(Context.realNetworkLookups==0&&Context.registers==0&&Context.unregisters==0,"SDK isolated from real connectivity and receiver registration");
 try{Class.forName("com.iflytek.cloud.SpeechUtility",false,LocalSpeech.class.getClassLoader());throw new AssertionError("vendor leaked to parent");}catch(ClassNotFoundException expected){}
 if(mode.equals("timeout")){h.expire();check(a.failed==1&&count("stops")>0,"timeout stop/fail");complete(0,0);h.drain();check(a.ready==0&&a.failed==1,"late timeout callback");}
 else if(mode.equals("cancel")){System.setProperty("stop.linkage","true");speech.cancel();check(h.pending()==0,"cancel removes deadline despite stop error");complete(0,0);h.drain();check(a.ready==0&&a.failed==0,"cancelled callback suppressed");}
 else if(mode.equals("replacement")){Result b=new Result();speech.render("同generation的新任务",9,b);complete(0,0);h.drain();check(a.ready==0&&b.ready==0,"old job ignored even with reused public token");complete(1,0);h.drain();check(b.ready==1&&b.token==9,"new job complete");}
 else if(mode.equals("completion-error")){complete(0,24006);h.drain();check(a.failed==1&&a.ready==0&&h.pending()==0,"completion error");log("stage=completion code=24006");}
 else if(mode.equals("invalid-wav")){vendor("SpeechSynthesizer").getMethod("invalid",int.class).invoke(null,0);h.drain();check(a.failed==1&&a.ready==0,"empty WAV rejected");}
 else if(mode.equals("new-owner")){speech.cancel();Result b=new Result();LocalSpeech next=create(context,h,common,voice);next.render("服务重建",10,b);check(dalvik.system.DexClassLoader.created==1,"new owner reuses JNI loader");complete(1,0);h.drain();check(b.ready==1,"new owner works");}
 else if(mode.equals("offline-mutation")){Context sdk=(Context)vendor("SpeechUtility").getField("context").get(null);android.net.ConnectivityManager m=(android.net.ConnectivityManager)sdk.getSystemService("connectivity");try{m.setRadio(1,true);throw new AssertionError("mutator silently accepted");}catch(UnsupportedOperationException expected){}speech.cancel();}
 else{if(!mode.equals("inline")){complete(0,0);h.drain();}check(a.ready==1&&a.failed==0&&a.token==9&&a.wav.length()>44&&h.pending()==0,"successful WAV handoff");complete(0,0);h.drain();check(a.ready==1,"duplicate completion ignored");speech.cancel();check(!a.wav.exists(),"cache cleanup");}
 }
 check(!android.util.Log.entries.toString().contains("动态天气"),"no text in diagnostics");
 System.out.println("PASS "+mode);
 }
}'''


class LocalSpeechTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='local-speech-jvm-')
        cls.addClassCleanup(cls.temp.cleanup)
        cls.work = Path(cls.temp.name)
        cls.classes = cls.work / 'classes'
        cls.classes.mkdir()
        def sources(bodies, folder):
            result = []
            for name, code in bodies.items():
                path = folder / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(code, encoding='utf-8')
                result.append(str(path))
            return result
        def run(argv):
            p = subprocess.run(argv, capture_output=True, text=True, timeout=35)
            if p.returncode:
                raise AssertionError(p.stdout + p.stderr)
        host = sources(STUBS, cls.work / 'stubs')
        host += sources({'com/xiaobai/player/LocalSpeechHarness.java': HARNESS}, cls.work / 'harness')
        run(['javac', '-encoding', 'UTF-8', '-d', str(cls.classes), *host, str(SOURCE)])
        vendor = cls.work / 'vendor-classes'
        vendor.mkdir()
        run(['javac', '-encoding', 'UTF-8', '-cp', str(cls.classes), '-d', str(vendor),
             *sources(VENDOR, cls.work / 'vendor-src')])
        cls.jar = cls.work / 'factory-fixture.jar'
        run(['jar', 'cf', str(cls.jar), '-C', str(vendor), '.'])

    def run_case(self, mode):
        with tempfile.TemporaryDirectory(prefix=mode + '-', dir=self.work) as folder:
            result = subprocess.run(['java', '-Dfixture.root=' + folder, '-Dvendor.jar=' + str(self.jar),
                '-cp', str(self.classes), 'com.xiaobai.player.LocalSpeechHarness', mode],
                capture_output=True, text=True, timeout=8)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)


def add_case(mode):
    def test(self):
        self.run_case(mode)
    setattr(LocalSpeechTests, 'test_' + mode.replace('-', '_'), test)


for case in ('context-query', 'dynamic', 'null-utility', 'utility-linkage', 'missing-native', 'null-synth',
             'parameter', 'render-error', 'render-linkage', 'inline', 'timeout', 'cancel',
             'replacement', 'completion-error', 'invalid-wav', 'resources', 'package',
             'invalid-text', 'new-owner', 'offline-mutation'):
    add_case(case)

if __name__ == '__main__':
    unittest.main(verbosity=2)
