"""Verify spoken date grammar reaches the real date parser, not a city lookup."""
import pathlib, subprocess, tempfile, unittest
ROOT=pathlib.Path(__file__).resolve().parents[2]
HARNESS=r'''
import com.xiaobai.core.LocalRouter;
import com.xiaobai.module.WeatherDates;
public class SpokenDates {
 public static void main(String[] args) {
  java.util.Calendar c=java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
  c.clear();c.set(2026,10,9,8,0,0);long now=c.getTimeInMillis();
  String[][] rows={{"上海未来一周天气","上海","0","7"},{"下周天气","","7","7"},
   {"北京明天到后天天气","北京","1","2"},{"明天到后天上海天气","上海","1","2"},
   {"上海未来二十一天天气","上海","error",""},{"上海下个月天气","上海","error",""}};
  for(String[] row:rows){
   String[] got=LocalRouter.weatherIntent(row[0]);
   if(got==null||!row[1].equals(got[0]))throw new AssertionError("missing intent or wrong city: "+row[0]);
   try{WeatherDates.Range r=WeatherDates.parse(got[1],"Asia/Shanghai",now);
    if("error".equals(row[2])||r.offset!=Integer.parseInt(row[2])||r.days!=Integer.parseInt(row[3]))throw new AssertionError("wrong range "+row[0]);
   }catch(IllegalArgumentException e){if(!"error".equals(row[2]))throw e;}
  }
  for(String text:new String[]{"故事里说明天到后天天气","不要查询下周天气","播放未来一周天气","上海昨天的故事天气"})
   if(LocalRouter.weatherIntent(text)!=null)throw new AssertionError("ambient query: "+text);
 }
}
'''
class SpokenDateTests(unittest.TestCase):
 def test_spoken_ranges(self):
  with tempfile.TemporaryDirectory() as temp:
   out=pathlib.Path(temp);h=out/'SpokenDates.java';h.write_text(HARNESS)
   files=[ROOT/'offline-core/src/com/xiaobai/core'/n for n in ['LocalRouter.java','Decision.java']]+[ROOT/'module-api/src/com/xiaobai/module'/n for n in ['WeatherDates.java','WeatherContract.java']]
   p=subprocess.run(['javac','--release','8','-encoding','UTF-8','-d',temp,*map(str,files),str(h)],capture_output=True,text=True,timeout=30)
   self.assertEqual(0,p.returncode,p.stdout+p.stderr)
   p=subprocess.run(['java','-ea','-cp',temp,'SpokenDates'],capture_output=True,text=True,timeout=10)
   self.assertEqual(0,p.returncode,p.stdout+p.stderr)
if __name__=='__main__':unittest.main()
