"""Joint production voice/steward/owner regressions with explicit JVM doubles.

No ADB, live network, physical audio, native library or credentials. The clock
and resource paths are redirected only in generated scratch copies. Tests must
assert outcomes, not merely that an isolated component accepted a dispatch.
"""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from test_player_companion import STUBS as PLAYER
from test_standalone_regressions import STUBS as BRAIN
from test_offline_tts_regressions import STUBS as NATIVE

ROOT = Path(__file__).resolve().parents[1]
STUBS = {k: v for k, v in PLAYER.items() if k not in {
    'CompanionHarness.java', 'com/xiaobai/player/OfflineTts.java',
    'com/xiaobai/player/StandaloneBrain.java', 'com/xiaobai/player/TouchReceiver.java',
    'com/xiaobai/player/AudioProfile.java',
}}
for name in (
    'android/os/BatteryManager.java', 'android/util/Base64.java',
    'org/json/JSONObject.java', 'org/json/JSONArray.java',
    'com/neovisionaries/ws/client/WebSocketException.java',
    'com/neovisionaries/ws/client/WebSocketAdapter.java',
    'com/neovisionaries/ws/client/WebSocketFactory.java',
    'com/neovisionaries/ws/client/WebSocket.java', 'FixtureTransport.java',
    'com/xiaobai/player/VerifiedTls.java',
):
    STUBS[name] = BRAIN[name]
STUBS['org/json/JSONObject.java'] = STUBS['org/json/JSONObject.java'].replace(
    'public JSONObject put(String k,Object v)',
    'public boolean has(String k){return values.containsKey(k);}public JSONObject put(String k,Object v)')
STUBS['dalvik/system/DexClassLoader.java'] = NATIVE['dalvik/system/DexClassLoader.java']
STUBS['android/content/Context.java'] = STUBS['android/content/Context.java'].replace(
    'public Context getApplicationContext(){return this;}',
    'public Context getApplicationContext(){return this;}'
    'public java.io.File getDir(String n,int m){return new java.io.File(".");}'
    'public ClassLoader getClassLoader(){return getClass().getClassLoader();}')
STUBS['android/content/Intent.java'] = STUBS['android/content/Intent.java'].replace(
    'public class Intent {',
    'public class Intent {public static final String ACTION_BATTERY_CHANGED="android.intent.action.BATTERY_CHANGED";')
