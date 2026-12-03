"""Known science answers and explicit music outrank incidental mood words."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from test_standalone_regressions import STUBS as BASE

ROOT = Path(__file__).resolve().parents[1]
STUBS = {k: v for k, v in BASE.items() if k != 'StandaloneHarness.java'}
STUBS['PriorityHarness.java'] = r'''import com.xiaobai.player.*;import android.os.*;
public class PriorityHarness {
 static boolean played(PlayerService service,String title) {
  synchronized(service.events){for(String e:service.events)if(e.startsWith("PLAY|")&&e.endsWith("|"+title))return true;}
  return false;
 }
 static void awaitPlayed(PlayerService service,String title)throws Exception {
  long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
  while(System.nanoTime()<deadline){Looper.flush();if(played(service,title))return;Thread.sleep(10);}
  throw new AssertionError("explicit music must finish the async search and main-thread playback: "+service.events+" requests="+FixtureTransport.urls);
 }
 public static void main(String[] args)throws Exception {
  FixtureTransport.install();PlayerService s=new PlayerService();StandaloneBrain b=StandaloneBrain.getInstance(s);
  if("qa".equals(args[0])) {
   b.handleText("公子小哥，我很开心，天为什么是蓝的",PlayerService.interactionGeneration());Looper.flush();
   if(!s.events.contains("EMIT|com.gowild.action.face_gif|136"))throw new AssertionError("known QA must not be stolen by incidental happy/joke: "+s.events);
   boolean answered=false;for(String e:s.events)if(e.startsWith("TTS|")&&e.contains("散射"))answered=true;
   if(!answered||!FixtureTransport.urls.isEmpty())throw new AssertionError("science answer must stay exact and local: "+s.events);
  } else {
   FixtureTransport.add("music.163.com",new FixtureTransport.Response("{\"result\":{\"songs\":[{\"id\":11,\"name\":\"悲伤的歌\"}]}}",200));
   b.handleText("公子小哥，我很难过，放首悲伤的歌",PlayerService.interactionGeneration());
   awaitPlayed(s,"悲伤的歌");
   int plays=0;
   synchronized(s.events){for(String e:s.events){if(e.startsWith("PLAY|"))plays++;if(e.startsWith("UNSCOPED|"))throw new AssertionError("music must retain generation-scoped dispatch: "+s.events);}}
   if(plays!=1||FixtureTransport.urls.size()!=1||!FixtureTransport.urls.get(0).contains("music.163.com/api/search/get"))throw new AssertionError("explicit music must play exactly once via music, not mood/chat: "+s.events+" requests="+FixtureTransport.urls);
  }
  StandaloneBrain.resetForService(s);System.out.println("PASS|"+args[0]);
 }
}'''

class CompanionPriorityRegression(unittest.TestCase):
 @classmethod
 def setUpClass(cls):
  cls.temp=tempfile.TemporaryDirectory(prefix='xiaobai-priority-',dir=os.environ.get('TMPDIR','/root/.hermes/cache/scratch'))
  cls.d=Path(cls.temp.name);src=[]
  for n,c in STUBS.items():
   p=cls.d/n;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(c);src.append(str(p))
  s=(ROOT/'player/src/com/xiaobai/player/StandaloneBrain.java').read_text()
  s=s.replace('/data/local/tmp/xiaobai-qa.json',str(ROOT/'device/data/xiaobai-qa.json')).replace('/data/local/tmp/xiaobai-config.json',str(cls.d/'absent.json'))
  p=cls.d/'com/xiaobai/player/StandaloneBrain.java';p.write_text(s);src.append(str(p))
  for n in ('EmotionPolicy','EmotionReplies'):src.append(str(ROOT/'player/src/com/xiaobai/player'/(n+'.java')))
  r=subprocess.run(['javac','-encoding','UTF-8','-d',str(cls.d),*src],capture_output=True,text=True,timeout=25)
  if r.returncode:raise RuntimeError(r.stderr)
 @classmethod
 def tearDownClass(cls):cls.temp.cleanup()
 def run_case(self,c):
  r=subprocess.run(['java','-cp',str(self.d),'PriorityHarness',c],capture_output=True,text=True,timeout=6)
  self.assertEqual(0,r.returncode,r.stdout+r.stderr)
 def test_science_question_beats_incidental_happiness(self):self.run_case('qa')
 def test_explicit_music_beats_incidental_sadness(self):self.run_case('music')

if __name__=='__main__':unittest.main(verbosity=2)
