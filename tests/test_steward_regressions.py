"""Exercise the legacy enabled-hourly policy on a local release-8 JVM.

The shipped DeviceSteward has a compile-time false hourly flag. Only this
historical-policy fixture flips that flag in its scratch copy to preserve the
strict scheduling/completion/persistence regressions. It is NOT evidence that
the shipped default emits chimes. test_hourly_disabled verifies that default
verbatim. Android/PlayerService/clock are explicit doubles; no device/network.
"""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'player/src/com/xiaobai/player/DeviceSteward.java'
SCRATCH = Path(os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))

STUBS = {
    'android/content/SharedPreferences.java': r'''package android.content;
public interface SharedPreferences {
 long getLong(String k,long d); String getString(String k,String d);
 boolean getBoolean(String k,boolean d); int getInt(String k,int d);
 boolean contains(String k); Editor edit();
 interface Editor {
  Editor putLong(String k,long v); Editor putString(String k,String v);
  Editor putBoolean(String k,boolean v); Editor putInt(String k,int v);
  Editor remove(String k); boolean commit(); void apply();
 }
}''',
    'android/content/Context.java': r'''package android.content;
import java.io.*;import java.util.*;
public class Context {
 public static final int MODE_PRIVATE=0;
 private static final Map<String,Prefs> STORES=new HashMap<String,Prefs>();
 public static boolean failCommit=false; public static int commits=0;
 public Context getApplicationContext(){return this;}
 public SharedPreferences getSharedPreferences(String n,int mode){
  if(mode!=MODE_PRIVATE)throw new AssertionError("Preferences must be app-private");
  Prefs p=STORES.get(n);if(p==null){p=new Prefs(n);STORES.put(n,p);}return p;
 }
 public static Map<String,String> snapshot(){Map<String,String> m=new TreeMap<String,String>();for(Prefs p:STORES.values())for(String k:p.data.stringPropertyNames())m.put(k,p.data.getProperty(k));return m;}
 private static class Prefs implements SharedPreferences {
  Properties data=new Properties();final File file;
  Prefs(String n){File dir=new File(System.getProperty("steward.fixture.dir"));dir.mkdirs();file=new File(dir,n+".properties");if(file.exists())try{FileInputStream in=new FileInputStream(file);try{data.load(in);}finally{in.close();}}catch(IOException e){throw new AssertionError(e);}}
  public long getLong(String k,long d){String v=data.getProperty(k);return v==null?d:Long.parseLong(v);}
  public int getInt(String k,int d){String v=data.getProperty(k);return v==null?d:Integer.parseInt(v);}
  public String getString(String k,String d){return data.getProperty(k,d);}
  public boolean getBoolean(String k,boolean d){String v=data.getProperty(k);return v==null?d:Boolean.parseBoolean(v);}
  public boolean contains(String k){return data.containsKey(k);}public Editor edit(){return new Edit();}
  private class Edit implements Editor {
   final Map<String,String> changes=new HashMap<String,String>();
   public Editor putLong(String k,long v){changes.put(k,Long.toString(v));return this;}
   public Editor putInt(String k,int v){changes.put(k,Integer.toString(v));return this;}
   public Editor putBoolean(String k,boolean v){changes.put(k,Boolean.toString(v));return this;}
   public Editor putString(String k,String v){changes.put(k,v);return this;}
   public Editor remove(String k){changes.put(k,null);return this;}
   public boolean commit(){commits++;if(failCommit)return false;Properties next=new Properties();next.putAll(data);for(Map.Entry<String,String> e:changes.entrySet())if(e.getValue()==null)next.remove(e.getKey());else next.setProperty(e.getKey(),e.getValue());try{FileOutputStream out=new FileOutputStream(file);try{next.store(out,"explicit local Android preferences boundary");}finally{out.close();}}catch(IOException e){return false;}data=next;return true;}
   public void apply(){commit();}
  }
 }
}''',
    'android/content/Intent.java': r'''package android.content;
import java.util.*;
public class Intent {
 private final String action;private final Map<String,Object> extras=new HashMap<String,Object>();
 public Intent(String a){action=a;}public String getAction(){return action;}
 public Intent putExtra(String k,int v){extras.put(k,Integer.valueOf(v));return this;}
 public Intent putExtra(String k,String v){extras.put(k,v);return this;}
 public Intent putExtra(String k,boolean v){extras.put(k,Boolean.valueOf(v));return this;}
 public int getIntExtra(String k,int d){Object v=extras.get(k);return v instanceof Integer?((Integer)v).intValue():d;}
 public String getStringExtra(String k){Object v=extras.get(k);return v==null?null:String.valueOf(v);}
}''',
    'android/os/Looper.java': r'''package android.os;
public class Looper {
 private static final Thread MAIN_THREAD=Thread.currentThread();private static final Looper MAIN=new Looper();
 public static Looper getMainLooper(){return MAIN;}
 public static Looper myLooper(){return Thread.currentThread()==MAIN_THREAD?MAIN:null;}
 public static void check(){if(myLooper()!=MAIN)throw new AssertionError("Effect must execute on main");}
}''',
    'android/util/Log.java': r'''package android.util;
public class Log {public static int i(String t,String m){return 0;}public static int w(String t,String m){return 0;}public static int e(String t,String m){return 0;}}''',
    'com/xiaobai/player/FixtureClock.java': '''package com.xiaobai.player;
public final class FixtureClock {public static long now=System.currentTimeMillis();}''',
    'com/xiaobai/player/PlayerService.java': r'''package com.xiaobai.player;
import android.content.*;import java.util.*;
public class PlayerService extends Context {
 private static PlayerService current;private static long generation=1;
 public boolean alive=true,busy=false,conversation=false,night=false,invalidateNight=false;
 public int volume=11,savedVolume=11,face=104,savedFace=104;
 public String busyKind="";
 public final List<String> events=new ArrayList<String>();
 public PlayerService(){current=this;}
 public static long interactionGeneration(){return generation;}
 public static void stop(){generation++;if(current!=null){current.busy=false;current.busyKind="";}}
 public boolean acceptsInteraction(long g){return alive&&current==this&&g==generation;}
 public boolean isMediaBusy(){return busy||busyKind.length()>0;}
 public boolean isConversationActive(){return conversation;}
 public void speakForGeneration(String text,long g){android.os.Looper.check();if(acceptsInteraction(g)){events.add("SPEAK|"+text);busy=true;}}
 public void playForGeneration(String url,String title,long g){android.os.Looper.check();if(acceptsInteraction(g)){events.add("PLAY|"+url+"|"+title);busy=true;}}
 public void emitForGeneration(Intent intent,long g){android.os.Looper.check();if(acceptsInteraction(g))events.add("EMIT|"+intent.getAction()+"|"+intent.getIntExtra("status",-1));}
 public void setNightMode(boolean enabled){android.os.Looper.check();if(night!=enabled){if(enabled){savedVolume=volume;savedFace=face;volume=2;face=102;if(invalidateNight)stop();}else{volume=savedVolume;face=savedFace;}night=enabled;}events.add("NIGHT|"+enabled);}
 public void finish(){busy=false;busyKind="";}
 public void destroyService(){alive=false;stop();}
 public void clear(){events.clear();}
}''',
}