STUBS['com/xiaobai/player/AudioProfile.java'] = r'''package com.xiaobai.player;
import java.util.concurrent.*;
public class AudioProfile {
 public static volatile int blockStep=-1;
 public static volatile CountDownLatch entered,release;
 public static boolean apply(int step){
  if(step==blockStep&&entered!=null){entered.countDown();try{if(!release.await(3,TimeUnit.SECONDS))throw new AssertionError("fixture profile not released");}catch(InterruptedException e){Thread.currentThread().interrupt();return false;}}
  HardwareMixer.last=step;return true;
 }
}'''
STUBS['BoundaryHarness.java'] = r'''import com.xiaobai.player.*;
import android.os.*;import android.content.*;import android.media.*;
import java.lang.reflect.*;import java.text.*;import java.util.*;import java.util.concurrent.*;
public class BoundaryHarness {
 static PlayerService service;
 public interface Listener {void onCompleted(Object error);void onSpeakBegin();}
 public static class Synth {
  public static String latestText="";
  public static List<Listener> listeners=new ArrayList<Listener>();
  public int start(String text,Listener listener){latestText=text;listeners.add(listener);return 0;}
  public void stop(){}public void pause(){}public void resume(){}
 }
 static Field field(Class<?> c,String n)throws Exception{Field f=c.getDeclaredField(n);f.setAccessible(true);return f;}
 static long at(String s)throws Exception{SimpleDateFormat f=new SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.US);f.setLenient(false);f.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));return f.parse(s).getTime();}
 static void check(boolean c,String m){if(!c)throw new AssertionError(m);}
 static DeviceSteward steward()throws Exception{return (DeviceSteward)field(PlayerService.class,"deviceSteward").get(service);}
 static void nativeFixture()throws Exception{
  field(OfflineTts.class,"synthesizer").set(null,new Synth());
  field(OfflineTts.class,"startSpeakingMethod").set(null,Synth.class.getMethod("start",String.class,Listener.class));
  field(OfflineTts.class,"stopSpeakingMethod").set(null,Synth.class.getMethod("stop"));
  field(OfflineTts.class,"pauseSpeakingMethod").set(null,Synth.class.getMethod("pause"));
  field(OfflineTts.class,"resumeSpeakingMethod").set(null,Synth.class.getMethod("resume"));
  field(OfflineTts.class,"synthListenerClass").set(null,Listener.class);
  field(OfflineTts.class,"isReady").setBoolean(null,true);
  field(OfflineTts.class,"appContext").set(null,null);
 }
 static void create()throws Exception{
  service=new PlayerService();Looper.runSync(()->service.onCreate());
  ((Handler)field(PlayerService.class,"stewardHandler").get(service)).removeCallbacksAndMessages(null);
 }
 static void settle()throws Exception{Thread.sleep(160);Looper.runSync(()->{});}
 static void route(String text)throws Exception{
  StandaloneBrain b=StandaloneBrain.getInstance(service);
  Looper.runSync(()->b.handleText(text,PlayerService.interactionGeneration()));
 }
 public static void main(String[] args)throws Exception{
  FixtureTransport.install();nativeFixture();
  new SharedPreferences().edit().putInt("volume_step",10).apply();AudioManager.volume=10;
  FixtureClock.now=at("2026-11-09 09:15:00");create();String mode=args[0];
  try {
   if("night-start-first-tick-day".equals(mode)){
    Looper.runSync(()->service.onDestroy());FixtureClock.now=at("2026-11-10 07:59:55");create();settle();
    check(AudioManager.volume==3,"positive control: cold night must begin at quiet step3");
    DeviceSteward d=steward();FixtureClock.now=at("2026-11-10 08:00:10");
    Looper.runSync(()->d.tick(FixtureClock.now));settle();
    check(!field(PlayerService.class,"nightMode").getBoolean(service)&&AudioManager.volume==10&&HardwareMixer.last==10,
      "first tick across 08:00 must leave startup night state and restore saved day step10");
   }else if("night-overtakes-pending-volume".equals(mode)){
    settle();FixtureClock.now=at("2026-11-09 21:59:59");AudioProfile.blockStep=13;
    AudioProfile.entered=new CountDownLatch(1);AudioProfile.release=new CountDownLatch(1);
    Looper.runSync(()->service.onStartCommand(new Intent(PlayerService.ACTION_VOL_UP),0,1));
    check(AudioProfile.entered.await(2,TimeUnit.SECONDS),"fixture volume task must enter apply");
    DeviceSteward d=steward();FixtureClock.now=at("2026-11-09 22:00:00");
    Looper.runSync(()->d.tick(FixtureClock.now));check(AudioManager.volume==3,"night transition must immediately be quiet");
    AudioProfile.blockStep=-1;AudioProfile.release.countDown();settle();Thread.sleep(160);Looper.runSync(()->{});
    check(field(PlayerService.class,"nightMode").getBoolean(service)&&AudioManager.volume==3&&HardwareMixer.last==3,
      "late daytime volume completion must not overwrite the new quiet night profile");
    check(new SharedPreferences().getInt("volume_step",-1)==10,"stale volume must not change saved day volume");
   }else if("alarm-reference-midnight".equals(mode)){
    DeviceSteward d=steward();FixtureClock.now=at("2026-11-09 23:59:50");
    Looper.runSync(()->d.tick(FixtureClock.now));settle();
    FixtureClock.now=at("2026-11-10 00:00:10");
    Looper.runSync(()->d.handleAlarm("明天早上8点叫我起床",PlayerService.interactionGeneration()));
    check("2026-11-11 08:00".equals(new SharedPreferences().getString("alarm_date","")),
      "tomorrow must use the command's current date, not the previous pre-midnight scheduler tick");
   }else if("legacy-envelope-whitelist".equals(mode)){
    Context.broadcasts.clear();
    for(int code:new int[]{103,107,109,110,100000}){
     service.applyBrainResponse("{\"ok\":true,\"face\":"+code+"}",PlayerService.interactionGeneration());settle();
    }
    for(Intent i:Context.broadcasts)if("com.gowild.action.face_gif".equals(i.getAction()))
      throw new AssertionError("legacy response must reject end-stage, device-mode and camera codes");
    service.applyBrainResponse("{\"ok\":true,\"face\":135}",PlayerService.interactionGeneration());settle();
    check(field(PlayerService.class,"completionFace").getInt(service)==135,"valid legacy emotion must update the completion selection");
   }else if("old-llm-over-new-story".equals(mode)){
    CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
    FixtureTransport.add("ai.newbee.bond",new FixtureTransport.Response("{\"choices\":[{\"message\":{\"content\":\"过期的旧回答\"}}]}",200,entered,release));
    route("公子小哥，帮我设计一个游戏规则");
    check(entered.await(2,TimeUnit.SECONDS),"old LLM request must be in flight");
    long before=PlayerService.interactionGeneration();route("公子小哥，讲三只小猪的故事");settle();
    MediaPlayer story=MediaPlayer.latest;long after=PlayerService.interactionGeneration();
    check(MediaPlayer.lastSource.contains("story_sanzhixiaozhu.mp3"),"new story request must route locally");
    release.countDown();settle();Thread.sleep(150);Looper.runSync(()->{});
    check(after>before&&story.playing&&!"过期的旧回答".equals(Synth.latestText),
      "new accepted command must supersede the old LLM result, never interrupt its new story");
   }else if("voice-conversation-hourly".equals(mode)){
    route("公子小哥");settle();MediaPlayer wake=MediaPlayer.latest;
    Looper.runSync(()->service.onCompletion(wake));
    check(service.isConversationActive(),"voice wake must update the same active gate used by the steward");
    FixtureClock.now=at("2026-11-09 09:00:10");DeviceSteward d=steward();
    Looper.runSync(()->d.tick(FixtureClock.now));settle();
    check(!MediaPlayer.lastSource.contains("hourly_9.mp3"),"hourly must not interrupt an active voice conversation");
   }else if("named-story-outranks-generic-listen".equals(mode)){
    FixtureTransport.add("music.163.com",new FixtureTransport.Response("{\"result\":{\"songs\":[{\"id\":11,\"name\":\"误选歌曲\"}]}}",200));
    route("公子小哥，我想听三只小猪");settle();
    check(MediaPlayer.lastSource.contains("story_sanzhixiaozhu.mp3")&&FixtureTransport.urls.isEmpty(),
      "named offline story must outrank generic listen/music without any network request");
   }else if("unknown-qa-incidental-listen".equals(mode)){
    FixtureTransport.add("music.163.com",new FixtureTransport.Response("{\"result\":{\"songs\":[{\"id\":11,\"name\":\"误选歌曲\"}]}}",200));
    FixtureTransport.add("ai.newbee.bond",new FixtureTransport.Response("{\"choices\":[{\"message\":{\"content\":\"树懒动作缓慢与节能有关。\"}}]}",200));
    route("公子小哥，听说树懒很慢，为什么树懒动作那么慢");settle();
    long answerDeadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
    while(!Synth.latestText.contains("树懒")&&System.nanoTime()<answerDeadline){Thread.sleep(20);Looper.runSync(()->{});}
    for(String url:FixtureTransport.urls)check(!url.contains("music.163.com"),"incidental 听说 in a question must not trigger music");
    check(Synth.latestText.contains("树懒"),"unknown question must use an answer path, not turn into a song");
   }else if("resume-keeps-existing-player".equals(mode)){
    Looper.runSync(()->service.playUrl("file:///data/local/tmp/stories/sample.mp3","故事"));settle();
    MediaPlayer existing=MediaPlayer.latest;route("暂停");
    check(!existing.playing,"positive control: paused media must stop rendering");
    route("公子小哥，继续播放");settle();
    check(existing.playing&&MediaPlayer.latest==existing,"resume command must retain and resume the paused player, not destroy it as a new reply");
   }else if("double-touch-wake-overrides".equals(mode)){
    TouchReceiver touch=new TouchReceiver(service);
    FixtureTransport.add("192.168.124.200",new FixtureTransport.Response("{}",200));
    Looper.runSync(()->touch.onReceive(service,new Intent("com.gowild.action.clickUp_action")));settle();
    check(MediaPlayer.lastSource.endsWith("/prompts/zaine.mp3"),"single touch must still play its local wake confirmation");
    check(service.isConversationActive(),"single touch must activate local conversation");
    FixtureTransport.add("192.168.124.200",new FixtureTransport.Response("{}",200));
    Looper.runSync(()->touch.onReceive(service,new Intent("com.gowild.action.clickUp_action")));settle();
    check(MediaPlayer.lastSource.contains("touch_double.mp3"),"asynchronous touch wake must not overwrite double-tap easter egg audio");
    check(service.isConversationActive(),"touch must keep the local conversation active");
   }else if("netease-music-kind".equals(mode)){
    Looper.runSync(()->service.playUrl("http://music.163.com/song/media/outer/url?id=11.mp3","歌曲"));settle();
    check(!PlayerService.isTTS&&!PlayerService.shouldSuppressMic(),"NetEase song media path is music, never TTS or permanent mic suppression");
    check(android.content.Context.latestActivity!=null,"actual music playback must launch the visualizer");
   }else if("hourly-unrelated-completion".equals(mode)){
    DeviceSteward d=steward();FixtureClock.now=at("2026-11-09 09:00:10");
    Looper.runSync(()->d.tick(FixtureClock.now));settle();
    check(MediaPlayer.latest==null&&!MediaPlayer.lastSource.contains("hourly_"),
      "shipped hourly-off policy must not create a periodic player");
    Looper.runSync(()->service.playForGeneration("file:///data/local/tmp/stories/sample.mp3","故事",PlayerService.interactionGeneration()));settle();
    MediaPlayer story=MediaPlayer.latest;check(story!=null&&story.playing,"positive control: unrelated story must start");
    Looper.runSync(()->service.onCompletion(story));settle();
    check(!"2026-11-9-9".equals(new SharedPreferences().getString("last_hourly_success","")),
      "unrelated media completion must never fabricate a disabled hourly success");
   }else throw new AssertionError("unknown case");
   System.out.println("PASS|"+mode);
  }finally{Looper.runSync(()->service.onDestroy());}
 }
}'''

