"""Real EarManager device hand-off checks. No host or network exists."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from test_capture_regression import STUBS as BASE

ROOT = Path(__file__).resolve().parents[1]
SCRATCH = Path(os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))
STUBS = {k: v for k, v in BASE.items() if k != 'CaptureHarness.java'}
STUBS['com/xiaobai/player/PlayerService.java'] = '''package com.xiaobai.player;
public class PlayerService {
 public static volatile boolean ducked=false, accept=true;
 public static boolean shouldSuppressMic(){return false;}
 public static void duckVolume(boolean d){ducked=d;}
 public static long interactionGeneration(){return 0;}
 public boolean acceptsInteraction(long g){return accept;}
}'''
STUBS['com/xiaobai/player/StandaloneBrain.java'] = '''package com.xiaobai.player;
public class StandaloneBrain {
 public static volatile int calls=0,active=0,maximum=0;
 public static volatile boolean block=false,fail=false;
 public static final java.util.concurrent.CountDownLatch started=new java.util.concurrent.CountDownLatch(1);
 public static final java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1);
 public static StandaloneBrain getInstance(PlayerService s){return new StandaloneBrain();}
 public void handleText(String text,long g){}
 public void processAudio(byte[] p,long g){
  synchronized(StandaloneBrain.class){calls++;active++;maximum=Math.max(active,maximum);}
  started.countDown();
  try {
   if(block) try{release.await(2,java.util.concurrent.TimeUnit.SECONDS);}catch(Exception e){}
   if(fail) throw new RuntimeException("asr failure");
  } finally {
   synchronized(StandaloneBrain.class){active--;}
  }
 }
}'''
STUBS['EarBoundaryHarness.java'] = r'''import com.xiaobai.player.*;
import java.lang.reflect.*;
public class EarBoundaryHarness {
 public static void main(String[] args)throws Exception {
  PlayerService service=new PlayerService();EarManager ear=new EarManager(service);
  Field running=EarManager.class.getDeclaredField("running");running.setAccessible(true);running.set(ear,true);
  Method upload=EarManager.class.getDeclaredMethod("uploadAsync",byte[].class);upload.setAccessible(true);
  Field pending=EarManager.class.getDeclaredField("uploadPending");pending.setAccessible(true);
  String mode=args[0];
  if("singleflight".equals(mode)) {
   StandaloneBrain.block=true;upload.invoke(ear,(Object)new byte[32000]);
   if(!StandaloneBrain.started.await(1,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError("device ASR was not called");
   upload.invoke(ear,(Object)new byte[32000]);Thread.sleep(120);
   int calls=StandaloneBrain.calls;StandaloneBrain.release.countDown();
   long deadline=System.currentTimeMillis()+1000;
   while(((java.util.concurrent.atomic.AtomicBoolean)pending.get(ear)).get() && System.currentTimeMillis()<deadline) Thread.sleep(10);
   if(calls!=1||StandaloneBrain.maximum!=1)throw new AssertionError("singleflight must include direct device ASR, calls="+calls+" max="+StandaloneBrain.maximum);
   if(((java.util.concurrent.atomic.AtomicBoolean)pending.get(ear)).get())throw new AssertionError("uploadPending must release");
  } else if("stale".equals(mode)) {
   PlayerService.accept=false;upload.invoke(ear,(Object)new byte[32000]);Thread.sleep(150);
   if(StandaloneBrain.calls!=0)throw new AssertionError("cancelled interaction must not start device ASR");
  } else if("success".equals(mode)) {
   PlayerService.ducked=true;upload.invoke(ear,(Object)new byte[32000]);Thread.sleep(180);
   if(StandaloneBrain.calls!=1)throw new AssertionError("valid speech must reach device ASR exactly once");
   if(PlayerService.ducked)throw new AssertionError("ducking must be restored after hand-off");
   if(((java.util.concurrent.atomic.AtomicBoolean)pending.get(ear)).get())throw new AssertionError("pending guard must be released after hand-off");
  } else if("failure".equals(mode)) {
   StandaloneBrain.fail=true;upload.invoke(ear,(Object)new byte[32000]);Thread.sleep(150);
   if(StandaloneBrain.calls!=1)throw new AssertionError("first speech must reach device ASR");
   if(PlayerService.ducked)throw new AssertionError("failure must still restore ducking");
   if(((java.util.concurrent.atomic.AtomicBoolean)pending.get(ear)).get())throw new AssertionError("failure must release pending guard");
   StandaloneBrain.fail=false;upload.invoke(ear,(Object)new byte[32000]);Thread.sleep(150);
   if(StandaloneBrain.calls!=2)throw new AssertionError("next utterance must be accepted after ASR failure");
  }
  running.set(ear,false);Thread.sleep(30);System.out.println("PASS "+mode);
 }
}'''

class EarBoundaryRegression(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp=tempfile.TemporaryDirectory(prefix='xiaobai-ear-boundary-',dir=SCRATCH)
        cls.work=Path(cls.temp.name)
        sources=[]
        for name,code in STUBS.items():
            p=cls.work/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(code);sources.append(str(p))
        sources.append(str(ROOT/'player/src/com/xiaobai/player/EarManager.java'))
        r=subprocess.run(['javac','-d',str(cls.work),*sources],capture_output=True,text=True,timeout=25)
        if r.returncode:raise RuntimeError(r.stderr)
    @classmethod
    def tearDownClass(cls):cls.temp.cleanup()
    def run_case(self,case):
        r=subprocess.run(['java','-cp',str(self.work),'EarBoundaryHarness',case],capture_output=True,text=True,timeout=5)
        self.assertEqual(0,r.returncode,r.stdout+r.stderr);self.assertIn('PASS '+case,r.stdout)
    def test_singleflight_spans_direct_asr(self):self.run_case('singleflight')
    def test_valid_handoff_restores_duck_and_releases_pending(self):self.run_case('success')
    def test_stale_interaction_cannot_start_asr(self):self.run_case('stale')
    def test_failure_releases_pending_for_next_turn(self):self.run_case('failure')

if __name__=='__main__':unittest.main(verbosity=2)