CASE_BODIES = {
    'hourly_09_local': r'''
 PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);
 d.tick(at("2026-11-09 09:00:00"));
 check(count(p,"PLAY|")==1,"09:00 must schedule exactly one local prerecorded chime");
 check(join(p).contains("file:///data/local/tmp/prompts/hourly_9.mp3"),"hourly audio must use the local prerecorded path");
 check(count(p,"SPEAK|")==0,"hourly audio must not require native TTS");
''',
}

HARNESS_TEMPLATE = r'''package com.xiaobai.player;
import android.content.Context;import java.text.*;import java.util.*;
public class StewardHarness {
 static long at(String s)throws Exception{SimpleDateFormat f=new SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.US);f.setLenient(false);f.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));return f.parse(s).getTime();}
 static void check(boolean condition,String message){if(!condition)throw new AssertionError(message);}
 static int count(PlayerService p,String prefix){int n=0;for(String e:p.events)if(e.startsWith(prefix))n++;return n;}
 static String join(PlayerService p){return p.events.toString();}
 static void tick(DeviceSteward d,long when){FixtureClock.now=when;d.tick(when);}
 static void completed(DeviceSteward d,PlayerService p,boolean ok,long when){FixtureClock.now=when;p.finish();d.onSpeechCompleted(ok,when);}
 static boolean alarm(DeviceSteward d,String text,long generation)throws Exception{try{return ((Boolean)d.getClass().getMethod("handleAlarm",String.class,Long.TYPE).invoke(d,text,Long.valueOf(generation))).booleanValue();}catch(NoSuchMethodException e){throw new AssertionError("public handleAlarm(String,long) is missing");}}
 static void destroy(DeviceSteward d)throws Exception{try{d.getClass().getMethod("destroy").invoke(d);}catch(NoSuchMethodException e){throw new AssertionError("public destroy() is missing");}}
 public static void main(String[] args)throws Exception {
  TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"));
  String mode=args[0];
  __CASES__
  else throw new AssertionError("Unknown test case: "+mode);
  System.out.println("PASS|"+mode);
 }
}
'''


