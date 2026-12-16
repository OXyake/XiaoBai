"""Legacy EarManager hands speech directly to device ASR, never a host endpoint."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from test_capture_regression import STUBS as BASE

ROOT = Path(__file__).resolve().parents[1]
STUBS = {k: v for k, v in BASE.items() if k not in ('CaptureHarness.java', 'com/xiaobai/player/StandaloneBrain.java')}
STUBS['com/xiaobai/player/StandaloneBrain.java'] = '''package com.xiaobai.player;
public class StandaloneBrain {
 public static volatile int calls=0, audios=0, texts=0;
 public static volatile byte[] last=null;
 public static StandaloneBrain getInstance(PlayerService s){return new StandaloneBrain();}
 public void handleText(String t,long g){texts++;}
 public void processAudio(byte[] p,long g){audios++;calls++;last=p;}
}'''
STUBS['EdgeUploadHarness.java'] = r'''import com.xiaobai.player.*;
import java.lang.reflect.*;
public class EdgeUploadHarness {
 public static void main(String[] args)throws Exception {
  PlayerService s=new PlayerService();EarManager e=new EarManager(s);
  Field f=EarManager.class.getDeclaredField("running");f.setAccessible(true);f.set(e,true);
  Method m=EarManager.class.getDeclaredMethod("uploadAsync",byte[].class);m.setAccessible(true);
  m.invoke(e,(Object)new byte[32000]);Thread.sleep(150);
  if(StandaloneBrain.calls!=1||StandaloneBrain.audios!=1||StandaloneBrain.texts!=0)
   throw new AssertionError("speech must enter device ASR exactly once");
  if(StandaloneBrain.last==null||StandaloneBrain.last.length!=32000)
   throw new AssertionError("device ASR must receive the captured PCM");
  f.set(e,false);System.out.println("PASS device handoff");
 }
}'''

class EdgeUploadRegression(unittest.TestCase):
    def test_speech_enters_device_asr_once_without_host_endpoint(self):
        source = (ROOT / 'player/src/com/xiaobai/player/EarManager.java').read_text(encoding='utf-8')
        for forbidden in ('java.net', 'HttpURLConnection', '192.168.124.200', '/api/voice_in',
                          'X-Edge-Routing', 'SERVER_URL'):
            self.assertNotIn(forbidden, source)
        with tempfile.TemporaryDirectory(prefix='xiaobai-edge-upload-', dir=os.environ.get('TMPDIR', '/root/.hermes/cache/scratch')) as d:
            sources = []
            for n, c in STUBS.items():
                p = Path(d) / n
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_text(c, encoding='utf-8')
                sources.append(str(p))
            sources.append(str(ROOT / 'player/src/com/xiaobai/player/EarManager.java'))
            r = subprocess.run(['javac', '-d', d, *sources], capture_output=True, text=True, timeout=25)
            self.assertEqual(0, r.returncode, r.stderr)
            r = subprocess.run(['java', '-cp', d, 'EdgeUploadHarness'], capture_output=True, text=True, timeout=5)
            self.assertEqual(0, r.returncode, r.stdout + r.stderr)

if __name__ == '__main__': unittest.main(verbosity=2)
