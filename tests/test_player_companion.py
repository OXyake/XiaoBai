"""Real PlayerService + DeviceSteward + EmotionPolicy across Android doubles.

No vendor JNI, device, network, credentials or remote processes are exercised.
The existing media stub supplies deterministic callbacks; real completion, night
mode, persistence, and selection paths stay in the production implementation.
"""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from test_player_lifecycle import STUBS as BASE

ROOT = Path(__file__).resolve().parents[1]
SCRATCH = Path(os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))
STUBS = {k: v for k, v in BASE.items() if k not in (
    'LifecycleHarness.java', 'com/xiaobai/player/DeviceSteward.java',
    'com/xiaobai/player/EmotionPolicy.java')}
STUBS['android/content/Context.java'] = STUBS['android/content/Context.java'].replace(
    'public void sendBroadcast(Intent i){android.os.Looper.check();}',
    'public static final java.util.List<Intent> broadcasts=new java.util.ArrayList<Intent>();'
    'public void sendBroadcast(Intent i){android.os.Looper.check();broadcasts.add(i);}')
STUBS['android/content/Context.java'] = STUBS['android/content/Context.java'].replace(
    'public static Intent startedService;public static int startedActivities;',
    'public static Intent startedService;public static Intent latestActivity;public static int startedActivities;')
STUBS['android/content/Context.java'] = STUBS['android/content/Context.java'].replace(
    'public void startActivity(Intent i){android.os.Looper.check();startedActivities++;}',
    'public void startActivity(Intent i){android.os.Looper.check();latestActivity=i;startedActivities++;}')
STUBS['CompanionHarness.java'] = r'''import com.xiaobai.player.*;
import android.os.Looper;import android.media.*;import android.content.*;
import java.lang.reflect.*;import java.text.*;import java.util.*;
public class CompanionHarness {
 static PlayerService service;
 static Field field(String n)throws Exception{Field f=PlayerService.class.getDeclaredField(n);f.setAccessible(true);return f;}
 static long at(String s)throws Exception{SimpleDateFormat f=new SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.US);f.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));return f.parse(s).getTime();}
 static int lastFace(){int face=0;for(Intent i:Context.broadcasts)if("com.gowild.action.face_gif".equals(i.getAction()))face=i.getIntExtra("status",0);return face;}
 static DeviceSteward steward()throws Exception{return (DeviceSteward)field("deviceSteward").get(service);}
 static void volume(boolean up)throws Exception{Looper.runSync(()->service.onStartCommand(new Intent(up?PlayerService.ACTION_VOL_UP:PlayerService.ACTION_VOL_DOWN),0,1));Thread.sleep(120);Looper.runSync(()->{});}
 public static void main(String[] args)throws Exception{
  new SharedPreferences().edit().putInt("volume_step",10).apply();
  String mode=args[0];
  com.xiaobai.player.FixtureClock.now=at("night-startup".equals(mode)?"2026-11-09 23:15:00":"2026-11-09 12:15:00");
  service=new PlayerService();Looper.runSync(()->service.onCreate());
  try {
  if("night-startup".equals(mode)){
   Thread.sleep(180);Looper.runSync(()->{});
   if(!field("nightMode").getBoolean(service)||AudioManager.volume!=3||HardwareMixer.last!=3||lastFace()!=102)
     throw new AssertionError("cold night service must start quiet and closed-eye without waiting 10 seconds");
   if(new SharedPreferences().getInt("volume_step",-1)!=10)throw new AssertionError("night start must retain saved day volume");
  }else if("startup-volume".equals(mode)){
   Thread.sleep(180);Looper.runSync(()->{});
   if(AudioManager.volume!=10||HardwareMixer.last!=10)throw new AssertionError("cold service must synchronize persisted day volume before first speech");
  }else if("stale-profile".equals(mode)){
   field("profilePending").setBoolean(service,true);field("volumeSerial").setLong(service,4);
   Class<?> c=Class.forName("com.xiaobai.player.PlayerService$ProfileTask");Constructor<?> ctor=c.getDeclaredConstructor(PlayerService.class,int.class,long.class);ctor.setAccessible(true);
   ((Runnable)ctor.newInstance(service,10,3L)).run();Thread.sleep(120);Looper.runSync(()->{});
   if(field("profilePending").getBoolean(service))throw new AssertionError("stale profile must release guard and schedule current codec state");
   if(HardwareMixer.last!=10)throw new AssertionError("stale profile must converge to current volume");
  }else if("night-volume-persistence".equals(mode)){
   Looper.runSync(()->service.setNightMode(true));Thread.sleep(80);volume(true);
   if(new SharedPreferences().getInt("volume_step",-1)!=10)throw new AssertionError("night adjustment must not overwrite persisted daytime volume");
   Looper.runSync(()->service.onDestroy());service=new PlayerService();Looper.runSync(()->service.onCreate());
   Looper.runSync(()->service.setNightMode(true));Looper.runSync(()->service.setNightMode(false));Thread.sleep(100);
   if(AudioManager.volume!=10||HardwareMixer.last!=10)throw new AssertionError("daytime volume must restore after night process restart");
  }else if("night-completion-face".equals(mode)){
   DeviceSteward d=steward();long before=at("2026-11-09 06:59:50");long due=at("2026-11-09 07:00:00");
   com.xiaobai.player.FixtureClock.now=before;
   Looper.runSync(()->d.tick(before));Looper.runSync(()->d.handleAlarm("今天早上七点叫我起床",PlayerService.interactionGeneration()));
   Looper.runSync(()->service.stopPlayback("clear_confirmation"));
   Looper.runSync(()->d.tick(due));Thread.sleep(80);MediaPlayer ring=MediaPlayer.latest;
   com.xiaobai.player.FixtureClock.now=due+5000;Context.broadcasts.clear();
   Looper.runSync(()->service.onCompletion(ring));
   if(lastFace()!=102)throw new AssertionError("completed night alarm must finish closed eyes, not old smile");
  }else if("music-emotion".equals(mode)){
   Looper.runSync(()->service.playUrl("file:///data/local/tmp/stories/sample.mp3","悲伤的离别"));Thread.sleep(60);
   if(field("completionFace").getInt(service)!=121)throw new AssertionError("selected real music title must use SAD instead of previous/default face");
   if(Context.latestActivity.getIntExtra("emotion",0)!=121)throw new AssertionError("mood must reach visible music UI, not be buried under its overlay");
   Looper.runSync(()->service.playUrl("file:///data/local/tmp/stories/sample.mp3","甜蜜情歌"));Thread.sleep(60);
   if(field("completionFace").getInt(service)!=135)throw new AssertionError("real music title must select HEARTBEAT");
   if(Context.latestActivity.getIntExtra("emotion",0)!=135)throw new AssertionError("new title must update visible mood too");
  }else if("hourly-soft".equals(mode)){
   int before=AudioManager.volume;
   Looper.runSync(()->service.playUrl("file:///data/local/tmp/prompts/hourly_15.mp3","北京时间15点整"));Thread.sleep(60);
   if(MediaPlayer.gain<0.999f||MediaPlayer.gain>1.001f)throw new AssertionError("hourly prompt plays at unity per-player gain; loudness is normalised in the file");
   if(AudioManager.volume!=before)throw new AssertionError("hourly prompt must not rewrite the user's global volume");
  }else if("face-whitelist".equals(mode)){
   Context.broadcasts.clear();long g=PlayerService.interactionGeneration();
   for(int f:new int[]{103,107,109,110,100000})Looper.runSync(()->service.emitForGeneration(new Intent("com.gowild.action.face_gif").putExtra("status",f),g));
   if(!Context.broadcasts.isEmpty())throw new AssertionError("lifecycle/camera codes must not escape emotion allowlist");
  }else throw new AssertionError("unknown case");
  System.out.println("PASS|"+mode);
  } finally { Looper.runSync(()->service.onDestroy()); }
 }
}'''
STUBS['com/xiaobai/player/FixtureClock.java'] = '''package com.xiaobai.player;
public final class FixtureClock {public static long now=System.currentTimeMillis();}'''