class DeviceStewardRegressions(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        SCRATCH.mkdir(parents=True, exist_ok=True)
        cls._tmp = tempfile.TemporaryDirectory(prefix='steward-regressions-', dir=SCRATCH)
        cls.work = Path(cls._tmp.name)
        cls._compiled = False

    @classmethod
    def tearDownClass(cls):
        cls._tmp.cleanup()

    def compile_fixture(self):
        self.assertTrue(SOURCE.is_file(), 'DeviceSteward.java is missing: the steward feature is not implemented')
        if self.__class__._compiled:
            return
        cases = '\n'.join(('if' if i == 0 else 'else if') + '("' + name + '".equals(mode)){' + body + '\n}'
                          for i, (name, body) in enumerate(CASE_BODIES.items()))
        # Clock is an explicit boundary: each test tick advances both the injected
        # command clock and scheduler epoch, while assertions may parse any date.
        import re
        cases = re.sub(r'\b([A-Za-z_][A-Za-z_0-9]*)\.tick\(', r'tick(\1,', cases)
        sources = dict(STUBS)
        sources['com/xiaobai/player/StewardHarness.java'] = HARNESS_TEMPLATE.replace('__CASES__', cases)
        source = SOURCE.read_text(encoding='utf-8')
        disabled_flag = 'private static final boolean HOURLY_CHIMES_ENABLED = false;'
        self.assertIn(disabled_flag, source, 'The shipped default must remain hourly-off')
        # Preserve historical enabled-policy tests without adding any production
        # runtime enable route. Default/installation coverage uses verbatim false.
        sources['com/xiaobai/player/DeviceSteward.java'] = source.replace(
            disabled_flag, 'private static final boolean HOURLY_CHIMES_ENABLED = true;', 1
        ).replace('System.currentTimeMillis()', 'FixtureClock.now')
        paths = []
        for name, content in sources.items():
            path = self.work / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content, encoding='utf-8')
            paths.append(str(path))
        result = subprocess.run(['javac', '--release', '8', '-Xlint:-options', '-d', str(self.work), *paths],
                                capture_output=True, text=True, timeout=40)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.__class__._compiled = True

    def run_case(self, name, prefs=None):
        self.compile_fixture()
        prefs = prefs or self.work / ('prefs-' + name)
        result = subprocess.run(['java', '-Dsteward.fixture.dir=' + str(prefs), '-cp', str(self.work),
                                 'com.xiaobai.player.StewardHarness', name],
                                capture_output=True, text=True, timeout=8)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('PASS|' + name, result.stdout)
        return result

    def test_hourly_09_local(self):
        self.run_case('hourly_09_local')

    def test_alarm_persistence_across_separate_jvms(self):
        prefs = self.work / 'prefs-process-restart'
        for phase in ('_phase_set', '_phase_fire', '_phase_consumed'):
            self.run_case(phase, prefs)

    def test_cancel_persistence_across_separate_jvms(self):
        prefs = self.work / 'prefs-process-cancel'
        for phase in ('_phase_set', '_phase_cancel', '_phase_consumed'):
            self.run_case(phase, prefs)

    def test_hourly_success_persistence_across_separate_jvms(self):
        prefs = self.work / 'prefs-process-hourly'
        for phase in ('_phase_hour_success', '_phase_hour_restored'):
            self.run_case(phase, prefs)


CASE_BODIES.update({
    'hourly_window_beijing': r'''
 PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);
 for(int hour=0;hour<24;hour++){
  p.clear();p.finish();long t=at(String.format(Locale.US,"2026-11-09 %02d:00:00",hour));d.tick(t);
  boolean expected=hour>=9&&hour<=21;
  check(count(p,"PLAY|")== (expected?1:0),"Strict Beijing hourly window failed at "+hour+": "+join(p));
  if(expected){check(join(p).contains("hourly_"+hour+".mp3"),"wrong local hour prompt");completed(d,p,true,t+1000);}
 }
 p.clear();p.finish();d.tick(at("2026-11-10 09:01:00"));
 check(count(p,"PLAY|")==0,"minute 1 is not the hourly window");
''',
})

