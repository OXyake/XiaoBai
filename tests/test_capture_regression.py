"""JVM replay of the real EarManager with Android I/O test doubles.
No microphone, robot, cloud, host, or production server is used by these tests.
Audio is handed directly to the device-side ASR path; no network endpoint exists.
"""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SCRATCH = Path(os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))

STUBS = {
    'android/media/AudioFormat.java': '''package android.media;
public class AudioFormat {
 public static final int CHANNEL_IN_MONO=16, ENCODING_PCM_16BIT=2;
}''',
    'android/media/MediaRecorder.java': '''package android.media;
public class MediaRecorder { public static class AudioSource { public static final int MIC=1; } }''',
    'android/util/Log.java': '''package android.util;
public class Log {
 public static int i(String t,String m) { System.out.println(t+": "+m); return 0; }
 public static int w(String t,String m) { return i(t,m); }
 public static int e(String t,String m) { return i(t,m); }
}''',
    'android/media/AudioRecord.java': '''package android.media;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
public class AudioRecord {
 public static final int STATE_INITIALIZED=1, RECORDSTATE_RECORDING=3;
 public static final LinkedBlockingQueue<short[]> frames = new LinkedBlockingQueue<short[]>();
 public static volatile int reads=0;
 public static volatile int constructed=0;
 public static volatile int initFailures=0;
 public static volatile boolean extreme=false;
 private boolean fail;
 public AudioRecord(int s,int rate,int channel,int enc,int size) { constructed++;fail=initFailures>0;if(fail)initFailures--; }
 public static int getMinBufferSize(int r,int c,int e) { return 1024; }
 public int getState() { return fail?0:STATE_INITIALIZED; }
 public int getRecordingState() { return RECORDSTATE_RECORDING; }
 public void startRecording() {}
 public void stop() {}
 public void release() {}
 public int read(short[] b,int offset,int n) {
  try {
   short[] f=frames.poll(50,TimeUnit.MILLISECONDS);
   if(f==null) return -3;
   reads++;
   if(extreme && reads==45) {
    f=new short[512];for(int i=0;i<512;i++)f[i]=(short)(i==0?32767:-32000);
   }
   System.arraycopy(f,0,b,offset,Math.min(n,f.length));
   return Math.min(n,f.length);
  } catch(InterruptedException e) { Thread.currentThread().interrupt(); return -3; }
 }
}''',
    'com/xiaobai/player/PlayerService.java': '''package com.xiaobai.player;
    public class PlayerService {
    public static volatile boolean isTTS=false;
    public static volatile boolean ducked=false;
    public static boolean shouldSuppressMic() { return isTTS; }
    public static void duckVolume(boolean duck) { ducked=duck; }
    public static long interactionGeneration() { return 0; }
    public boolean acceptsInteraction(long generation) { return true; }
    }''',
    'com/xiaobai/player/StandaloneBrain.java': '''package com.xiaobai.player;
    import java.util.concurrent.CountDownLatch;
    import java.util.concurrent.TimeUnit;
    public class StandaloneBrain {
    public static volatile int calls=0, active=0, maximum=0;
    public static volatile byte[] last=null;
    public static volatile int maxSample=-32768, triggerCount=0;
    public static volatile boolean block=false;
    public static final CountDownLatch started=new CountDownLatch(1);
    public static final CountDownLatch release=new CountDownLatch(1);
    public static final CountDownLatch captured=new CountDownLatch(1);
    public static StandaloneBrain getInstance(PlayerService s) { return new StandaloneBrain(); }
    public void handleText(String text, long g) {}
    public void processAudio(byte[] p, long g) {
      synchronized(StandaloneBrain.class) { calls++; active++; maximum=Math.max(active,maximum); }
      last=p;
      int max=-32768;
      for(int i=0;i+1<p.length;i+=2) { int v=(short)((p[i]&255)|((p[i+1]&255)<<8)); if(v>max)max=v; }
      maxSample=max;
      int triggers=0;
      for(int off=0;off+1024<=p.length;off+=1024) {
        int first=(short)((p[off]&255)|((p[off+1]&255)<<8));
        if(first==1800) triggers++;
      }
      triggerCount=triggers;
      started.countDown();
      if(block) try { release.await(2, TimeUnit.SECONDS); } catch(Exception e) {}
      synchronized(StandaloneBrain.class) { active--; }
      captured.countDown();
    }
    }''',
    'CaptureHarness.java': '''import com.xiaobai.player.EarManager;
import com.xiaobai.player.PlayerService;
import com.xiaobai.player.StandaloneBrain;
import android.media.AudioRecord;
import java.util.concurrent.TimeUnit;
public class CaptureHarness {
 public static short[] frame(int amplitude) {
  short[] f=new short[512];
  for(int i=0;i<f.length;i++) f[i]=(short)((i%2==0)?amplitude:-amplitude);
  return f;
 }
 public static void main(String[] args) throws Exception {
  if(args.length>0 && "clamp".equals(args[0])) {
   AudioRecord.extreme=true;
   for(int i=0;i<40;i++)AudioRecord.frames.add(frame(300));
   for(int i=0;i<25;i++)AudioRecord.frames.add(frame(1800));
   for(int i=0;i<30;i++)AudioRecord.frames.add(frame(0));
   EarManager manager=new EarManager(new PlayerService());manager.start();
   boolean hit=StandaloneBrain.captured.await(2,TimeUnit.SECONDS);manager.stop();
   if(!hit)throw new AssertionError("No clip capture");
   if(StandaloneBrain.maxSample!=32767)throw new AssertionError("DC subtraction wraps a positive clipped sample to "+StandaloneBrain.maxSample);
   System.out.println("PASS: DC correction saturates rather than wrapping");return;
  }
  if(args.length>0 && "recover".equals(args[0])) {
   AudioRecord.initFailures=1;
   for(int i=0;i<40;i++) AudioRecord.frames.add(frame(300));
   EarManager manager=new EarManager(new PlayerService());manager.start();Thread.sleep(700);manager.stop();
   if(AudioRecord.constructed<2 || AudioRecord.reads<1)throw new AssertionError("Microphone init failure leaves service alive but permanently deaf");
   System.out.println("PASS: microphone reopens after initialization failure");return;
  }
  if(args.length>0 && "tts".equals(args[0])) {
   PlayerService.isTTS=true;
   for(int i=0;i<60;i++) AudioRecord.frames.add(frame(1800));
   EarManager manager=new EarManager(new PlayerService());
   manager.start(); Thread.sleep(200);
   int drained=AudioRecord.reads;
   manager.stop();
   if(drained<60) throw new AssertionError("TTS must drain AudioRecord instead of stalling it; reads="+drained);
   System.out.println("PASS: TTS discarded "+drained+" drained microphone frames");
   return;
  }
  if(args.length>0 && "bounded".equals(args[0])) {
   StandaloneBrain.block=true;
   EarManager manager=new EarManager(new PlayerService());manager.start();
   for(int turn=0;turn<3;turn++) {
    for(int i=0;i<40;i++) AudioRecord.frames.add(frame(300));
    for(int i=0;i<25;i++) AudioRecord.frames.add(frame(1800));
    for(int i=0;i<24;i++) AudioRecord.frames.add(frame(300));
   }
   boolean hit=StandaloneBrain.started.await(2,TimeUnit.SECONDS);
   Thread.sleep(150);int active=StandaloneBrain.active;int max=StandaloneBrain.maximum;
   StandaloneBrain.release.countDown();Thread.sleep(100);manager.stop();
   if(!hit) throw new AssertionError("No capture");
   if(active!=1 || max!=1) throw new AssertionError("Unbounded simultaneous device ASR hand-offs: active="+active+" max="+max);
   System.out.println("PASS: exactly one in-flight device ASR hand-off");return;
  }
  if(args.length>0 && "duck".equals(args[0])) {
   EarManager.setPlaying(true);
   for(int i=0;i<40;i++) AudioRecord.frames.add(frame(300));
   for(int i=0;i<25;i++) AudioRecord.frames.add(frame(3500));
   for(int i=0;i<24;i++) AudioRecord.frames.add(frame(300));
   EarManager manager=new EarManager(new PlayerService());manager.start();
   boolean hit=StandaloneBrain.captured.await(2,TimeUnit.SECONDS);Thread.sleep(100);manager.stop();
   if(!hit) throw new AssertionError("No speech hand-off during media");
   if(PlayerService.ducked) throw new AssertionError("Playback stays ducked after device ASR hand-off");
   System.out.println("PASS: ducking restored after device ASR hand-off");return;
  }
  if(args.length>0 && "preroll".equals(args[0])) {
   for(int i=0;i<40;i++) AudioRecord.frames.add(frame(300));
   AudioRecord.frames.add(frame(1800));
   for(int i=0;i<24;i++) AudioRecord.frames.add(frame(1700));
   for(int i=0;i<24;i++) AudioRecord.frames.add(frame(300));
   EarManager manager=new EarManager(new PlayerService());manager.start();
   boolean hit=StandaloneBrain.captured.await(2,TimeUnit.SECONDS);manager.stop();
   if(!hit) throw new AssertionError("No capture");
   if(StandaloneBrain.triggerCount!=1) throw new AssertionError("Trigger frame duplicated: "+StandaloneBrain.triggerCount);
   System.out.println("PASS: trigger frame occurs exactly once");return;
  }
  for(int i=0;i<40;i++) AudioRecord.frames.add(frame(300));
  for(int i=0;i<25;i++) AudioRecord.frames.add(frame(1800));
  for(int i=0;i<24;i++) AudioRecord.frames.add(frame(300));
  EarManager manager=new EarManager(new PlayerService());
  manager.start();
  boolean hit=StandaloneBrain.captured.await(2,TimeUnit.SECONDS);
  manager.stop();
  if(!hit) throw new AssertionError("Valid speech was discarded instead of handed to device ASR");
  System.out.println("CAPTURED_BYTES="+StandaloneBrain.last.length);
  System.out.println("PASS: valid speech handed to device ASR through real EarManager");
 }
}''',
}


