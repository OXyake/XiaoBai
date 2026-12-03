"""Current LocalPlaybackEngine gain model on the pinned lifecycle doubles."""
from pathlib import Path
import subprocess
import tempfile
import unittest
import test_production_lifecycle as lifecycle

ROOT = Path(__file__).resolve().parents[1]
HARNESS = r'''package com.xiaobai.player;
import android.os.Looper;
import android.media.MediaPlayer;
import android.os.Handler;
public class GainHarness {
 static void near(float a,float b,String why){if(Math.abs(a-b)>.011f)throw new AssertionError(why+" got="+a);}
 public static void main(String[] args)throws Exception {
  LocalPlaybackEngine engine=new LocalPlaybackEngine((g,s,r)->{});
  engine.level(5);engine.play(new java.io.FileDescriptor(),1,false,1);MediaPlayer.latest.prepared.onPrepared(MediaPlayer.latest);
  near(MediaPlayer.latest.gain,.55f,"normal level must be audible");
  engine.duck(true,1);near(MediaPlayer.latest.gain,.1375f,"duck is relative");
  engine.level(10);near(MediaPlayer.latest.gain,.25f,"level change survives duck");
  engine.duck(false,1);near(MediaPlayer.latest.gain,1f,"restore reaches level ten");
  engine.level(0);near(MediaPlayer.latest.gain,.1f,"level floor is not silence");
  engine.close();System.out.println("PASS gain model");
 }
}'''

class GainTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory(prefix='gain-jvm-')
        cls.addClassCleanup(cls.tmp.cleanup)
        cls.work = Path(cls.tmp.name)
        cls.cp = str(cls.work) + ':' + str(lifecycle.JSON_JAR)
        sources = []
        for relative, body in lifecycle.STUBS.items():
            path = cls.work/relative; path.parent.mkdir(parents=True, exist_ok=True); path.write_text(body, encoding='utf-8'); sources.append(str(path))
        harness = cls.work/'com/xiaobai/player/GainHarness.java'
        harness.parent.mkdir(parents=True, exist_ok=True); harness.write_text(HARNESS)
        sources += [str(ROOT/p) for p in lifecycle.PRODUCTION] + [str(harness)]
        p = subprocess.run(['javac','-encoding','UTF-8','-cp',str(lifecycle.JSON_JAR),'-d',str(cls.work),*sources],
                           capture_output=True,text=True,timeout=45)
        if p.returncode: raise AssertionError(p.stdout+p.stderr)
    def test_gain(self):
        p = subprocess.run(['java','-Djava.io.tmpdir='+str(self.work),'-cp',self.cp,'com.xiaobai.player.GainHarness'],
                           capture_output=True,text=True,timeout=8)
        self.assertEqual(p.returncode,0,p.stdout+p.stderr)
        self.assertIn('PASS gain model',p.stdout)

if __name__ == '__main__': unittest.main(verbosity=2)