CASE_BODIES.update({
    'busy_and_active_interaction': r'''
 PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);long t=at("2026-11-09 09:00:00");
 String[] states={"preparing","playing","paused","native_tts","pending_tts","audio_focus","volume_pending"};
 for(String state:states){p.clear();p.busyKind=state;d.tick(t);check(p.events.isEmpty(),"busy "+state+" must suppress every tick effect: "+join(p));}
 p.busyKind="";p.conversation=true;d.tick(t);check(p.events.isEmpty(),"active interaction must suppress periodic effects");
 p.conversation=false;d.tick(t);check(count(p,"PLAY|")==1,"idle transition during minute 0 must still chime");
''',
})

CASE_BODIES.update({
    'hourly_completion_is_success_marker': r'''
 PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);long t=at("2026-11-09 09:00:00");
 d.tick(t);p.finish();d.tick(t+1000);
 check(count(p,"PLAY|")==1,"a dispatched announcement awaiting completion must not be duplicated");
 check(!Context.snapshot().containsKey("last_hourly_success"),"dispatch is not confirmed sound; no success marker before completion");
 completed(d,p,false,t+2000);d.tick(t+10000);
 check(count(p,"PLAY|")==2,"failed local playback must remain retryable during the hour window");
 check(!Context.snapshot().containsKey("last_hourly_success"),"failure must not commit hourly success");
 completed(d,p,true,t+11000);d.tick(t+15000);
 check(count(p,"PLAY|")==2,"successful hour must not repeat");
 check(Context.snapshot().containsKey("last_hourly_success"),"successful completion must durably commit the date-and-hour marker");
 d.tick(at("2026-11-10 09:00:00"));check(count(p,"PLAY|")==3,"the same hour on the next Beijing date must run");
''',
})

CASE_BODIES.update({
    'night_transition_restores_original_state': r'''
 PlayerService p=new PlayerService();p.volume=11;p.face=137;DeviceSteward d=new DeviceSteward(p);
 d.tick(at("2026-11-09 21:30:00"));check(count(p,"NIGHT|")==0,"day startup must not keep resetting night mode");
 d.tick(at("2026-11-09 22:00:00"));check(p.night&&p.volume==2&&p.face==102,"22:00 must request low-volume closed-eyes night mode");
 for(int i=0;i<12;i++)d.tick(at("2026-11-09 22:00:00")+i*30000);
 d.tick(at("2026-11-10 07:59:59"));check(count(p,"NIGHT|")==1,"night volume must be changed once, not every tick");
 d.tick(at("2026-11-10 08:00:00"));check(!p.night&&p.volume==11&&p.face==137,"08:00 must restore the user's original volume and state through the parent API");
 d.tick(at("2026-11-10 08:30:00"));check(count(p,"NIGHT|")==2,"day restoration must be edge-triggered");
 check(count(p,"PLAY|")==0&&count(p,"SPEAK|")==0,"night and 08:00 transitions must stay silent");
''',
    'night_busy_silent': r'''
 PlayerService p=new PlayerService();p.invalidateNight=true;DeviceSteward d=new DeviceSteward(p);
 long old=PlayerService.interactionGeneration();p.busyKind="paused";p.conversation=true;
 d.tick(at("2026-11-09 22:00:00"));check(p.night,"22:00 must enter night without waiting all evening for existing media or conversation");
 check(PlayerService.interactionGeneration()>old,"parent night_sleep transition invalidates old media generation");
 check(count(p,"NIGHT|")==1&&count(p,"PLAY|")==0&&count(p,"SPEAK|")==0,"busy night transition must be silent and stage volume once");
 d.tick(at("2026-11-09 22:00:30"));check(count(p,"NIGHT|")==1,"no per-tick reapplication of volume");
''',
})