class CaptureRegression(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='xiaobai-jvm-', dir=SCRATCH)
        cls.work = Path(cls.temp.name)
        sources = []
        for name, code in STUBS.items():
            p = cls.work / name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(code, encoding='utf-8')
            sources.append(str(p))
        sources.append(str(ROOT / 'player/src/com/xiaobai/player/EarManager.java'))
        result = subprocess.run(['javac', '-d', str(cls.work), *sources], capture_output=True, text=True)
        if result.returncode:
            raise RuntimeError(result.stderr)

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def test_valid_speech_reaches_device_handoff(self):
        result = subprocess.run(['java', '-cp', str(self.work), 'CaptureHarness'], capture_output=True, text=True, timeout=8)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('CAPTURED_BYTES=', result.stdout)
        self.assertIn('handed to device ASR', result.stdout)
        print(result.stdout)

    def test_recorder_recovers_from_init_failure(self):
        result = subprocess.run(['java', '-cp', str(self.work), 'CaptureHarness', 'recover'], capture_output=True, text=True, timeout=5)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('reopens after initialization failure', result.stdout)

    def test_dc_correction_does_not_wrap(self):
        result = subprocess.run(['java', '-cp', str(self.work), 'CaptureHarness', 'clamp'], capture_output=True, text=True, timeout=5)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('saturates rather than wrapping', result.stdout)

    def test_only_one_handoff_is_in_flight(self):
        result = subprocess.run(['java', '-cp', str(self.work), 'CaptureHarness', 'bounded'], capture_output=True, text=True, timeout=5)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('exactly one in-flight device ASR hand-off', result.stdout)

    def test_duck_restores_after_handoff(self):
        result = subprocess.run(['java', '-cp', str(self.work), 'CaptureHarness', 'duck'], capture_output=True, text=True, timeout=5)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('ducking restored after device ASR hand-off', result.stdout)

    def test_trigger_frame_is_not_duplicated(self):
        result = subprocess.run(['java', '-cp', str(self.work), 'CaptureHarness', 'preroll'], capture_output=True, text=True, timeout=5)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('exactly once', result.stdout)

    def test_tts_drains_audio_record(self):
        result = subprocess.run(['java', '-cp', str(self.work), 'CaptureHarness', 'tts'], capture_output=True, text=True, timeout=5)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('drained microphone frames', result.stdout)


if __name__ == '__main__':
    unittest.main(verbosity=2)
