"""Default hourly chime policy, real DeviceSteward + explicit JVM doubles.

No ADB, network, JNI, speaker, mixer or running Android service. Clock and
SharedPreferences are fixture boundaries. The public production constructor
is used unchanged; these tests must not enable the legacy hourly feature.
"""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from test_steward_regressions import STUBS as STEWARD_STUBS

ROOT = Path(__file__).resolve().parents[1]
STUBS = dict(STEWARD_STUBS)
STUBS['com/xiaobai/player/HourlyDisabledHarness.java'] = r'''package com.xiaobai.player;
import android.content.*;import java.text.*;import java.util.*;
public class HourlyDisabledHarness {
 static long at(String s)throws Exception{SimpleDateFormat f=new SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.US);f.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));return f.parse(s).getTime();}
 static void check(boolean ok,String m){if(!ok)throw new AssertionError(m);}
 static void noChime(PlayerService p){for(String e:p.events)check(!e.startsWith("PLAY|")&&!e.startsWith("SPEAK|"),"public default must not dispatch unsolicited hourly audio: "+p.events);}
 public static void main(String[] args)throws Exception{
  TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"));
  PlayerService p=new PlayerService();DeviceSteward d=new DeviceSteward(p);
  long t=at("2026-11-09 09:00:00");String mode=args[0];
  if("default".equals(mode)){
   FixtureClock.now=t;d.tick(t);noChime(p);
   check(!Context.snapshot().containsKey("last_hourly_success"),"disabled chime must not commit fake completion");
  }else if("all-hours-recreation".equals(mode)){
   p.getSharedPreferences("device_steward",Context.MODE_PRIVATE).edit()
    .putBoolean("hourly_enabled",true).putString("last_hourly_success","old-hour").commit();
   for(int day=9;day<=10;day++)for(int hour=0;hour<24;hour++)for(int sec:new int[]{0,30}){
    p.finish();p.clear();long now=at(String.format(Locale.US,"2026-11-%02d %02d:00:%02d",day,hour,sec));
    FixtureClock.now=now;d.tick(now);noChime(p);
    check("old-hour".equals(Context.snapshot().get("last_hourly_success")),"disabled callback cannot fabricate a success marker");
   }
   PlayerService recreated=new PlayerService();DeviceSteward restored=new DeviceSteward(recreated);
   FixtureClock.now=at("2026-11-11 09:00:00");restored.tick(FixtureClock.now);noChime(recreated);
   recreated.finish();restored.onSpeechCompleted(true,FixtureClock.now+1000);
   check("old-hour".equals(Context.snapshot().get("last_hourly_success")),"service recreation/unrelated finish cannot re-enable hourly output");
  }else if("night-alarm".equals(mode)){
   FixtureClock.now=at("2026-11-09 16:30:00");d.tick(FixtureClock.now);
   check(d.handleAlarm("明天凌晨3点叫我起床",PlayerService.interactionGeneration()),"positive control: explicit alarm still recognized");
   check("true".equals(Context.snapshot().get("alarm_enabled")),"explicit alarm must remain persisted");
   p.finish();p.clear();FixtureClock.now=at("2026-11-09 22:00:00");d.tick(FixtureClock.now);
   check(p.night,"positive control: night transition remains enabled");noChime(p);p.clear();
   FixtureClock.now=at("2026-11-10 03:00:00");d.tick(FixtureClock.now);
   check(p.events.toString().contains("alarm_ring.mp3"),"hourly-off must not disable an explicit alarm");
   check(!p.night,"explicit night alarm retains temporary night override");
   p.finish();d.onSpeechCompleted(true,FixtureClock.now+1000);check(p.night,"night mode returns after explicit alarm finish");
   p.finish();p.clear();FixtureClock.now=at("2026-11-10 08:00:00");d.tick(FixtureClock.now);
   check(!p.night&&p.volume==11,"08:00 retains original daytime volume restoration");noChime(p);
  }else throw new AssertionError("unknown mode");
  System.out.println("PASS|"+mode);
 }
}'''

class HourlyDisabledRegression(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='hourly-disabled-', dir=os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))
        cls.work = Path(cls.temp.name)
        sources = dict(STUBS)
        sources['com/xiaobai/player/DeviceSteward.java'] = (ROOT / 'player/src/com/xiaobai/player/DeviceSteward.java').read_text().replace('System.currentTimeMillis()', 'FixtureClock.now')
        paths = []
        for name, text in sources.items():
            p = cls.work / name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(text, encoding='utf-8')
            paths.append(str(p))
        r = subprocess.run(['javac', '--release', '8', '-encoding', 'UTF-8', '-d', str(cls.work), *paths], capture_output=True, text=True, timeout=30)
        if r.returncode:
            raise RuntimeError(r.stdout + r.stderr)

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def run_case(self, mode):
        r = subprocess.run(['java', '-Dsteward.fixture.dir=' + str(self.work / ('prefs-' + mode)), '-cp', str(self.work), 'com.xiaobai.player.HourlyDisabledHarness', mode], capture_output=True, text=True, timeout=6)
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)
        self.assertIn('PASS|' + mode, r.stdout)

    def test_public_default_never_dispatches_hourly_chime(self):
        self.run_case('default')

    def test_hourly_off_survives_all_hours_preferences_and_recreation(self):
        self.run_case('all-hours-recreation')

    def test_hourly_off_preserves_explicit_alarm_and_night_restore(self):
        self.run_case('night-alarm')

if __name__ == '__main__':
    unittest.main(verbosity=2)
