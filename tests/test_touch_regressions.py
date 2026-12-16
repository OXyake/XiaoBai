"""Real touch handler with in-memory HTTP and Android doubles."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from test_player_regressions import STUBS as BASE

ROOT=Path(__file__).resolve().parents[1]
STUBS={k:v for k,v in BASE.items() if k not in ['PlayerHarness.java','com/xiaobai/player/TouchReceiver.java','com/xiaobai/player/PlayerService.java']}
STUBS['com/xiaobai/player/PlayerService.java']='''package com.xiaobai.player;
public class PlayerService extends android.content.Context {
 public static long generation=0;public static boolean isTTS=false;public int plays=0;
 public static long interactionGeneration(){return generation;}public void stopPlayback(String r){generation++;}
 public boolean acceptsInteraction(long g){return g==generation;}
 public void markConversationActive(){}public void playUrl(String u,String t){plays++;}
 public void playForGeneration(String u,String t,long g){if(acceptsInteraction(g))plays++;}
 public void emitForGeneration(android.content.Intent i,long g){}
}'''
STUBS['com/xiaobai/player/StandaloneBrain.java']='''package com.xiaobai.player;
public class StandaloneBrain {public static int wakes=0;public static StandaloneBrain getInstance(PlayerService s){return new StandaloneBrain();}public void touchWake(){wakes++;}}'''
STUBS['TouchHarness.java']=r'''import com.xiaobai.player.*;import java.net.*;import android.os.Looper;
public class TouchHarness {
 static Conn last;static class Conn extends HttpURLConnection {boolean closed=false;Conn(URL u){super(u);last=this;}public void connect(){}public void disconnect(){closed=true;}public boolean usingProxy(){return false;}public int getResponseCode(){return 200;}}
 public static void main(String[] args)throws Exception {
  URL.setURLStreamHandlerFactory(p -> new URLStreamHandler(){protected URLConnection openConnection(URL u){return new Conn(u);}});
  PlayerService s=new PlayerService();TouchReceiver r=new TouchReceiver(s);Looper.runSync(() -> r.onReceive(s,new android.content.Intent("com.gowild.action.clickUp_action")));Thread.sleep(120);
  if(StandaloneBrain.wakes!=1)throw new AssertionError("physical touch must wake the device brain without host");
  if(last!=null)throw new AssertionError("touch must not contact any host endpoint");
  System.out.println("PASS touch");
 }
}'''
class TouchRegression(unittest.TestCase):
 def test_touch_wakes_device_without_host_call(self):
  source=(ROOT/'player/src/com/xiaobai/player/TouchReceiver.java').read_text(encoding='utf-8')
  for forbidden in ('java.net','HttpURLConnection','192.168.124.200','/api/touch_wake'):
   self.assertNotIn(forbidden,source)
  with tempfile.TemporaryDirectory(prefix='xiaobai-touch-',dir=os.environ.get('TMPDIR','/root/.hermes/cache/scratch')) as d:
   sources=[]
   for n,c in STUBS.items():
    p=Path(d)/n;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(c);sources.append(str(p))
   sources.append(str(ROOT/'player/src/com/xiaobai/player/TouchReceiver.java'))
   c=subprocess.run(['javac','-d',d,*sources],capture_output=True,text=True,timeout=25);self.assertEqual(c.returncode,0,c.stderr)
   r=subprocess.run(['java','-cp',d,'TouchHarness'],capture_output=True,text=True,timeout=5);self.assertEqual(r.returncode,0,r.stdout+r.stderr)
if __name__=='__main__':unittest.main(verbosity=2)
