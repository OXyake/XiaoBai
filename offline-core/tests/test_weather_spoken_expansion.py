"""Compile and execute the production router; one unittest per utterance."""
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
POSITIVE = [
    ('上海明天会不会下雨', '上海', '明天'), ('明天上海要不要带伞', '上海', '明天'),
    ('北京后天气温多少', '北京', '后天'), ('今天温度几度', '', '今天'),
    ('温度是多少度', '', '今天'), ('气温有多少度', '', '今天'),
    ('今天有没有雨', '', '今天'), ('下雪吗', '', '今天'),
    ('会不会下雪', '', '今天'), ('需要带伞吗', '', '今天'),
    ('需不需要带雨伞', '', '今天'), ('用不用带伞', '', '今天'),
    ('未来七天天气好不好', '', '未来七天'), ('告诉我上海明天气温', '上海', '明天'),
    ('麻烦帮我看一下北京明天天气怎样', '北京', '明天'),
    ('本地天气如何', '', '今天'), ('这里明天热不热', '', '明天'),
    ('今日上海天气怎么样', '上海', '今日'), ('现在冷不冷', '', '现在'),
    ('未来七天天天气怎么样', '', '未来七天'),
    # Natural phrasings reported missing on the device: the request verb or the
    # trailing politeness must not turn a forecast into "没听懂"/点歌.
    ('报明天的天气预报', '', '明天'), ('明天天气预报一下', '', '明天'),
    ('明天天气情况', '', '明天'), ('明天天气给我报一下', '', '明天'),
    ('我要听明天的天气预报', '', '明天'), ('明天是什么天气', '', '明天'),
    ('明天天气预报播一下', '', '明天'), ('报明天天气', '', '明天'),
]
for when in ('未来2小时', '未来两小时', '未来二小时', '接下来两个小时', '今后两小时内', '两小时内', '未来的二个小时'):
    for city_first in (True, False):
        POSITIVE.append(((('上海' + when) if city_first else (when + '上海')) + '会不会下雨', '上海', '未来2小时'))
POSITIVE += [('未来 2 小时天气怎么样', '', '未来2小时'), ('接下来两小时要不要带伞', '', '未来2小时')]
NEGATIVE = [
    '不要查询上海天气', '别查未来两小时天气', '我不想知道明天会不会下雨',
    '故事里说上海会下雨', '播放未来两小时天气', '放一首下雨', '唱今天会下雨',
    '天气这首歌', '我觉得今天冷不冷', '他说上海下雨', '如果明天下雨',
    '明天上海后天下雨', '上海昨天明天下雨', '未来三小时天气', '未来12小时天气',
    '未来二十二小时天气', '明天两小时天气', '两小时后下雨', '过去两小时天气',
    '未来两小时之后天气', '未来七天天天天气', '空调温度多少度', '水温多少度',
    '提醒我带伞', '记得带伞', '我会带伞', '我要带伞', '外面正在下雨',
    '故事主角叫天气', '公子小哥在故事里问未来两小时天气',
]
HARNESS = '''import com.xiaobai.core.*;
public final class WeatherSpokenProbe {
 public static void main(String[] a) {
  String[] intent=LocalRouter.weatherIntent(a[0]);
  LocalRouter router=new LocalRouter();router.setWeatherModuleEnabled(true);
  Decision d=router.route(a[0],false,false,0,50);
  if(a.length==1){if(intent!=null||d.kind.equals("weather_query"))throw new AssertionError(a[0]+" -> "+java.util.Arrays.toString(intent));}
  else {
   if(intent==null||!a[1].equals(intent[0])||!a[2].equals(intent[1])||!d.kind.equals("weather_query"))throw new AssertionError(a[0]+" -> "+java.util.Arrays.toString(intent)+" / "+d.kind);
   Decision wake=router.route("公子小哥呀，"+a[0],false,false,0,50);
   if(!wake.wake||!wake.kind.equals("weather_query"))throw new AssertionError("wake path");
  }
 }
}'''

class WeatherSpokenExpansionTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='weather-spoken-')
        cls.addClassCleanup(cls.temp.cleanup)
        cls.folder = Path(cls.temp.name)
        h = cls.folder / 'WeatherSpokenProbe.java'
        h.write_text(HARNESS)
        sources = [ROOT / 'offline-core/src/com/xiaobai/core' / name for name in ('LocalRouter.java', 'Decision.java')]
        p = subprocess.run(['javac', '--release', '8', '-encoding', 'UTF-8', '-d', str(cls.folder), *map(str, sources), str(h)], capture_output=True, text=True, timeout=30)
        if p.returncode:
            raise AssertionError(p.stdout + p.stderr)

    def utterance(self, row):
        p = subprocess.run(['java', '-ea', '-cp', str(self.folder), 'WeatherSpokenProbe', *row], capture_output=True, text=True, timeout=10)
        self.assertEqual(0, p.returncode, p.stdout + p.stderr)

for index, row in enumerate(POSITIVE):
    setattr(WeatherSpokenExpansionTests, f'test_positive_{index:02d}', lambda self, row=row: self.utterance(row))
for index, text in enumerate(NEGATIVE):
    setattr(WeatherSpokenExpansionTests, f'test_negative_{index:02d}', lambda self, text=text: self.utterance((text,)))
