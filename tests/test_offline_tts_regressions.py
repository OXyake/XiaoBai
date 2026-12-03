"""Real OfflineTts wrapper on a JVM; only Android/vendor JNI are explicit doubles.
Native correctness is checked separately on the authorized physical device.
"""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SCRATCH = Path(os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))
STUBS = {
    'android/content/Context.java': '''package android.content;
public class Context {
 public static final int MODE_PRIVATE=0;
 public Context getApplicationContext(){return this;}
 public java.io.File getDir(String n,int m){return new java.io.File(".");}
 public ClassLoader getClassLoader(){return getClass().getClassLoader();}
 public void sendBroadcast(Intent i){}
}''',
    'android/content/Intent.java': '''package android.content;
public class Intent {public Intent(String s){}public Intent putExtra(String k,int v){return this;}}''',
    'android/os/Looper.java': '''package android.os;
public class Looper {private static final Looper MAIN=new Looper();public static Looper getMainLooper(){return MAIN;}public static Looper myLooper(){return MAIN;}}''',
    'android/os/Handler.java': '''package android.os;
public class Handler {public Handler(Looper l){}public boolean post(Runnable r){r.run();return true;}public boolean postDelayed(Runnable r,long n){return true;}public void removeCallbacks(Runnable r){}}''',
    'android/os/SystemClock.java': '''package android.os;
public class SystemClock {public static long elapsedRealtime(){return System.nanoTime()/1000000;}}''',
    'android/util/Log.java': '''package android.util;
public class Log {public static int i(String t,String m){return 0;}public static int w(String t,String m){return 0;}public static int e(String t,String m){return 0;}public static int e(String t,String m,Throwable e){return 0;}}''',
    'dalvik/system/DexClassLoader.java': '''package dalvik.system;
public class DexClassLoader extends ClassLoader {public DexClassLoader(String a,String b,String c,ClassLoader p){super(p);}}''',
    'com/xiaobai/player/PlayerService.java': '''package com.xiaobai.player;
public class PlayerService extends android.content.Context {
 public static boolean isTTS=false;public static long cooldown=0,generation=0;public static final PlayerService CURRENT=new PlayerService();
 public static PlayerService currentInstance(){return CURRENT;}public static long interactionGeneration(){return generation;}
 public boolean acceptsInteraction(long g){return g==generation;}public static void finishSpeech(){if(isTTS)cooldown=System.nanoTime()/1000000+350;isTTS=false;}
 public static boolean shouldSuppressMic(){return isTTS||System.nanoTime()/1000000<cooldown;}
 public boolean isMediaBusy(){return EarManager.playing;}
 public void nativeSpeechStarted(long token,long gen){isTTS=true;EarManager.setPlaying(true);}
 public void nativeSpeechFinished(long token,long gen,boolean ok){finishSpeech();EarManager.setPlaying(false);}
}''',
    'com/xiaobai/player/EarManager.java': '''package com.xiaobai.player;
public class EarManager {public static boolean playing=false;public static void setPlaying(boolean p){playing=p;}}''',
    'TtsHarness.java': r'''import com.xiaobai.player.*;
import java.lang.reflect.*;import java.util.*;
public class TtsHarness {
 public interface Listener {void onCompleted(Object error);void onSpeakBegin();}
 public static class Err {public int getErrorCode(){return 24006;}}
 public static class Synth {
  int code=0;public List<Listener> listeners=new ArrayList<Listener>();
  public int start(String text,Listener listener){listeners.add(listener);return code;}
  public void stop(){}public void pause(){}public void resume(){}
 }
 static void field(String name,Object value)throws Exception{Field f=OfflineTts.class.getDeclaredField(name);f.setAccessible(true);f.set(null,value);}
 static Synth reset()throws Exception {
  Synth s=new Synth();field("synthesizer",s);field("startSpeakingMethod",Synth.class.getMethod("start",String.class,Listener.class));
  field("stopSpeakingMethod",Synth.class.getMethod("stop"));field("synthListenerClass",Listener.class);field("isReady",true);field("appContext",PlayerService.CURRENT);
  PlayerService.isTTS=false;PlayerService.cooldown=0;EarManager.playing=false;return s;
 }
 public static void main(String[] args)throws Exception {
  String mode=args[0];Synth s=reset();
  if("start-error".equals(mode)){
   s.code=24006;boolean ok=OfflineTts.speak("同步错误测试");
   if(ok||PlayerService.isTTS||EarManager.playing)throw new AssertionError("nonzero native start must fail and release speech gate");
  } else if("completion-error".equals(mode)){
   OfflineTts.speak("异步错误测试");s.listeners.get(0).onCompleted(new Err());
   if(PlayerService.isTTS||EarManager.playing)throw new AssertionError("asynchronous error must release gate");
   if(!PlayerService.shouldSuppressMic())throw new AssertionError("error after accepted start needs echo cooldown");
  } else if("completion".equals(mode)){
   if(!OfflineTts.speak("正常完成测试"))throw new AssertionError("valid start rejected");
   s.listeners.get(0).onCompleted(null);
   if(!PlayerService.shouldSuppressMic())throw new AssertionError("native completion must arm echo cooldown");
  } else if("late".equals(mode)){
   OfflineTts.speak("旧语音测试");OfflineTts.speak("新语音测试");s.listeners.get(0).onCompleted(null);
   if(!PlayerService.isTTS||!EarManager.playing)throw new AssertionError("late callback must not clear newer speech state");
  } else if("stop".equals(mode)){
   OfflineTts.speak("中断测试");OfflineTts.stop();
   if(PlayerService.isTTS||EarManager.playing)throw new AssertionError("stop must release gate");
   if(!PlayerService.shouldSuppressMic())throw new AssertionError("interrupted native audio must arm echo cooldown");
  } else if("stale".equals(mode)){
   OfflineTts.speak("旧会话语音");PlayerService.generation++;s.listeners.get(0).onCompleted(null);
   if(PlayerService.isTTS)throw new AssertionError("stale native task must release its own gate");
  }
  System.out.println("PASS "+mode);
 }
}''',
}

class OfflineTtsRegression(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='xiaobai-tts-jvm-', dir=SCRATCH)
        cls.work = Path(cls.temp.name)
        sources = []
        for name, code in STUBS.items():
            p = cls.work / name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(code, encoding='utf-8')
            sources.append(str(p))
        sources.append(str(ROOT / 'player/src/com/xiaobai/player/OfflineTts.java'))
        c = subprocess.run(['javac', '-d', str(cls.work), *sources], capture_output=True, text=True, timeout=25)
        if c.returncode:
            raise RuntimeError(c.stderr)

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def run_case(self, name):
        r = subprocess.run(['java', '-cp', str(self.work), 'TtsHarness', name], capture_output=True, text=True, timeout=5)
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)
        self.assertIn('PASS ' + name, r.stdout)

    def test_nonzero_start_not_success(self):
        self.run_case('start-error')

    def test_error_completion_has_cleanup_and_cooldown(self):
        self.run_case('completion-error')

    def test_native_completion_echo_cooldown(self):
        self.run_case('completion')

    def test_late_callback_keeps_new_speech(self):
        self.run_case('late')

    def test_stop_arms_cooldown(self):
        self.run_case('stop')

    def test_stale_callback_cannot_keep_gate_stuck(self):
        self.run_case('stale')

if __name__ == '__main__':
    unittest.main(verbosity=2)