CASE_BODIES.update({
    'alarm_tomorrow_persists_beijing_date': r'''
 PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);d.tick(at("2026-12-31 16:30:00"));p.clear();
 check(alarm(d,"明天早上8点叫我起床",PlayerService.interactionGeneration()),"explicit voice alarm must be recognized");
 Map<String,String> saved=Context.snapshot();
 check(Long.toString(at("2027-01-01 08:00:00")).equals(saved.get("alarm_at")),"alarm epoch must be the following Beijing calendar date, not JVM local date: "+saved);
 check("Asia/Shanghai".equals(saved.get("alarm_zone")),"persisted alarm must explicitly retain its time zone");
 check("2027-01-01 08:00".equals(saved.get("alarm_date")),"persisted alarm must explicitly retain its local date and time");
 check("true".equals(saved.get("alarm_enabled")),"explicit alarm must be durably enabled before confirmation");
 check(join(p).contains("2027年1月1日")&&join(p).contains("8点")&&join(p).contains("北京时间"),"confirmation must state the exact Beijing date and time: "+join(p));
''',
})

CASE_BODIES.update({
    'cancel_alarm_is_persistent_and_unknown_is_silent': r'''
 PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);d.tick(at("2026-11-09 10:10:00"));
 check(alarm(d,"明天早上8点叫我起床",PlayerService.interactionGeneration()),"set alarm prerequisite");p.finish();p.clear();
 check(alarm(d,"取消闹钟",PlayerService.interactionGeneration()),"cancel must be recognized");
 check("false".equals(Context.snapshot().get("alarm_enabled")),"cancel must durably disable the alarm");
 check(join(p).contains("取消"),"cancel must confirm the actual persistent operation");p.finish();p.clear();int writes=Context.commits;
 String[] unknown={"你好","讲个故事","你有什么闹钟","我不想取消闹钟","明天早上8点天气怎么样","",null};
 for(String text:unknown)check(!alarm(d,text,PlayerService.interactionGeneration()),"ordinary or ambiguous utterance must not be consumed: "+text);
 check(p.events.isEmpty()&&Context.commits==writes,"unrecognized text must not speak, play or mutate preferences");
 d.tick(at("2026-11-10 08:00:00"));check(count(p,"PLAY|")==0,"cancelled alarm must never ring");
''',
})

CASE_BODIES.update({
    'alarm_fires_once_after_restart': r'''
 PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);d.tick(at("2026-11-09 16:30:00"));
 check(alarm(d,"明天早上8点叫我起床",PlayerService.interactionGeneration()),"set alarm");p.finish();p.clear();
 PlayerService restarted=new PlayerService();DeviceSteward restored=new DeviceSteward(restarted);
 restored.tick(at("2026-11-10 07:59:59"));check(count(restarted,"PLAY|")==0,"must not fire before exact Beijing due epoch");
 restored.tick(at("2026-11-10 08:00:00"));check(count(restarted,"PLAY|")==1,"persisted one-shot alarm must fire after steward/service recreation");
 check(join(restarted).contains("file:///data/local/tmp/prompts/alarm_ring.mp3"),"alarm must be an offline ring, not failing native TTS");
 check("false".equals(Context.snapshot().get("alarm_enabled")),"alarm must durably claim one-shot delivery before dispatch");
 completed(restored,restarted,true,at("2026-11-10 08:00:05"));restored.tick(at("2026-11-10 08:00:30"));
 check(count(restarted,"PLAY|")==1,"one-shot alarm must not repeat after completion");
 PlayerService again=new PlayerService();DeviceSteward againRestored=new DeviceSteward(again);againRestored.tick(at("2026-11-10 08:00:40"));
 check(count(again,"PLAY|")==0,"consumed alarm must stay consumed across further restarts");
''',
    'alarm_waits_for_busy_and_conversation': r'''
 PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);d.tick(at("2026-11-09 16:30:00"));
 alarm(d,"明天早上8点叫我起床",PlayerService.interactionGeneration());p.finish();p.clear();
 p.busyKind="native_tts";d.tick(at("2026-11-10 08:00:00"));check(p.events.isEmpty(),"due alarm must wait for all media busy");
 p.busyKind="";p.conversation=true;d.tick(at("2026-11-10 08:00:30"));check(p.events.isEmpty(),"due alarm must wait for active interaction");
 check("true".equals(Context.snapshot().get("alarm_enabled")),"deferred alarm must not be consumed");
 p.conversation=false;d.tick(at("2026-11-10 08:01:00"));check(count(p,"PLAY|")==1,"overdue explicit alarm must dispatch once at the next idle tick");
''',
})

