"""JVM replay of the real EarManager with Android I/O test doubles.
No microphone, robot, cloud, or production server is used by these tests.
"""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SCRATCH = Path(os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))

STUBS = {
    'android/content/Intent.java': '''package android.content;
public class Intent {
 public Intent(String a) {}
 public Intent putExtra(String k, int v) { return this; }
 public Intent putExtra(String k, String v) { return this; }
}''',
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
    import android.content.Intent;
    public class PlayerService {
    public static volatile boolean isTTS=false;
    public static volatile boolean ducked=false;
    public static boolean shouldSuppressMic() { return isTTS; }
    public static void duckVolume(boolean duck) { ducked=duck; }
    public static long interactionGeneration() { return 0; }
    public boolean acceptsInteraction(long generation) { return true; }
    public void sendBroadcast(Intent i) {}
    public void stopPlayback(String r) {}
    public void playUrl(String a,String t) {}
    public void applyBrainResponse(String r,long g) {}
    }''',
    'com/xiaobai/player/StandaloneBrain.java': '''package com.xiaobai.player;
    public class StandaloneBrain {
    public static StandaloneBrain getInstance(PlayerService s) { return new StandaloneBrain(); }
    public void processAudio(byte[] p, long g) {}
    public void handleText(String text, long g) {}
    }''',
    'org/json/JSONObject.java': '''package org.json;
public class JSONObject {
 public JSONObject(String s) {}
 public boolean optBoolean(String k,boolean d) { return d; }
 public String optString(String k,String d) { return d; }
 public int optInt(String k,int d) { return d; }
 public boolean has(String k) { return true; }
}''',
    'CaptureHarness.java': '''import com.xiaobai.player.EarManager;
import com.xiaobai.player.PlayerService;
import android.media.AudioRecord;
import java.net.InetSocketAddress;
import com.sun.net.httpserver.HttpServer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.io.ByteArrayOutputStream;
public class CaptureHarness {
 public static short[] frame(int amplitude) {
  short[] f=new short[512];
  for(int i=0;i<f.length;i++) f[i]=(short)((i%2==0)?amplitude:-amplitude);
  return f;
 }
 public static void main(String[] args) throws Exception {
  if(args.length>0 && "clamp".equals(args[0])) {
   AudioRecord.extreme=true;
   final java.util.concurrent.atomic.AtomicInteger first=new java.util.concurrent.atomic.AtomicInteger(-1);
   final CountDownLatch done=new CountDownLatch(1);
   HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
   server.createContext("/", exchange -> {
    ByteArrayOutputStream body=new ByteArrayOutputStream();byte[] b=new byte[4096];int n;while((n=exchange.getRequestBody().read(b))!=-1)body.write(b,0,n);
    byte[] pcm=body.toByteArray();int maximum=-32768;for(int i=0;i+1<pcm.length;i+=2){int value=(short)((pcm[i]&255)|((pcm[i+1]&255)<<8));if(value>maximum)maximum=value;}first.set(maximum);
    byte[] reply="{}".getBytes("UTF-8");exchange.sendResponseHeaders(200,reply.length);exchange.getResponseBody().write(reply);exchange.close();done.countDown();
   });server.start();System.setProperty("http.proxyHost","127.0.0.1");System.setProperty("http.proxyPort",String.valueOf(server.getAddress().getPort()));
   for(int i=0;i<40;i++)AudioRecord.frames.add(frame(300));for(int i=0;i<25;i++)AudioRecord.frames.add(frame(1800));for(int i=0;i<30;i++)AudioRecord.frames.add(frame(0));
   EarManager manager=new EarManager(null);manager.start();boolean hit=done.await(2,TimeUnit.SECONDS);manager.stop();server.stop(0);
   if(!hit)throw new AssertionError("No clip capture");if(first.get()!=32767)throw new AssertionError("DC subtraction wraps a positive clipped sample to "+first.get());
   System.out.println("PASS: DC correction saturates rather than wrapping");return;
  }
  if(args.length>0 && "recover".equals(args[0])) {
   AudioRecord.initFailures=1;
   for(int i=0;i<40;i++) AudioRecord.frames.add(frame(300));
   EarManager manager=new EarManager(null);manager.start();Thread.sleep(700);manager.stop();
   if(AudioRecord.constructed<2 || AudioRecord.reads<1)throw new AssertionError("Microphone init failure leaves service alive but permanently deaf");
   System.out.println("PASS: microphone reopens after initialization failure");return;
  }
  if(args.length>0 && "tts".equals(args[0])) {
   PlayerService.isTTS=true;
   for(int i=0;i<60;i++) AudioRecord.frames.add(frame(1800));
   EarManager manager=new EarManager(null);
   manager.start(); Thread.sleep(200);
   int drained=AudioRecord.reads;
   manager.stop();
   if(drained<60) throw new AssertionError("TTS must drain AudioRecord instead of stalling it; reads="+drained);
   System.out.println("PASS: TTS discarded "+drained+" drained microphone frames");
   return;
  }
  if(args.length>0 && "bounded".equals(args[0])) {
   final java.util.concurrent.atomic.AtomicInteger requests=new java.util.concurrent.atomic.AtomicInteger();
   final CountDownLatch started=new CountDownLatch(1);
   final CountDownLatch release=new CountDownLatch(1);
   HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
   java.util.concurrent.ExecutorService pool=java.util.concurrent.Executors.newCachedThreadPool();
   server.setExecutor(pool);
   server.createContext("/", exchange -> {
    requests.incrementAndGet();while(exchange.getRequestBody().read()!=-1) {}
    started.countDown();try { release.await(2,TimeUnit.SECONDS); } catch(InterruptedException ignored) {}
    byte[] reply="{}".getBytes("UTF-8");exchange.sendResponseHeaders(200,reply.length);exchange.getResponseBody().write(reply);exchange.close();
   });server.start();
   System.setProperty("http.proxyHost","127.0.0.1");System.setProperty("http.proxyPort",String.valueOf(server.getAddress().getPort()));
   EarManager manager=new EarManager(null);manager.start();
   for(int turn=0;turn<3;turn++) {
    for(int i=0;i<40;i++) AudioRecord.frames.add(frame(300));
    for(int i=0;i<25;i++) AudioRecord.frames.add(frame(1800));
    for(int i=0;i<24;i++) AudioRecord.frames.add(frame(300));
   }
   boolean hit=started.await(2,TimeUnit.SECONDS);Thread.sleep(150);int pending=requests.get();release.countDown();Thread.sleep(100);manager.stop();server.stop(0);pool.shutdownNow();
   if(!hit) throw new AssertionError("No capture");
   if(pending!=1) throw new AssertionError("Unbounded simultaneous uploads: "+pending);
   System.out.println("PASS: exactly one in-flight ASR request");System.exit(0);
  }
  if(args.length>0 && "duck".equals(args[0])) {
   final CountDownLatch done=new CountDownLatch(1);
   HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
   server.createContext("/", exchange -> {
    while(exchange.getRequestBody().read()!=-1) {}
    byte[] reply="ignored".getBytes("UTF-8");exchange.sendResponseHeaders(503,reply.length);exchange.getResponseBody().write(reply);exchange.close();done.countDown();
   });server.start();
   System.setProperty("http.proxyHost","127.0.0.1");System.setProperty("http.proxyPort",String.valueOf(server.getAddress().getPort()));
   EarManager.setPlaying(true);
   for(int i=0;i<40;i++) AudioRecord.frames.add(frame(300));
   for(int i=0;i<25;i++) AudioRecord.frames.add(frame(3500));
   for(int i=0;i<24;i++) AudioRecord.frames.add(frame(300));
   EarManager manager=new EarManager(null);manager.start();boolean hit=done.await(2,TimeUnit.SECONDS);Thread.sleep(100);manager.stop();server.stop(0);
   if(!hit) throw new AssertionError("No upload during media");
   if(PlayerService.ducked) throw new AssertionError("Playback stays ducked after HTTP error");
   System.out.println("PASS: ducking restored after HTTP error");return;
  }
  if(args.length>0 && "preroll".equals(args[0])) {
   // The trigger frame (1800 RMS) must occur once, not in both ring and body.
   final java.util.concurrent.atomic.AtomicInteger occurrences=new java.util.concurrent.atomic.AtomicInteger();
   final CountDownLatch done=new CountDownLatch(1);
   HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
   server.createContext("/", exchange -> {
    ByteArrayOutputStream body=new ByteArrayOutputStream();byte[] b=new byte[4096];int n;
    while((n=exchange.getRequestBody().read(b))!=-1) body.write(b,0,n);
    byte[] pcm=body.toByteArray();
    for(int offset=0;offset+1024<=pcm.length;offset+=1024) {
     int first=(short)((pcm[offset]&255)|((pcm[offset+1]&255)<<8));
     if(first==1800) occurrences.incrementAndGet();
    }
    byte[] reply="{}".getBytes("UTF-8");exchange.sendResponseHeaders(200,reply.length);exchange.getResponseBody().write(reply);exchange.close();done.countDown();
   });server.start();
   System.setProperty("http.proxyHost","127.0.0.1");System.setProperty("http.proxyPort",String.valueOf(server.getAddress().getPort()));
   for(int i=0;i<40;i++) AudioRecord.frames.add(frame(300));
   AudioRecord.frames.add(frame(1800));
   for(int i=0;i<24;i++) AudioRecord.frames.add(frame(1700));
   for(int i=0;i<24;i++) AudioRecord.frames.add(frame(300));
   EarManager manager=new EarManager(null);manager.start();boolean hit=done.await(2,TimeUnit.SECONDS);manager.stop();server.stop(0);
   if(!hit) throw new AssertionError("No capture");
   if(occurrences.get()!=1) throw new AssertionError("Trigger frame duplicated: "+occurrences.get());
   System.out.println("PASS: trigger frame occurs exactly once");return;
  }
  final CountDownLatch received=new CountDownLatch(1);
  HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
  server.createContext("/", exchange -> {
   ByteArrayOutputStream body=new ByteArrayOutputStream();
   byte[] buf=new byte[4096]; int n;
   while((n=exchange.getRequestBody().read(buf))!=-1) body.write(buf,0,n);
   System.out.println("CAPTURED_BYTES="+body.size());
   byte[] response="{}".getBytes("UTF-8");
   exchange.sendResponseHeaders(200,response.length);
   exchange.getResponseBody().write(response); exchange.close(); received.countDown();
  });
  server.start();
  System.setProperty("http.proxyHost","127.0.0.1");
  System.setProperty("http.proxyPort",String.valueOf(server.getAddress().getPort()));
  for(int i=0;i<40;i++) AudioRecord.frames.add(frame(300));
  for(int i=0;i<25;i++) AudioRecord.frames.add(frame(1800));
  for(int i=0;i<24;i++) AudioRecord.frames.add(frame(300));
  EarManager manager=new EarManager(null);
  manager.start();
  boolean hit=received.await(2,TimeUnit.SECONDS);
  manager.stop(); server.stop(0);
  if(!hit) throw new AssertionError("Valid speech was discarded instead of uploaded");
  System.out.println("PASS: valid speech uploaded through real EarManager");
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

    def test_valid_speech_reaches_uploader(self):
        result = subprocess.run(['java', '-cp', str(self.work), 'CaptureHarness'], capture_output=True, text=True, timeout=8)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('CAPTURED_BYTES=', result.stdout)
        print(result.stdout)

    def test_recorder_recovers_from_init_failure(self):
        result = subprocess.run(['java', '-cp', str(self.work), 'CaptureHarness', 'recover'], capture_output=True, text=True, timeout=5)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('reopens after initialization failure', result.stdout)

    def test_dc_correction_does_not_wrap(self):
        result = subprocess.run(['java', '-cp', str(self.work), 'CaptureHarness', 'clamp'], capture_output=True, text=True, timeout=5)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('saturates rather than wrapping', result.stdout)

    def test_only_one_request_is_in_flight(self):
        result = subprocess.run(['java', '-cp', str(self.work), 'CaptureHarness', 'bounded'], capture_output=True, text=True, timeout=5)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('exactly one in-flight', result.stdout)

    def test_duck_restores_after_http_error(self):
        result = subprocess.run(['java', '-cp', str(self.work), 'CaptureHarness', 'duck'], capture_output=True, text=True, timeout=5)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('restored after HTTP error', result.stdout)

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
