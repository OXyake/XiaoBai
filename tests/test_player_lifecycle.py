"""Production PlayerService lifecycle checks; Android/JNI/hardware are explicit doubles."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from test_player_regressions import STUBS as BASE_STUBS

ROOT = Path(__file__).resolve().parents[1]
SCRATCH = Path(os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))
STUBS = dict(BASE_STUBS)
STUBS.pop('PlayerHarness.java')
STUBS['com/xiaobai/player/StandaloneBrain.java'] = '''package com.xiaobai.player;
public class StandaloneBrain {public static void resetForService(PlayerService s){}public static StandaloneBrain getInstance(PlayerService s){return new StandaloneBrain();}public void touchWake(){}public boolean isAwake(){return false;}public void handleText(String t,long g){}}'''
STUBS['com/xiaobai/player/DeviceSteward.java'] = '''package com.xiaobai.player;
public class DeviceSteward {public static int destroyed=0;public DeviceSteward(PlayerService s){}public void tick(long t){}public void destroy(){destroyed++;}public boolean handleAlarm(String t,long g){return false;}public void onSpeechCompleted(boolean ok,long t){}}'''
STUBS['com/xiaobai/player/EmotionPolicy.java'] = '''package com.xiaobai.player;
public class EmotionPolicy {public static int faceFor(String t){return 104;}public static int preferredMusicFace(String t){return 104;}public static boolean knownFace(int n){return n>100&&n<=141||n==1003;}}'''
STUBS['com/xiaobai/player/AudioProfile.java'] = '''package com.xiaobai.player;
public class AudioProfile {public static boolean apply(int step){return HardwareMixer.apply(step);}}'''
STUBS['com/xiaobai/player/OfflineTts.java'] = '''package com.xiaobai.player;
public class OfflineTts {public static int inits=0;public static void init(android.content.Context c){inits++;}public static boolean speak(String t){return false;}public static void stop(){}public static boolean pause(){return false;}public static boolean resume(){return false;}public static boolean isSpeaking(){return false;}}'''
STUBS['android/content/SharedPreferences.java'] = '''package android.content;
public class SharedPreferences {
 private static final java.util.Map<String,Object> data=new java.util.HashMap<String,Object>();
 public int getInt(String k,int d){Object o=data.get(k);return o instanceof Integer?(Integer)o:d;}
 public long getLong(String k,long d){Object o=data.get(k);return o instanceof Long?(Long)o:d;}
 public boolean getBoolean(String k,boolean d){Object o=data.get(k);return o instanceof Boolean?(Boolean)o:d;}
 public String getString(String k,String d){Object o=data.get(k);return o instanceof String?(String)o:d;}
 public Editor edit(){return new Editor();}
 public class Editor {public Editor putInt(String k,int v){data.put(k,v);return this;}public Editor putLong(String k,long v){data.put(k,v);return this;}public Editor putBoolean(String k,boolean v){data.put(k,v);return this;}public Editor putString(String k,String v){data.put(k,v);return this;}public Editor remove(String k){data.remove(k);return this;}public void apply(){}public boolean commit(){return true;}}
}'''
STUBS['LifecycleHarness.java'] = r'''import com.xiaobai.player.*;
import android.os.Looper;import android.media.MediaPlayer;
public class LifecycleHarness {
 static PlayerService service;
 static java.lang.reflect.Field field(String n)throws Exception {java.lang.reflect.Field f=PlayerService.class.getDeclaredField(n);f.setAccessible(true);return f;}
 public static void main(String[] args)throws Exception {
  service=new PlayerService();Looper.runSync(() -> service.onCreate());String mode=args[0];
  if("stale-prepared".equals(mode)) {
   Looper.runSync(() -> service.playUrl("file:///data/local/tmp/prompts/a.mp3","测试"));Thread.sleep(40);
   final MediaPlayer old=MediaPlayer.latest;Looper.runSync(() -> service.stopPlayback("stopped"));
   Looper.runSync(() -> service.onPrepared(old));
   if(old.playing)throw new AssertionError("prepared callback must not restart a released player");
  } else if("stale-error".equals(mode)) {
   Looper.runSync(() -> service.playUrl("file:///data/local/tmp/prompts/a.mp3","测试"));Thread.sleep(40);final MediaPlayer old=MediaPlayer.latest;
   Looper.runSync(() -> service.playUrl("file:///data/local/tmp/prompts/b.mp3","新语音"));Thread.sleep(40);final MediaPlayer current=MediaPlayer.latest;
   Looper.runSync(() -> service.onError(old,1,0));
   if(!current.playing)throw new AssertionError("old player error must not release the new player");
  } else if("pause-echo".equals(mode)) {
   Looper.runSync(() -> service.playUrl("file:///data/local/tmp/prompts/a.mp3","测试"));Thread.sleep(40);
   Looper.runSync(() -> service.onStartCommand(new android.content.Intent(PlayerService.ACTION_PAUSE),0,1));Thread.sleep(450);
   if(PlayerService.shouldSuppressMic())throw new AssertionError("paused prompt must not keep microphone muted forever");
  } else if("stop-generation".equals(mode)) {
   long old=PlayerService.interactionGeneration();Looper.runSync(() -> service.stopPlayback("touch_stop"));
   if(PlayerService.interactionGeneration()==old)throw new AssertionError("physical stop must invalidate pending replies");
  } else if("destroy".equals(mode)) {
   android.os.Handler h=(android.os.Handler)field("stewardHandler").get(service);Object task=field("stewardRunnable").get(service);
   java.lang.reflect.Field ff=android.os.Handler.class.getDeclaredField("futures");ff.setAccessible(true);
   java.util.Map<?,?> map=(java.util.Map<?,?>)ff.get(h);java.util.concurrent.ScheduledFuture<?> pending=(java.util.concurrent.ScheduledFuture<?>)map.get(task);
   Looper.runSync(() -> service.onDestroy());
   if(pending!=null&&!pending.isCancelled())throw new AssertionError("destroy must cancel scheduled steward");
   System.out.println("PASS "+mode);return;
  } else if("stale-volume".equals(mode)) {
   long old=PlayerService.interactionGeneration();field("volumePending").setBoolean(service,true);
   Looper.runSync(() -> service.stopPlayback("touch_stop"));
   Class<?> task=Class.forName("com.xiaobai.player.PlayerService$VolumeTask");
   java.lang.reflect.Constructor<?> ctor=task.getDeclaredConstructor(PlayerService.class,int.class,boolean.class,long.class);ctor.setAccessible(true);
   ((Runnable)ctor.newInstance(service,13,true,old)).run();Thread.sleep(80);
   if(field("volumePending").getBoolean(service))throw new AssertionError("cancelled volume task must release pending guard");
  } else if("completion-face".equals(mode)) {
   Looper.runSync(() -> service.emitForGeneration(new android.content.Intent("com.gowild.action.face_gif").putExtra("status",135),PlayerService.interactionGeneration()));
   Looper.runSync(() -> service.playUrl("file:///data/local/tmp/prompts/a.mp3","测试"));Thread.sleep(40);
   final MediaPlayer current=MediaPlayer.latest;Looper.runSync(() -> service.onCompletion(current));
   if(field("completionFace").getInt(service)!=135)throw new AssertionError("selected emotion must survive speech completion");
  } else if("local-stale".equals(mode)) {
   long old=PlayerService.interactionGeneration();Looper.runSync(() -> service.stopPlayback("stopped"));
   java.lang.reflect.Method play=PlayerService.class.getMethod("playForGeneration",String.class,String.class,long.class);
   play.invoke(service,"file:///data/local/tmp/prompts/late.mp3","迟到回复",old);Thread.sleep(80);
   if(MediaPlayer.lastSource.contains("late.mp3"))throw new AssertionError("stale local worker must not start media");
  }
  Looper.runSync(() -> service.onDestroy());System.out.println("PASS "+mode);
 }
}'''

class PlayerLifecycleRegression(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='xiaobai-lifecycle-jvm-', dir=SCRATCH)
        cls.work = Path(cls.temp.name)
        sources = []
        for name, code in STUBS.items():
            p = cls.work / name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(code, encoding='utf-8')
            sources.append(str(p))
        sources.append(str(ROOT / 'player/src/com/xiaobai/player/PlayerService.java'))
        c = subprocess.run(['javac', '-d', str(cls.work), *sources], capture_output=True, text=True, timeout=25)
        if c.returncode:
            raise RuntimeError(c.stderr)

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def run_case(self, mode):
        r = subprocess.run(['java', '-cp', str(self.work), 'LifecycleHarness', mode], capture_output=True, text=True, timeout=5)
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)
        self.assertIn('PASS ' + mode, r.stdout)

    def test_stale_prepared_does_not_restart(self): self.run_case('stale-prepared')
    def test_stale_error_keeps_current_media(self): self.run_case('stale-error')
    def test_paused_prompt_releases_microphone(self): self.run_case('pause-echo')
    def test_touch_stop_invalidates_generation(self): self.run_case('stop-generation')
    def test_destroy_cancels_steward(self): self.run_case('destroy')
    def test_local_reply_honors_generation(self): self.run_case('local-stale')
    def test_cancelled_volume_releases_pending_guard(self): self.run_case('stale-volume')
    def test_selected_face_survives_completion(self): self.run_case('completion-face')

if __name__ == '__main__': unittest.main(verbosity=2)

# org/json stays in STUBS because this harness has no org.json jar on its
# classpath (PlayerService imports it). Harnesses that *do* put a real jar on
# the classpath must drop these entries, or the double shadows the jar and
# JSONStringer.writeTo blows up with NoSuchMethodError.