CASE_BODIES.update({
    'destroy_and_stop_discard_stale_work': r'''
 PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);long t=at("2026-11-09 09:00:00");d.tick(t);p.finish();p.clear();
 long old=PlayerService.interactionGeneration();PlayerService.stop();
 check(!alarm(d,"明天早上8点叫我起床",old),"stale voice generation must not create an alarm");
 d.onSpeechCompleted(true,t+2000);check(!Context.snapshot().containsKey("last_hourly_success"),"completion from stopped work must not commit success");
 d.tick(t+5000);check(count(p,"PLAY|")==0,"stopped scheduled chime must not restart within its hour");
 d.tick(at("2026-11-09 10:00:00"));check(count(p,"PLAY|")==1,"later genuinely new hour can still be scheduled");
 p.finish();p.clear();destroy(d);int writes=Context.commits;
 d.tick(at("2026-11-09 22:00:00"));d.onSpeechCompleted(true,at("2026-11-09 22:00:01"));
 check(!alarm(d,"明天早上8点叫我起床",PlayerService.interactionGeneration()),"destroyed steward must reject voice alarms");
 check(p.events.isEmpty()&&writes==Context.commits,"destroyed steward cannot change volume, speak, play or commit stale callbacks");
''',
})

CASE_BODIES.update({
    'alarm_chinese_clock_and_night_override': r'''
 PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);d.tick(at("2026-11-09 16:30:00"));
 check(alarm(d,"明天早上八点半叫我起床",PlayerService.interactionGeneration()),"Chinese numerals and half hour must parse");
 check(Long.toString(at("2026-11-10 08:30:00")).equals(Context.snapshot().get("alarm_at")),"Chinese numeral half-hour must persist exact epoch");p.finish();
 check(alarm(d,"明天凌晨3点叫我起床",PlayerService.interactionGeneration()),"explicit night alarm must parse");p.finish();p.clear();
 d.tick(at("2026-11-09 22:00:00"));check(p.night,"night prerequisite");p.clear();
 d.tick(at("2026-11-10 03:00:00"));check(count(p,"PLAY|")==1,"night must not silently suppress an explicitly requested alarm");
 check(!p.night&&p.volume==11,"night alarm must temporarily restore user volume rather than force silence or fixed volume");
 d.tick(at("2026-11-10 03:00:02"));check(!p.night&&count(p,"PLAY|")==1,"night policy must not stop an explicit alarm while it is still ringing");
 completed(d,p,true,at("2026-11-10 03:00:05"));d.tick(at("2026-11-10 03:00:30"));check(p.night,"night mode must resume after explicit alarm completes");
''',
    'alarm_invalid_time_is_not_scheduled': r'''
 PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);d.tick(at("2026-11-09 16:30:00"));p.clear();
 check(alarm(d,"明天早上25点叫我起床",PlayerService.interactionGeneration()),"recognized malformed alarm must receive local rejection");
 check(!"true".equals(Context.snapshot().get("alarm_enabled")),"invalid hour must never silently normalize to another date");
 check(join(p).contains("时间")&&!join(p).contains("已设置"),"invalid clock must not falsely confirm an alarm");
''',
})


CASE_BODIES.update({
    'write_failure_is_explicit_and_preserves_alarm': r'''
 PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);d.tick(at("2026-11-09 16:30:00"));Context.failCommit=true;
 check(alarm(d,"明天早上8点叫我起床",PlayerService.interactionGeneration()),"set command is consumed even if storage fails");
 check(join(p).contains("保存失败")&&!join(p).contains("已设置"),"failed persistence must report failure, never false success or silence");
 Context.failCommit=false;p.finish();p.clear();alarm(d,"明天早上8点叫我起床",PlayerService.interactionGeneration());p.finish();p.clear();Context.failCommit=true;
 alarm(d,"取消闹钟",PlayerService.interactionGeneration());check(join(p).contains("保存失败")&&!join(p).contains("已取消"),"failed cancellation must not falsely acknowledge");p.finish();p.clear();
 d.tick(at("2026-11-10 08:00:00"));check(count(p,"PLAY|")==0,"do not dispatch an alarm if its durable one-shot claim fails");
 Context.failCommit=false;d.tick(at("2026-11-10 08:00:30"));check(count(p,"PLAY|")==1,"storage recovery must still deliver the unconsumed alarm");
''',
})

