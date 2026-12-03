"""Execute the real PlayerService on a JVM with Android boundary doubles.
These are local tests only: no production I/O, microphone or hardware.
"""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SCRATCH = Path(os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))
STUBS = {
'android/os/Looper.java': '''package android.os;
import java.util.concurrent.*;
public class Looper {
 static final Looper MAIN=new Looper();
 static final ScheduledThreadPoolExecutor EXEC=new ScheduledThreadPoolExecutor(1, r -> {Thread t=new Thread(r,"AndroidMain");t.setDaemon(true);return t;});
 public static Looper getMainLooper(){return MAIN;}
 public static Looper myLooper(){return "AndroidMain".equals(Thread.currentThread().getName())?MAIN:null;}
 public static void check(){if(myLooper()!=MAIN)throw new IllegalStateException("Not on Android main Looper");}
 public static void runSync(Runnable r)throws Exception{EXEC.submit(r).get(2,TimeUnit.SECONDS);}
}''',
'android/os/Handler.java': '''package android.os;
import java.util.concurrent.*;
import java.util.*;
public class Handler {
 private final Map<Runnable,ScheduledFuture<?>> futures=new ConcurrentHashMap<Runnable,ScheduledFuture<?>>();
 public Handler(){} public Handler(Looper l){}
 public boolean post(Runnable r){return postDelayed(r,0);}
 public boolean postDelayed(Runnable r,long delay){futures.put(r,Looper.EXEC.schedule(r,delay,TimeUnit.MILLISECONDS));return true;}
 public void removeCallbacks(Runnable r){ScheduledFuture<?> f=futures.remove(r);if(f!=null)f.cancel(false);}
 public void removeCallbacksAndMessages(Object token){for(ScheduledFuture<?> f:futures.values())f.cancel(false);futures.clear();}
}''',
'android/os/SystemClock.java': '''package android.os; public class SystemClock {public static long elapsedRealtime(){return System.nanoTime()/1000000;} public static long uptimeMillis(){return elapsedRealtime();}}''',
'android/os/IBinder.java': 'package android.os; public interface IBinder {}',
'android/content/SharedPreferences.java': '''package android.content;
public class SharedPreferences {
 private static final java.util.Map<String,Integer> data=new java.util.HashMap<String,Integer>();
 public int getInt(String k,int d){return data.containsKey(k)?data.get(k):d;}
 public Editor edit(){return new Editor();}
 public class Editor {public Editor putInt(String k,int v){data.put(k,v);return this;}public void apply(){}public boolean commit(){return true;}}
}''',
'android/content/Context.java': '''package android.content;
import android.media.AudioManager;
public class Context {
 public static final String AUDIO_SERVICE="audio"; public static final int MODE_PRIVATE=0;
 public static Intent startedService;public static int startedActivities;
 public Object getSystemService(String k){return new AudioManager();}
 public Context getApplicationContext(){return this;}
 public SharedPreferences getSharedPreferences(String n,int m){return new SharedPreferences();}
 public void sendBroadcast(Intent i){android.os.Looper.check();}
 public void startActivity(Intent i){android.os.Looper.check();startedActivities++;}
 public void startService(Intent i){startedService=i;}
 public Intent registerReceiver(BroadcastReceiver r,IntentFilter f){return null;}
 public void unregisterReceiver(BroadcastReceiver r){}
}''',
'android/content/Intent.java': '''package android.content;
public class Intent {
 public static final int FLAG_ACTIVITY_NEW_TASK=1, FLAG_ACTIVITY_SINGLE_TOP=2;
 public final java.util.Map<String,Object> extras=new java.util.HashMap<String,Object>();private String action;
 public Intent(String a){action=a;}public Intent(Context c,Class<?> cl){}
 public String getAction(){return action;}public Intent setAction(String a){action=a;return this;}
 public Intent putExtra(String k,int v){extras.put(k,v);return this;} public Intent putExtra(String k,String v){extras.put(k,v);return this;}
 public String getStringExtra(String k){Object o=extras.get(k);return o==null?null:String.valueOf(o);}
 public int getIntExtra(String k,int d){Object o=extras.get(k);return o instanceof Integer?(Integer)o:d;}
 public boolean getBooleanExtra(String k,boolean d){Object o=extras.get(k);return o instanceof Boolean?(Boolean)o:d;}
 public Intent addFlags(int f){return this;}
 public Intent putExtra(String k,long v){extras.put(k,v);return this;}
 public long getLongExtra(String k,long d){Object o=extras.get(k);return o instanceof Long?(Long)o:d;}
}''',
'android/content/IntentFilter.java': 'package android.content; public class IntentFilter {public IntentFilter(String a){}public void addAction(String a){}}',
'android/content/BroadcastReceiver.java': 'package android.content; public abstract class BroadcastReceiver {public abstract void onReceive(Context c,Intent i);}',
'android/app/Service.java': '''package android.app;
public class Service extends android.content.Context {
 public static final int START_STICKY=1;
 public void onCreate(){}public int onStartCommand(android.content.Intent i,int f,int s){return 1;}
 public void onDestroy(){}public android.os.IBinder onBind(android.content.Intent i){return null;}
}''',
'android/util/Log.java': '''package android.util;
public class Log {public static int i(String t,String m){System.out.println(t+": "+m);return 0;}public static int w(String t,String m){return i(t,m);}public static int e(String t,String m){return i(t,m);}public static int e(String t,String m,Throwable e){return i(t,m);}}''',
'android/media/AudioManager.java': '''package android.media;
public class AudioManager {public static final int STREAM_MUSIC=3,STREAM_NOTIFICATION=5;public static int volume=7;public void setStreamVolume(int stream,int step,int flags){volume=step;}public int getStreamVolume(int s){return volume;}public int getStreamMaxVolume(int s){return 15;}}''',
'android/media/MediaPlayer.java': '''package android.media;
import android.os.Looper;
public class MediaPlayer {
 public interface OnPreparedListener {void onPrepared(MediaPlayer m);} public interface OnCompletionListener {void onCompletion(MediaPlayer m);}public interface OnErrorListener {boolean onError(MediaPlayer m,int w,int e);}
 public static volatile String lastSource="";public static volatile boolean anyPlaying=false;public static volatile MediaPlayer latest;
 public static volatile float gain=1.0f;
 public boolean playing=false;private OnPreparedListener prepared;private String source;
 public MediaPlayer(){Looper.check();latest=this;}
 public void setAudioStreamType(int s){Looper.check();}public void setDataSource(String u){Looper.check();source=u;lastSource=u;}
 public void setOnPreparedListener(OnPreparedListener p){prepared=p;}public void setOnCompletionListener(OnCompletionListener p){}public void setOnErrorListener(OnErrorListener p){}
 public void prepareAsync(){new android.os.Handler().post(() -> prepared.onPrepared(this));}
 public void start(){Looper.check();playing=true;anyPlaying=true;}public void pause(){Looper.check();playing=false;anyPlaying=false;}public void seekTo(int ms){}
 public boolean isPlaying(){Looper.check();return playing;}public void stop(){Looper.check();playing=false;anyPlaying=false;}
 public void reset(){Looper.check();}public void release(){Looper.check();playing=false;anyPlaying=false;}
 public void setVolume(float l,float r){Looper.check();gain=l;}public int getDuration(){return 1500;}public int getAudioSessionId(){return 1;}
}''',
'org/json/JSONObject.java': '''package org.json;
public class JSONObject {
 private final java.util.Map<String,String> values=new java.util.HashMap<String,String>();
 public JSONObject(String json){java.util.regex.Matcher m=java.util.regex.Pattern.compile("\\\"([^\\\"]+)\\\"\\\\s*:\\\\s*(\\\"[^\\\"]*\\\"|true|false|-?[0-9]+)").matcher(json);while(m.find())values.put(m.group(1),m.group(2).replace("\\\"",""));}
 public boolean optBoolean(String k,boolean d){return values.containsKey(k)?Boolean.parseBoolean(values.get(k)):d;}
 public String optString(String k,String d){return values.containsKey(k)?values.get(k):d;}
 public int optInt(String k,int d){try{return Integer.parseInt(values.get(k));}catch(Exception e){return d;}}
 public boolean has(String k){return values.containsKey(k);}
}''',
'com/xiaobai/player/EarManager.java': '''package com.xiaobai.player; public class EarManager {public EarManager(PlayerService s){}public void start(){}public void stop(){}public static void setPlaying(boolean p){}}''',
'com/xiaobai/player/OfflineTts.java': '''package com.xiaobai.player; public class OfflineTts {public static int inits=0;public static void init(android.content.Context c){inits++;}public static boolean speak(String s){return false;}public static void stop(){}public static boolean pause(){return false;}public static boolean resume(){return false;}public static boolean isSpeaking(){return false;}}''',
'com/xiaobai/player/AudioProfile.java': '''package com.xiaobai.player;public class AudioProfile {public static boolean apply(int s){return HardwareMixer.apply(s);}}''',
'com/xiaobai/player/StandaloneBrain.java': '''package com.xiaobai.player;public class StandaloneBrain {public static void resetForService(PlayerService s){}public static StandaloneBrain getInstance(PlayerService s){return new StandaloneBrain();}public void touchWake(){}public boolean isAwake(){return false;}public void handleText(String t,long g){}}''',
'com/xiaobai/player/DeviceSteward.java': '''package com.xiaobai.player;public class DeviceSteward {public DeviceSteward(PlayerService s){}public void tick(long t){}public void destroy(){}public boolean handleAlarm(String t,long g){return false;}public void onSpeechCompleted(boolean ok,long t){}}''',
'com/xiaobai/player/EmotionPolicy.java': '''package com.xiaobai.player;public class EmotionPolicy {public static int faceFor(String t){return 104;}public static int preferredMusicFace(String t){return 104;}public static boolean knownFace(int f){return f>100&&f<=141||f==1003;}}''',
'com/xiaobai/player/HardwareMixer.java': '''package com.xiaobai.player;public class HardwareMixer {public static volatile int last=-1;public static boolean apply(int step){last=step;return true;}}''',
'com/xiaobai/player/TouchReceiver.java': '''package com.xiaobai.player; public class TouchReceiver extends android.content.BroadcastReceiver {public TouchReceiver(PlayerService s){}public void onReceive(android.content.Context c,android.content.Intent i){}}''',
'com/xiaobai/player/MusicActivity.java': '''package com.xiaobai.player; public class MusicActivity {public static final String ACTION_CLOSE_UI="close";public static void close(){android.os.Looper.check();}}''',
'PlayerHarness.java': '''import com.xiaobai.player.PlayerService;
import android.os.Looper;import android.media.MediaPlayer;
public class PlayerHarness {
 public static void main(String[] args)throws Exception {
  final PlayerService service=new PlayerService();Looper.runSync(() -> service.onCreate());
  if(args.length>0 && "vendor".equals(args[0])) {
   int inits=com.xiaobai.player.OfflineTts.inits;Looper.runSync(() -> service.onDestroy());
   if(inits!=0)throw new AssertionError("Boot must not initialize defunct vendor SDK just to play cached prompts");
   System.out.println("PASS: boot avoids vendor SDK initialization");return;
  }
  if(args.length>0 && "volume".equals(args[0])) {
   android.media.AudioManager.volume=7;
   Looper.runSync(() -> service.onStartCommand(new android.content.Intent(PlayerService.ACTION_VOL_UP),0,1));Thread.sleep(150);
   int hardware=com.xiaobai.player.HardwareMixer.last;int software=android.media.AudioManager.volume;
   Looper.runSync(() -> service.onDestroy());
   if(hardware!=10 || software!=10)throw new AssertionError("Volume must derive actual stream step7 and confirm hardware10; hardware="+hardware+" software="+software);
   System.out.println("PASS: volume synchronizes actual stream and verified hardware");return;
  }
  if(args.length>0 && "duck".equals(args[0])) {
   Looper.runSync(() -> service.playUrl("file:///data/local/tmp/stories/story_sanzhixiaozhu.mp3","故事"));Thread.sleep(50);
   PlayerService.duckVolume(true);Thread.sleep(50);float gain=MediaPlayer.gain;Looper.runSync(() -> service.onDestroy());
   if(gain!=0.15f)throw new AssertionError("VAD worker ducking silently fails off the main Looper");
   System.out.println("PASS: worker ducking uses main Looper");return;
  }
  if(args.length>0 && "stale".equals(args[0])) {
   long old=PlayerService.interactionGeneration();
   Looper.runSync(() -> service.onStartCommand(new android.content.Intent(PlayerService.ACTION_STOP),0,1));
   service.applyBrainResponse("{\\\"ok\\\":true,\\\"audio\\\":\\\"file:///data/local/tmp/prompts/zaine.mp3\\\"}",old);Thread.sleep(100);
   boolean playing=MediaPlayer.anyPlaying;Looper.runSync(() -> service.onDestroy());
   if(playing)throw new AssertionError("Late response restarts audio after explicit STOP");
   System.out.println("PASS: old response cannot override a user stop");return;
  }
  if(args.length>0 && "cooldown".equals(args[0])) {
   Looper.runSync(() -> service.playUrl("file:///data/local/tmp/prompts/zaine.mp3","在呢"));Thread.sleep(50);
   Looper.runSync(() -> service.onCompletion(MediaPlayer.latest));
   boolean blocked=(Boolean)PlayerService.class.getMethod("shouldSuppressMic").invoke(null);
   Looper.runSync(() -> service.onDestroy());
   if(!blocked)throw new AssertionError("Speaker echo must be excluded briefly after TTS completion");
   System.out.println("PASS: post-TTS echo cooldown is active");return;
  }
  if(args.length>0 && "response".equals(args[0])) {
   try {
    java.lang.reflect.Method method=PlayerService.class.getMethod("applyBrainResponse",String.class,long.class);
    java.lang.reflect.Method generation=PlayerService.class.getMethod("interactionGeneration");
    long gen=(Long)generation.invoke(null);
    method.invoke(service,"{\\\"ok\\\":true,\\\"audio\\\":\\\"file:///data/local/tmp/prompts/zaine.mp3\\\",\\\"reply\\\":\\\"在呢\\\"}",gen);
   }catch(NoSuchMethodException e){throw new AssertionError("A server reply needs a single main-Looper dispatch boundary");}
   Thread.sleep(100);
   if(!MediaPlayer.anyPlaying)throw new AssertionError("HTTP response did not start local audio");
   Looper.runSync(() -> service.onDestroy());System.out.println("PASS: response applies on main Looper");return;
  }
  Thread worker=new Thread(() -> service.playUrl("file:///data/local/tmp/prompts/zaine.mp3","在呢"),"Uploader");worker.start();worker.join();Thread.sleep(100);
  if(!MediaPlayer.anyPlaying)throw new AssertionError("Worker reply must marshal playback to the Android main Looper");
  Looper.runSync(() -> service.onDestroy());System.out.println("PASS: worker playback runs on main Looper");
 }
}'''
}