CLASSES = ('PlayerService', 'StandaloneBrain', 'OfflineTts', 'DeviceSteward',
           'EmotionPolicy', 'EmotionReplies', 'TouchReceiver')


class CompanionBoundaryRegression(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='xiaobai-boundaries-',
                                               dir=os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))
        cls.work = Path(cls.temp.name)
        paths = []
        for name, text in STUBS.items():
            p = cls.work / name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(text, encoding='utf-8')
            paths.append(str(p))
        for name in CLASSES:
            original = ROOT / 'player/src/com/xiaobai/player' / (name + '.java')
            text = original.read_text(encoding='utf-8').replace('System.currentTimeMillis()', 'FixtureClock.now')
            if name == 'StandaloneBrain':
                text = text.replace('/data/local/tmp/xiaobai-config.json', str(cls.work / 'fixture-config.json'))
                text = text.replace('/data/local/tmp/xiaobai-qa.json', str(cls.work / 'fixture-qa.json'))
            p = cls.work / 'com/xiaobai/player' / (name + '.java')
            p.write_text(text, encoding='utf-8')
            paths.append(str(p))
        (cls.work / 'fixture-config.json').write_text('{"llm_api_key":"[REDACTED]"}')
        (cls.work / 'fixture-qa.json').write_text('[]')
        r = subprocess.run(['javac', '-encoding', 'UTF-8', '-d', str(cls.work), *paths],
                           capture_output=True, text=True, timeout=35)
        if r.returncode:
            raise RuntimeError(r.stdout + r.stderr)

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def run_case(self, case):
        r = subprocess.run(['java', '-cp', str(self.work), 'BoundaryHarness', case],
                           capture_output=True, text=True, timeout=8)
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)
        self.assertIn('PASS|' + case, r.stdout)

    def test_unrelated_media_completion_never_marks_hourly_success(self):
        self.run_case('hourly-unrelated-completion')

    def test_netease_song_url_is_music_not_tts(self):
        self.run_case('netease-music-kind')

    def test_double_touch_retains_easter_egg_prompt(self):
        self.run_case('double-touch-wake-overrides')

    def test_resume_keeps_and_resumes_existing_player(self):
        self.run_case('resume-keeps-existing-player')

    def test_incidental_listen_in_unknown_question_never_starts_music(self):
        self.run_case('unknown-qa-incidental-listen')

    def test_named_story_outranks_generic_listen(self):
        self.run_case('named-story-outranks-generic-listen')

    def test_voice_conversation_blocks_hourly_reminder(self):
        self.run_case('voice-conversation-hourly')

    def test_new_story_supersedes_old_inflight_llm(self):
        self.run_case('old-llm-over-new-story')

    def test_legacy_envelope_cannot_bypass_face_whitelist(self):
        self.run_case('legacy-envelope-whitelist')

    def test_alarm_tomorrow_uses_command_clock_across_midnight(self):
        self.run_case('alarm-reference-midnight')

    def test_night_policy_cancels_late_daytime_volume(self):
        self.run_case('night-overtakes-pending-volume')

    def test_cold_night_recovers_even_if_first_tick_crosses_day(self):
        self.run_case('night-start-first-tick-day')


if __name__ == '__main__':
    unittest.main(verbosity=2)
