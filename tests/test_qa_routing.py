"""Run every curated QA alias through real Android router, with all sockets denied."""
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from test_standalone_regressions import STUBS as BASE

ROOT = Path(__file__).resolve().parents[1]
STUBS = {k: v for k, v in BASE.items() if k != 'StandaloneHarness.java'}
STUBS['QaRoutingHarness.java'] = r'''import com.xiaobai.player.*;import android.os.*;import org.json.*;import java.nio.file.*;import java.lang.reflect.*;
public class QaRoutingHarness {
 public static void main(String[] args)throws Exception {
  FixtureTransport.install();final PlayerService service=new PlayerService();final StandaloneBrain brain=StandaloneBrain.getInstance(service);
  final Method route=StandaloneBrain.class.getDeclaredMethod("handleIntent",String.class,long.class);route.setAccessible(true);
  JSONArray rows=new JSONArray(new String(Files.readAllBytes(Paths.get(args[0])),"UTF-8"));int tested=0,bad=0;
  for(int i=0;i<rows.length();i++) {
   JSONObject row=rows.getJSONObject(i);JSONArray aliases=row.getJSONArray("keywords");String answer=row.getString("answer");
   for(int j=0;j<aliases.length();j++) {
    final String question=aliases.getString(j);service.events.clear();
    Looper.sync(new Runnable(){public void run(){try{route.invoke(brain,"公子小哥，"+question,PlayerService.interactionGeneration());}catch(Exception e){throw new RuntimeException(e);}}});
    Looper.flush();tested++;
    if(!service.events.contains("TTS|"+answer)||!FixtureTransport.urls.isEmpty()) {
     bad++;if(bad<=15)System.out.println("MISS|"+question+"|"+service.events);
    }
   }
  }
  StandaloneBrain.resetForService(service);System.out.println("QA_ROWS="+rows.length()+" QA_ALIASES="+tested+" FAILURES="+bad+" REQUESTS="+FixtureTransport.urls.size());
  if(bad!=0||!FixtureTransport.urls.isEmpty())throw new AssertionError("all QA aliases must resolve to their own answer without a request");
 }
}'''

class QaRoutingRegression(unittest.TestCase):
    def test_every_alias_reaches_its_local_answer(self):
        with tempfile.TemporaryDirectory(prefix='xiaobai-qa-routing-', dir=os.environ.get('TMPDIR', '/root/.hermes/cache/scratch')) as d:
            work = Path(d)
            sources = []
            for name, code in STUBS.items():
                p = work / name
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_text(code)
                sources.append(str(p))
            corpus = ROOT / 'device/data/xiaobai-qa.json'
            source = (ROOT / 'player/src/com/xiaobai/player/StandaloneBrain.java').read_text()
            source = source.replace('/data/local/tmp/xiaobai-qa.json', str(corpus)).replace('/data/local/tmp/xiaobai-config.json', str(work / 'absent.json'))
            p = work / 'com/xiaobai/player/StandaloneBrain.java'
            p.write_text(source)
            sources.append(str(p))
            sources.append(str(ROOT / 'player/src/com/xiaobai/player/EmotionPolicy.java'))
            sources.append(str(ROOT / 'player/src/com/xiaobai/player/EmotionReplies.java'))
            c = subprocess.run(['javac', '-encoding', 'UTF-8', '-Xlint:none', '-d', d, *sources], capture_output=True, text=True, timeout=30)
            self.assertEqual(0, c.returncode, c.stderr)
            r = subprocess.run(['java', '-cp', d, 'QaRoutingHarness', str(corpus)], capture_output=True, text=True, timeout=20)
            print(r.stdout)
            self.assertEqual(0, r.returncode, r.stdout + r.stderr)
            self.assertIn('REQUESTS=0', r.stdout)

if __name__ == '__main__': unittest.main(verbosity=2)
