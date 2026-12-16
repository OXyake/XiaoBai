"""Temporary host-only motion isolation; every device boundary is doubled.

Real PlayerService runs on a local JVM. Android broadcasts, audio, mixer,
service lifecycle and router boundaries are in-memory fixtures; no ADB,
network, robot installation, physical playback or motor command is used.
"""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from test_player_lifecycle import STUBS as LIFECYCLE_STUBS

ROOT = Path(__file__).resolve().parents[1]
SCRATCH = Path(os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))
STUBS = dict(LIFECYCLE_STUBS)
STUBS.pop('LifecycleHarness.java')
STUBS['android/content/Context.java'] = STUBS['android/content/Context.java'].replace(
    'public void sendBroadcast(Intent i){android.os.Looper.check();}',
    'public static final java.util.List<Intent> broadcasts=new java.util.ArrayList<Intent>();'
    'public void sendBroadcast(Intent i){android.os.Looper.check();broadcasts.add(i);}')
STUBS['MotionIsolationHarness.java'] = r'''import com.xiaobai.player.*;
import android.content.*;import android.os.*;import java.lang.reflect.*;
public class MotionIsolationHarness {
 static PlayerService service;
 static Field field(String n)throws Exception{Field f=PlayerService.class.getDeclaredField(n);f.setAccessible(true);return f;}
 static void settle()throws Exception{Thread.sleep(80);Looper.runSync(()->{});}
 static void check(boolean c,String m){if(!c)throw new AssertionError(m);}
 static void displayPositiveControl()throws Exception{
  Context.broadcasts.clear();
  Looper.runSync(()->service.emitForGeneration(new Intent("com.gowild.action.face_gif").putExtra("status",135),PlayerService.interactionGeneration()));
  check(Context.broadcasts.size()==1&&"com.gowild.action.face_gif".equals(Context.broadcasts.get(0).getAction())
    &&Context.broadcasts.get(0).getIntExtra("status",0)==135,"positive control: allowed display emission must remain live");
  Context.broadcasts.clear();
 }
 public static void main(String[] args)throws Exception{
  service=new PlayerService();Looper.runSync(()->service.onCreate());
  ((Handler)field("stewardHandler").get(service)).removeCallbacksAndMessages(null);
  settle();displayPositiveControl();
  try{
   if("legacy".equals(args[0])){
    service.applyBrainResponse("{\"ok\":true,\"turn\":"+args[1]+"}",PlayerService.interactionGeneration());settle();
    for(Intent i:Context.broadcasts)check(!i.getAction().startsWith("com.gowild.action.turn"),
      "legacy response must not emit motor action: "+i.getAction());
   }else if("generic-emission".equals(args[0])){
    Looper.runSync(()->service.emitForGeneration(new Intent(args[1]).putExtra("count",90)
      .putExtra("command","set_mark(4)").putExtra("packet","042042"),PlayerService.interactionGeneration()));
    check(Context.broadcasts.isEmpty(),"generic emission must fail closed on non-display action: "+args[1]);
   }else if("display-payload".equals(args[0])){
    Looper.runSync(()->service.emitForGeneration(new Intent("com.gowild.action.face_gif").putExtra("status",135)
      .putExtra("count",90).putExtra("command","set_mark(4)").putExtra("packet","042042"),PlayerService.interactionGeneration()));
    check(Context.broadcasts.size()==1,"display positive control must still emit");
    Intent outgoing=Context.broadcasts.get(0);
    check(outgoing.extras.size()==1&&outgoing.getIntExtra("status",0)==135,
      "display egress must rebuild a status-only intent and never forward raw command extras");
   }else throw new AssertionError("unknown fixture mode");
   System.out.println("PASS|"+args[0]);
  }finally{Looper.runSync(()->service.onDestroy());}
 }
}'''


class PlayerMotionIsolation(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='xiaobai-motion-gate-', dir=SCRATCH)
        cls.work = Path(cls.temp.name)
        paths = []
        for name, source in STUBS.items():
            target = cls.work / name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(source, encoding='utf-8')
            paths.append(str(target))
        paths.append(str(ROOT / 'player/src/com/xiaobai/player/PlayerService.java'))
        result = subprocess.run(['javac', '-encoding', 'UTF-8', '-d', str(cls.work), *paths],
                                capture_output=True, text=True, timeout=25)
        if result.returncode:
            raise RuntimeError(result.stdout + result.stderr)

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def run_case(self, mode, *args):
        result = subprocess.run(['java', '-cp', str(self.work), 'MotionIsolationHarness', mode, *args],
                                capture_output=True, text=True, timeout=5)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('PASS|' + mode, result.stdout)

    def test_allowed_display_emission_does_not_forward_raw_command_extras(self):
        self.run_case('display-payload')

    def test_legacy_center_and_direction_fields_cannot_emit_motion(self):
        for angle in ('0', '90', '270'):
            with self.subTest(angle=angle):
                self.run_case('legacy', angle)

    def test_generic_emission_only_allows_known_display_action(self):
        for action in ('com.gowild.action.turn', 'com.gowild.action.turn_center',
                       'com.gowild.action.turn_random', 'com.gowild.action.turn_stop',
                       'com.gowild.action.serial', 'com.gowild.action.raw_packet',
                       'com.gowild.action.set_mark', 'unknown.future.motor.action'):
            with self.subTest(action=action):
                self.run_case('generic-emission', action)


if __name__ == '__main__':
    unittest.main(verbosity=2)