class PlayerCompanionRegression(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='xiaobai-companion-jvm-', dir=SCRATCH)
        cls.d = Path(cls.temp.name)
        sources = []
        for n, c in STUBS.items():
            p = cls.d / n
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(c)
            sources.append(str(p))
        clock_source = (ROOT / 'player/src/com/xiaobai/player/PlayerService.java').read_text()
        clock_source = clock_source.replace('System.currentTimeMillis()', 'FixtureClock.now')
        clock_path = cls.d / 'com/xiaobai/player/PlayerService.java'
        clock_path.write_text(clock_source)
        sources.append(str(clock_path))
        for name in ('DeviceSteward', 'EmotionPolicy'):
            copied = (ROOT / 'player/src/com/xiaobai/player' / (name + '.java')).read_text()
            copied = copied.replace('System.currentTimeMillis()', 'FixtureClock.now')
            p = cls.d / 'com/xiaobai/player' / (name + '.java')
            p.write_text(copied)
            sources.append(str(p))
        r = subprocess.run(['javac', '-encoding', 'UTF-8', '-d', str(cls.d), *sources], capture_output=True, text=True, timeout=25)
        if r.returncode:
            raise RuntimeError(r.stderr)
    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()
    def run_case(self, case):
        r = subprocess.run(['java', '-cp', str(self.d), 'CompanionHarness', case], capture_output=True, text=True, timeout=6)
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)
    def test_night_startup_is_silent_before_delayed_steward(self): self.run_case('night-startup')
    def test_cold_service_synchronizes_persisted_volume(self): self.run_case('startup-volume')
    def test_stale_profile_releases_guard_and_converges(self): self.run_case('stale-profile')
    def test_night_adjustment_preserves_daytime_across_restart(self): self.run_case('night-volume-persistence')
    def test_completed_night_alarm_keeps_closed_eyes(self): self.run_case('night-completion-face')
    def test_real_music_path_selects_mood(self): self.run_case('music-emotion')
    def test_actual_face_allowlist_blocks_mode_and_camera_codes(self): self.run_case('face-whitelist')
    def test_hourly_reminders_are_soft_without_global_volume_change(self): self.run_case('hourly-soft')

if __name__ == '__main__': unittest.main(verbosity=2)
