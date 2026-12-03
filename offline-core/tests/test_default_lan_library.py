"""Ordinary song requests use the owner's LAN library, not storage or public search."""
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JAVA = '''package com.xiaobai.core;
public class LanRouting {
 public static void main(String[] a) {
  LocalRouter r = new LocalRouter(); r.setNaviOnlyMusic(true);
  r.setMusicTitles(new String[]{"晴天"}, new String[]{"music/sunny.mp3"});
  Decision d=r.route(a[0], true, false, 0, 50);
  System.out.println(d.kind+"|"+d.text+"|"+d.localFile);
 }
}'''

class DefaultLanLibrary(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp=tempfile.TemporaryDirectory(); cls.addClassCleanup(cls.tmp.cleanup)
        work=Path(cls.tmp.name); h=work/'LanRouting.java'; h.write_text(JAVA)
        src=ROOT/'src/com/xiaobai/core'
        subprocess.run(['javac','--release','8','-encoding','UTF-8','-d',str(work),str(src/'Decision.java'),str(src/'LocalRouter.java'),str(h)],check=True)
    def route(self,s):
        return subprocess.check_output(['java','-cp',self.tmp.name,'com.xiaobai.core.LanRouting',s],text=True).strip().split('|')
    def test_library_before_device_match(self):
        self.assertEqual(self.route('播放晴天')[:2],['music_query','navidrome:晴天'])
    def test_missing_name_cannot_fall_into_public_search(self):
        self.assertEqual(self.route('播放不存在的测试甲')[:2],['music_query','navidrome:不存在的测试甲'])
    def test_children_request_uses_library(self):
        d=self.route('播放儿歌'); self.assertEqual(d[0],'music_query'); self.assertTrue(d[1].startswith('navidrome:'),d)
    def test_random_and_stop(self):
        self.assertEqual(self.route('随便放首歌')[:2],['music_query','navidrome:@random']); self.assertEqual(self.route('不要播放音乐')[0],'stop')
    def test_explicit_device_and_local_story_keep_working(self):
        self.assertEqual(self.route('播放本地晴天')[2],'music/sunny.mp3');self.assertTrue(self.route('讲小红帽')[2].startswith('stories/'))

if __name__=='__main__': unittest.main()