CASE_BODIES.update({
    'missing_completion_does_not_freeze_next_hour': r'''
 PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);long t=at("2026-11-09 09:00:00");d.tick(t);p.finish();
 d.tick(at("2026-11-09 10:00:00"));check(count(p,"PLAY|")==2,"lost completion must not block all future hours indefinitely");
 check(!Context.snapshot().containsKey("last_hourly_success"),"completion timeout is not a successful chime");
''',
    'night_alarm_reacquires_generation': r'''
 PlayerService p=new PlayerService();p.invalidateNight=true;DeviceSteward d=new DeviceSteward(p);d.tick(at("2026-11-09 16:30:00"));
 alarm(d,"明天凌晨3点叫我起床",PlayerService.interactionGeneration());p.finish();p.clear();
 PlayerService cold=new PlayerService();cold.invalidateNight=true;DeviceSteward restored=new DeviceSteward(cold);long before=PlayerService.interactionGeneration();
 restored.tick(at("2026-11-10 03:00:00"));check(PlayerService.interactionGeneration()>before,"positive control: entering night invalidates old generation");
 check(count(cold,"PLAY|")==1,"alarm must reacquire generation after parent's night_sleep stop");
 check(!cold.night&&cold.volume==11,"cold-start night alarm must preserve user's chosen volume");
''',
    'late_alarm_completion_after_stop_is_inert': r'''
 PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);d.tick(at("2026-11-09 16:30:00"));
 alarm(d,"明天凌晨3点叫我起床",PlayerService.interactionGeneration());p.finish();d.tick(at("2026-11-09 22:00:00"));d.tick(at("2026-11-10 03:00:00"));
 PlayerService.stop();p.clear();p.conversation=true;d.onSpeechCompleted(true,at("2026-11-10 03:00:02"));
 check(p.events.isEmpty(),"late stopped alarm callback must not re-enter night and interrupt new conversation");
''',
})

CASE_BODIES.update({
    'hourly_stale_success_while_other_media_busy': r'''
 PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);long t=at("2026-11-09 09:00:00");d.tick(t);
 p.busyKind="other_media";d.onSpeechCompleted(true,t+1000);
 check(!Context.snapshot().containsKey("last_hourly_success"),"completion while another media owner is busy must not be attributed to an hourly chime");
 p.finish();d.onSpeechCompleted(true,t+2000);check(Context.snapshot().containsKey("last_hourly_success"),"current idle completion is a positive control");
''',
})


CASE_BODIES.update({
    '_phase_set': r'''
 PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);d.tick(at("2026-11-09 16:30:00"));
 check(alarm(d,"明天早上8点叫我起床",PlayerService.interactionGeneration()),"set process prerequisite");
 check("true".equals(Context.snapshot().get("alarm_enabled")),"write must land on private preferences boundary");
''',
    '_phase_fire': r'''
 PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);d.tick(at("2026-11-10 08:00:00"));
 check(count(p,"PLAY|")==1&&join(p).contains("alarm_ring.mp3"),"new JVM must load and fire the persisted alarm");
''',
    '_phase_cancel': r'''
 PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);
 check(alarm(d,"取消闹钟",PlayerService.interactionGeneration()),"new JVM must persist cancellation");
''',
    '_phase_consumed': r'''
 PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);d.tick(at("2026-11-10 08:00:30"));
 check(count(p,"PLAY|")==0,"another JVM must not replay a cancelled or consumed alarm");
''',
    '_phase_hour_success': r'''
 PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);long t=at("2026-11-09 09:00:00");d.tick(t);completed(d,p,true,t+2000);
 check(Context.snapshot().containsKey("last_hourly_success"),"hourly success persistence positive control");
''',
    '_phase_hour_restored': r'''
 PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);d.tick(at("2026-11-09 09:00:30"));
 check(count(p,"PLAY|")==0,"new JVM must not repeat already successful date-hour");
 d.tick(at("2026-11-10 09:00:00"));check(count(p,"PLAY|")==1,"new JVM must permit next Beijing day's chime");
''',
})

CASE_BODIES.update({
    'alarm_acknowledgement_does_not_complete_hourly': r'''
 PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);long t=at("2026-11-09 09:00:00");d.tick(t);p.finish();
 alarm(d,"明天早上8点叫我起床",PlayerService.interactionGeneration());completed(d,p,true,t+2000);
 check(!Context.snapshot().containsKey("last_hourly_success"),"an alarm-confirmation utterance must not commit a pending hourly chime's success marker");
 d.tick(t+5000);check(count(p,"PLAY|")==1,"abandoned hour must not restart after an intervening explicit command");
''',
})


def _steward_case_test(name):
    def test(self):
        self.run_case(name)
    test.__name__ = 'test_' + name
    return test


