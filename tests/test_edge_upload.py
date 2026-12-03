"""ASR handoff must enter device intent routing, not legacy host playback."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from test_ear_boundaries import STUBS as BASE

ROOT = Path(__file__).resolve().parents[1]
STUBS = {k: v for k, v in BASE.items() if k != 'EarBoundaryHarness.java'}
STUBS['com/xiaobai/player/StandaloneBrain.java'] = '''package com.xiaobai.player;
public class StandaloneBrain {public static int texts=0,audios=0;public static String text="";public static StandaloneBrain getInstance(PlayerService s){return new StandaloneBrain();}public void processAudio(byte[] p,long g){audios++;}public void handleText(String t,long g){texts++;text=t;}}'''
STUBS['org/json/JSONObject.java'] = '''package org.json;
public class JSONObject {private String body;public JSONObject(String b){body=b;}public boolean has(String k){return body.contains(k);}public boolean optBoolean(String k,boolean d){return true;}public String optString(String k,String d){return "recognized_text".equals(k)?"公子小哥明天早上8点叫我起床":d;}}'''
STUBS['EdgeUploadHarness.java'] = r'''import com.xiaobai.player.*;import java.net.*;import java.io.*;import java.lang.reflect.*;
public class EdgeUploadHarness {
 static Conn last;static class Conn extends HttpURLConnection {Conn(URL u){super(u);last=this;}public void connect(){}public void disconnect(){}public boolean usingProxy(){return false;}public OutputStream getOutputStream(){return new ByteArrayOutputStream();}public int getResponseCode(){return 200;}public InputStream getInputStream(){return new ByteArrayInputStream("{\"ok\":true,\"recognized_text\":\"fixture\"}".getBytes());}}
 public static void main(String[] args)throws Exception {
  URL.setURLStreamHandlerFactory(p -> new URLStreamHandler(){protected URLConnection openConnection(URL u){return new Conn(u);}});
  PlayerService s=new PlayerService();EarManager e=new EarManager(s);Field f=EarManager.class.getDeclaredField("running");f.setAccessible(true);f.set(e,true);Method m=EarManager.class.getDeclaredMethod("uploadAsync",byte[].class);m.setAccessible(true);m.invoke(e,(Object)new byte[32000]);Thread.sleep(150);
  if(last==null||!"1".equals(last.getRequestProperty("X-Edge-Routing")))throw new AssertionError("host upload must explicitly request transcribe-only");
  if(StandaloneBrain.texts!=1||!StandaloneBrain.text.contains("8点")||PlayerService.responses!=0||StandaloneBrain.audios!=0)throw new AssertionError("recognized text must route once on device, never through legacy host response");
  f.set(e,false);System.out.println("PASS edge handoff");
 }
}'''

class EdgeUploadRegression(unittest.TestCase):
    def test_host_asr_enters_device_router_once(self):
        with tempfile.TemporaryDirectory(prefix='xiaobai-edge-upload-',dir=os.environ.get('TMPDIR','/root/.hermes/cache/scratch')) as d:
            sources=[]
            for n,c in STUBS.items():
                p=Path(d)/n;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(c);sources.append(str(p))
            sources.append(str(ROOT/'player/src/com/xiaobai/player/EarManager.java'))
            r=subprocess.run(['javac','-d',d,*sources],capture_output=True,text=True,timeout=25)
            self.assertEqual(0,r.returncode,r.stderr)
            r=subprocess.run(['java','-cp',d,'EdgeUploadHarness'],capture_output=True,text=True,timeout=5)
            self.assertEqual(0,r.returncode,r.stdout+r.stderr)

if __name__=='__main__':unittest.main(verbosity=2)