class PlayerRegression(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='xiaobai-player-jvm-', dir=SCRATCH)
        cls.work = Path(cls.temp.name)
        sources = []
        for name, code in STUBS.items():
            p = cls.work / name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(code, encoding='utf-8')
            sources.append(str(p))
        sources.append(str(ROOT / 'player/src/com/xiaobai/player/PlayerService.java'))
        result = subprocess.run(['javac', '-d', str(cls.work), *sources], capture_output=True, text=True)
        if result.returncode:
            raise RuntimeError(result.stderr)

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def test_echo_cooldown_after_tts(self):
        result = subprocess.run(['java', '-cp', str(self.work), 'PlayerHarness', 'cooldown'], capture_output=True, text=True, timeout=5)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('echo cooldown', result.stdout)

    def test_boot_does_not_load_defunct_vendor_sdk(self):
        result = subprocess.run(['java', '-cp', str(self.work), 'PlayerHarness', 'vendor'], capture_output=True, text=True, timeout=5)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('avoids vendor SDK', result.stdout)

    def test_volume_uses_real_stream_and_hardware(self):
        result = subprocess.run(['java', '-cp', str(self.work), 'PlayerHarness', 'volume'], capture_output=True, text=True, timeout=5)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('verified hardware', result.stdout)

    def test_worker_ducking_runs_on_main_looper(self):
        result = subprocess.run(['java', '-cp', str(self.work), 'PlayerHarness', 'duck'], capture_output=True, text=True, timeout=5)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('worker ducking', result.stdout)

    def test_late_response_does_not_override_stop(self):
        result = subprocess.run(['java', '-cp', str(self.work), 'PlayerHarness', 'stale'], capture_output=True, text=True, timeout=5)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('cannot override', result.stdout)

    def test_response_applies_on_main_looper(self):
        result = subprocess.run(['java', '-cp', str(self.work), 'PlayerHarness', 'response'], capture_output=True, text=True, timeout=5)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('response applies', result.stdout)

    def test_worker_playback_runs_on_main_looper(self):
        result = subprocess.run(['java', '-cp', str(self.work), 'PlayerHarness'], capture_output=True, text=True, timeout=5)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('main Looper', result.stdout)

if __name__ == '__main__':
    unittest.main(verbosity=2)
