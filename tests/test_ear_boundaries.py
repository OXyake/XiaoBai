"""Real EarManager HTTP/fallback boundary checks. All network is in-memory."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from test_capture_regression import STUBS as BASE

ROOT = Path(__file__).resolve().parents[1]
SCRATCH = Path(os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))
STUBS = {k:v for k,v in BASE.items() if k != 'CaptureHarness.java'}
STUBS['org/json/JSONObject.java'] = '''package org.json;
public class JSONObject {
 private final String body;public JSONObject(String s){body=s;if(!s.trim().startsWith("{")||!s.trim().endsWith("}"))throw new IllegalArgumentException("invalid JSON");}
 public boolean has(String k){return body.contains("\\\""+k+"\\\"");}
 public boolean optBoolean(String k,boolean d){return body.contains("\\\""+k+"\\\":true")?true:d;}
 public String optString(String k,String d){return d;}public int optInt(String k,int d){return d;}
}'''
STUBS['com/xiaobai/player/PlayerService.java'] = '''package com.xiaobai.player;
public class PlayerService {
 public static volatile boolean isTTS=false,ducked=false;public static volatile long generation=0;public static int responses=0;
 public static boolean shouldSuppressMic(){return isTTS;}public static void duckVolume(boolean d){ducked=d;}public static long interactionGeneration(){return generation;}
 public boolean acceptsInteraction(long g){return generation==g;}public void sendBroadcast(android.content.Intent i){}
 public void applyBrainResponse(String body,long g){responses++;}
}'''
STUBS['com/xiaobai/player/StandaloneBrain.java'] = '''package com.xiaobai.player;
public class StandaloneBrain {
 public static volatile int calls=0,active=0,maximum=0;
 public static final java.util.concurrent.CountDownLatch started=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);
 public static boolean block=false;
 public static StandaloneBrain getInstance(PlayerService s){return new StandaloneBrain();}
 public void handleText(String text,long g){}
 public void processAudio(byte[] p,long g){synchronized(StandaloneBrain.class){calls++;active++;maximum=Math.max(active,maximum);}started.countDown();if(block)try{release.await(2,java.util.concurrent.TimeUnit.SECONDS);}catch(Exception e){}synchronized(StandaloneBrain.class){active--;}}
}'''
STUBS['EarBoundaryHarness.java'] = r'''import com.xiaobai.player.*;
import java.net.*;import java.io.*;import java.lang.reflect.*;import java.util.concurrent.*;
public class EarBoundaryHarness {
 static int code=503;static String body="{}";static boolean stale=false;
 static final class Conn extends HttpURLConnection {
  Conn(URL u){super(u);}public void connect(){}public boolean usingProxy(){return false;}public void disconnect(){}
  public OutputStream getOutputStream(){return new ByteArrayOutputStream();}
  public int getResponseCode(){if(stale)PlayerService.generation++;return code;}
  public InputStream getInputStream(){return new ByteArrayInputStream(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
 }
 public static void main(String[] args)throws Exception {
  URL.setURLStreamHandlerFactory(protocol -> new URLStreamHandler(){protected URLConnection openConnection(URL u){return new Conn(u);}});
  PlayerService service=new PlayerService();EarManager ear=new EarManager(service);
  Field running=EarManager.class.getDeclaredField("running");running.setAccessible(true);running.set(ear,true);
  Method upload=EarManager.class.getDeclaredMethod("uploadAsync",byte[].class);upload.setAccessible(true);String mode=args[0];
  if("singleflight".equals(mode)) {
   StandaloneBrain.block=true;upload.invoke(ear,(Object)new byte[32000]);if(!StandaloneBrain.started.await(1,TimeUnit.SECONDS))throw new AssertionError("fallback was not called");
   upload.invoke(ear,(Object)new byte[32000]);Thread.sleep(120);int calls=StandaloneBrain.calls;StandaloneBrain.release.countDown();
   if(calls!=1||StandaloneBrain.maximum!=1)throw new AssertionError("singleflight must include fallback ASR, calls="+calls+" max="+StandaloneBrain.maximum);
  } else if("invalid".equals(mode)) {
   code=200;body="<html>wrong upstream</html>";upload.invoke(ear,(Object)new byte[32000]);Thread.sleep(180);
   if(StandaloneBrain.calls!=1||PlayerService.responses!=0)throw new AssertionError("invalid HTTP200 must fall back, not be swallowed");
  } else if("noise".equals(mode)) {
   code=200;body="{\"ok\":false}";upload.invoke(ear,(Object)new byte[32000]);Thread.sleep(180);
   if(StandaloneBrain.calls!=0||PlayerService.responses!=1)throw new AssertionError("valid noise response must not invoke fallback");
  } else if("stale".equals(mode)) {
   stale=true;upload.invoke(ear,(Object)new byte[32000]);Thread.sleep(180);
   if(StandaloneBrain.calls!=0)throw new AssertionError("cancelled host request must not start fallback ASR");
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
    def test_invalid_http_200_falls_back(self):self.run_case('invalid')
    def test_legitimate_noise_not_retried(self):self.run_case('noise')
    def test_cancelled_request_cannot_start_fallback(self):self.run_case('stale')

if __name__=='__main__':unittest.main(verbosity=2)