for _steward_case in CASE_BODIES:
    if not _steward_case.startswith('_phase_') and not hasattr(DeviceStewardRegressions, 'test_' + _steward_case):
        setattr(DeviceStewardRegressions, 'test_' + _steward_case, _steward_case_test(_steward_case))


# Historical enabled-policy evidence boundary (scratch-only flag override above):
# The shipped default is independently tested by test_hourly_disabled.py; none of
# the enabled-hourly assertions below establish current automatic playback.
# - Beijing timezone is explicit, even with JVM default America/Los_Angeles.
# - Hourly minute-zero window is strictly 09..21, never 08, date-aware and local.
# - 22..07 night transition now precedes media/conversation gates, by final parent
#   direction; setNightMode owns the stop, original volume/face and async readback.
#   Child never picks a volume step; double values are fixture behavior, not proof
#   of real AudioManager/mixer/closed-eyes effects. Edge changes stage only once.
# - Explicit night alarm temporarily restores user volume, is not stopped by the
#   next busy tick, and resumes night on a current, idle completion or later tick.
# - Alarm set/cancel are private committed preferences, explicit epoch/date/zone,
#   one slot, replace-on-set, one-shot dispatch. Separate JVMs verify disk reload.
# - Idle gates cover preparing/playing/paused/native/pending TTS and conversation;
#   the real parent's completeness for isMediaBusy remains an integration duty.
# - STOP generation/destroy guard callbacks and effects. An alarm confirmation
#   cancels pending hourly attribution. Parent must also invalidate the generation
#   and discard callbacks for unrelated replacement media: this public completion
#   API has no utterance token and cannot independently identify every idle reply.
# - Successful scheduling != audible completion: hourly success is written only
#   after onSpeechCompleted(true) from current released playback. Error retries
#   after 5s within minute zero; missing completion expires without success.
# - Alarm at-most-once is a committed pre-dispatch claim, NOT exactly-once sound:
#   crash/start/error after that claim may lose the ring. No false sound-success
#   assertion is made. Child does not create the local audio assets; parent must
#   supply hourly_9..hourly_21.mp3 and alarm_ring.mp3 before physical acceptance.
# - Native TTS confirmations, APK/API19 linkage, actual speaker, volume readback,
#   eyes, wake-from-poweroff and acoustic behavior are NOT physically accepted.
# - No ADB, network, credentials, installs or device/production service actions.
# - javac21 cannot --release7; --release8 checks compilation using only pre-API19
#   Java/Android signatures. This is not an Android4.4 APK/device compile claim.
#
# Observed vertical RED -> GREEN record (actual local unittest runs):
# 01 Missing file: 1 FAIL ('DeviceSteward.java is missing') -> 1/1 PASS.
# 02 Strict Beijing hour range: 10:00 missing -> 2/2 PASS.
# 03 Media/interaction gates: preparing emitted PLAY -> 3/3 PASS.
# 04 Completion marker: pending dispatch duplicated -> 4/4 PASS.
# 05 Night edge/restoration: 2 behavior FAILs -> 6/6 PASS.
# 06 Persistent exact tomorrow date: public handleAlarm missing -> 7/7 PASS.
# 07 Cancel/unknown: cancellation unrecognized -> 8/8 PASS.
# 08 Recreated alarm + idle deferral: 2 behavior FAILs -> 10/10 PASS.
# 09 STOP/destroy: stopped pending chime froze next hour -> 11/11 PASS.
# 10 Chinese clock/night alarm + invalid clock: 2 FAILs -> 13/13 PASS.
# 11 Persistence failure: missing explicit failure -> 14/14 PASS.
# 12 Lost completion + stale night callback: 2 FAILs -> 17/17 PASS;
#    night-generation test was an immediately passing positive regression check.
# 13 Unrelated busy-media completion falsely committed hourly -> 18/18 PASS.
# 14 Separate-JVM persistence adds positive regression checks -> 21/21 PASS.
# 15 Parent changed 22:00 priority: night_busy_silent FAIL -> 21/21 PASS.
# 16 Alarm-acknowledgment falsely completed hourly: 1 FAIL -> 22/22 PASS.
# Infrastructure-only mismatch: --release7 unsupported (not feature RED), repaired
# to the available --release8 without downloads. No pytest is installed: unittest
# runs directly with PYTHONDONTWRITEBYTECODE=1 to avoid repository cache writes.
if __name__ == '__main__':
    unittest.main(verbosity=2)
