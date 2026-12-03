"""Real router + real emotion policy; only platform and I/O are doubled."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from test_standalone_regressions import STUBS as BASE

ROOT=Path(__file__).resolve().parents[1]
STUBS={k:v for k,v in BASE.items() if k != 'StandaloneHarness.java'}
STUBS['EmotionRouteHarness.java']=r'''import com.xiaobai.player.*;import android.os.*;
public class EmotionRouteHarness {
 public static void main(String[] args)throws Exception {
  FixtureTransport.install();PlayerService s=new PlayerService();StandaloneBrain b=StandaloneBrain.getInstance(s);
  b.handleText("公子小哥，"+args[0],PlayerService.interactionGeneration());Thread.sleep(80);Looper.flush();
  if(!s.events.contains("EMIT|com.gowild.action.face_gif|"+args[1]))throw new AssertionError("selected emotion must reach device output: "+s.events);
  if(!FixtureTransport.urls.isEmpty())throw new AssertionError("daily emotion must not invoke a remote model");
  for(String e:s.events)if(e.startsWith("EMIT|com.gowild.action.turn|")){int n=Integer.parseInt(e.substring(e.lastIndexOf('|')+1));if(n!=30)throw new AssertionError("companion gesture must stay at adjacent safe notch, not 90/270");}
  StandaloneBrain.resetForService(s);System.out.println("PASS emotion "+args[0]);
 }
}'''

class EmotionRoutingRegression(unittest.TestCase):
 @classmethod
 def setUpClass(cls):
  cls.temp=tempfile.TemporaryDirectory(prefix='xiaobai-emotion-route-',dir=os.environ.get('TMPDIR','/root/.hermes/cache/scratch'))
  cls.d=cls.temp.name;sources=[]
  for n,c in STUBS.items():
   p=Path(cls.d)/n;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(c);sources.append(str(p))
  p=Path(cls.d)/'com/xiaobai/player/StandaloneBrain.java';s=(ROOT/'player/src/com/xiaobai/player/StandaloneBrain.java').read_text()
  for src,name in [('/data/local/tmp/xiaobai-qa.json','absent-qa.json'),('/data/local/tmp/xiaobai-config.json','absent-config.json')]:s=s.replace(src,str(Path(cls.d)/name))
  p.write_text(s);sources.append(str(p));sources.append(str(ROOT/'player/src/com/xiaobai/player/EmotionPolicy.java'));sources.append(str(ROOT/'player/src/com/xiaobai/player/EmotionReplies.java'))
  c=subprocess.run(['javac','-encoding','UTF-8','-d',cls.d,*sources],capture_output=True,text=True,timeout=25)
  if c.returncode:raise RuntimeError(c.stderr)
 @classmethod
 def tearDownClass(cls):cls.temp.cleanup()
 def test_daily_moods_use_factory_codes_with_bounded_gestures(self):
  for text,face in [('你真聪明',135),('我有点害羞',140),('我很难过',121),('我好想哭',106),('我很生气',118),('我有点困惑',120),('我很惊讶',119),('讲个笑话',137),('我很开心',104),('我有点无语',139)]:
   with self.subTest(text=text):
    r=subprocess.run(['java','-cp',self.d,'EmotionRouteHarness',text,str(face)],capture_output=True,text=True,timeout=5)
    self.assertEqual(0,r.returncode,r.stdout+r.stderr)

if __name__=='__main__':unittest.main(verbosity=2)
