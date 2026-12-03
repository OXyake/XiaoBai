"""Production LocalRouter/CoreController -> provider router, no network/device IO."""
import hoststubs  # android doubles for the host javac harnesses
from pathlib import Path
import os
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
HARNESS = r'''
package com.xiaobai.core;
import com.xiaobai.bilimusic.*;
import java.util.*;

public final class MediaSearchHarness {
    static void check(boolean ok, String why) { if (!ok) throw new AssertionError(why); }
    static LocalRouter core() {
        LocalRouter r = new LocalRouter();
        r.setMusicTitles(new String[]{"晴天", "小红帽主题曲"},
            new String[]{"music/sunny.mp3", "music/red.mp3"});
        return r;
    }
    static Decision expect(String input, String kind, String query) {
        Decision d = core().route(input, true, false, 0, 50);
        check(kind.equals(d.kind), input+" kind="+d.kind+" text="+d.text);
        if (query != null) check(query.equals(d.text), input+" query="+d.text);
        return d;
    }
    static void localStories() {
        // 泛化故事请求现在先联网检索、失败再回落到内置故事（LocalRouter:676-679）。
        for (String s : new String[]{"讲个故事", "讲个儿童故事"})
            check(expect(s,"story_query","online:儿童故事").localFile.isEmpty(), s);
        for (String s : new String[]{"播放本地儿童故事", "听离线故事"})
            check(expect(s,"story",null).localFile.startsWith("stories/"), s);
        for (String s : new String[]{"讲小红帽", "我想听小红帽的故事", "播放本地小红帽", "听离线小红帽的故事"})
            check(expect(s,"story",null).localFile.endsWith("story_xiaohongmao.mp3"), s);
        expect("讲本地白雪公主的故事", "reply", null);
        expect("播放本地不存在的歌", "reply", null);
        expect("播放晴天", "music", null);
        expect("来一首小红帽主题曲", "music", null);
    }
    static void onlineStories() {
        expect("讲个在线儿童故事", "story_query", "online:儿童故事");
        expect("在线讲个儿童故事", "story_query", "online:儿童故事");
        expect("请给我播放一个在线儿童故事吧", "story_query", "online:儿童故事");
        expect("我想听网上的小红帽故事", "story_query", "online:小红帽 儿童故事");
        expect("播放在线三只小猪", "story_query", "online:三只小猪 儿童故事");
        expect("讲个在线睡前故事", "story_query", "online:睡前故事");
        expect("我想听白雪公主的故事", "story_query", "online:白雪公主 儿童故事");
        expect("讲个白雪公主", "story_query", "online:白雪公主 儿童故事");
        expect("播放儿童故事白雪公主", "story_query", "online:白雪公主 儿童故事");
        expect("播放在线儿歌", "music_query", "online:儿歌");
        expect("用网易云播放在线儿童故事", "story_query", "netease:儿童故事");
        expect("在线用Navi讲小红帽故事", "story_query", "navidrome:小红帽 儿童故事");
        expect("播放童话镇", "music_query", "童话镇");
        expect("播放神话情话", "music_query", "神话情话");
    }
    static void sources() {
        String[][] cases = {
            {"用Navi搜晴天", "navidrome:晴天"},
            {"在Navidrome里播放晴天", "navidrome:晴天"},
            {"NAVI播放晴天", "navidrome:晴天"},
            {"播放Navi的晴天", "navidrome:晴天"},
            {"用Bili搜索青花瓷", "bilibili:青花瓷"},
            {"B站放晴天", "bilibili:晴天"},
            {"请在哔哩哔哩上播放晴天", "bilibili:晴天"},
            {"网易云播放晴天", "netease:晴天"},
            {"用网易云音乐搜晴天", "netease:晴天"},
            {"播放网易云的晴天", "netease:晴天"},
            {"用NetEase搜索晴天", "netease:晴天"}
        };
        for (String[] c : cases) expect(c[0], "music_query", c[1]);
        expect("用Navi讲小红帽故事", "story_query", "navidrome:小红帽 儿童故事");
        expect("在B站上播放儿童故事", "story_query", "bilibili:儿童故事");
        expect("网易云播放白雪公主的故事", "story_query", "netease:白雪公主 儿童故事");
        expect("播放Navi主题曲", "music_query", "Navi主题曲");
        expect("讲在线本地儿童故事", "reply", null);
        expect("用Navi在B站搜索晴天", "reply", null);
        expect("播放Never Gonna Give You Up", "music_query", "Never Gonna Give You Up");
    }
    static void boundaries() {
        for (String s : new String[]{"在线儿童故事", "用Navi搜晴天", "讲个在线儿童故事"}) {
            Decision d=core().route(s,false,false,0,50);
            check("ignore".equals(d.kind), "sleep gate "+s);
            d=core().route("公子小哥，"+s,false,false,0,50);
            check(d.wake && d.kind.endsWith("_query"), "wake payload "+s);
        }
        // 笑话走本地 daily_text 预录库（LocalRouter:576-580），其余仍是兜底 reply。
        Decision joke=expect("讲个笑话","daily_text",null);
        check(joke.localFile.isEmpty() || joke.localFile.startsWith("daily/"), "讲个笑话");
        for (String s : new String[]{"我看到在线儿童故事几个字", "不是要用Navi搜晴天", "Navi是什么", "在线是什么意思"}) {
            Decision d=expect(s,"reply",null);
            check(d.localFile.isEmpty() || d.localFile.startsWith("prompts/"), s);
        }
        expect("不要播放在线儿童故事", "stop", null);
        expect("停止播放故事", "stop", null);
    }
    static final class Source implements IMusicSource {
        final String id; int searches, resolves, limit; String keyword; boolean available=true;
        boolean fail, empty, unresolved;
        Source(String id) { this.id=id; }
        public String getSourceId(){return id;}
        public String getSourceName(){return id;}
        public boolean isAvailable(){return available;}
        public List<BiliTrack> search(String kw,int n) throws Exception {
            searches++; keyword=kw; limit=n;
            if(fail) throw new Exception("fixture failure");
            if(empty) return Collections.emptyList();
            String url="local".equals(id)?"file:///fixture/song.mp3":"https://example.test/"+id+".mp3";
            return Collections.singletonList(new BiliTrack("",0,0,0,kw,"fixture",1,"",unresolved?"":url,"","","","",0,id));
        }
        public BiliTrack resolve(BiliTrack t){resolves++;return unresolved?null:t;}
    }
    static void provider() throws Exception {
        Source local=new Source("local"), bili=new Source("bilibili"), navi=new Source("navidrome"), net=new Source("netease");
        MusicSourceRouter r=new MusicSourceRouter(new MusicConfig(),null,Arrays.<IMusicSource>asList(local,bili,navi,net));
        String[][] cases={{"用Navi搜晴天","navidrome"},{"用Bili搜晴天","bilibili"},{"网易云播放晴天","netease"},
            {"讲个在线儿童故事","bilibili"},{"用Navi讲小红帽故事","navidrome"}};
        for(String[] c:cases){
            Decision d=core().route(c[0],true,false,0,50);
            List<BiliTrack> out=r.searchAndResolve(d.text,5);
            check(!out.isEmpty()&&c[1].equals(out.get(0).source), c[0]+" wrong provider");
            check(local.searches==0,"explicit online/source must bypass local");
            check(!out.get(0).title.contains(":"),"selector leaked into keyword");
        }
        int old=bili.searches;
        navi.empty=true;
        check(r.searchAndResolve("navidrome:missing",5).isEmpty(),"no cross-source fallback");
        navi.empty=false;navi.fail=true;
        check(r.searchAndResolve("navidrome:missing",5).isEmpty(),"exception must not fallback");
        navi.fail=false;navi.unresolved=true;
        check(r.searchSource("Navi","missing",5).isEmpty(),"unresolved must not succeed");
        navi.unresolved=false;navi.available=false;
        int n=navi.searches;
        check(r.searchSource("Navi","晴天",5).isEmpty()&&navi.searches==n,"disabled source queried");
        check(bili.searches==old&&net.searches==1,"unselected sources queried");
        check(r.searchSource("unknown","晴天",5).isEmpty(),"unknown source fallback");
        check(r.searchAndResolve("navidrome:",5).isEmpty(),"empty query fallback");
        check("local".equals(r.searchAndResolve("ordinary title",5).get(0).source),"default local-first");
        local.empty=true;bili.fail=true;navi.available=true;
        check("navidrome".equals(r.searchAndResolve("ordinary title",99).get(0).source),"waterfall broken");
        check(navi.limit==20,"limit clamp");
    }
    static final class Port implements CoreController.MusicPort {
        String query="", file="", speech=""; long token; int volume;
        public void cancelOutput(){} public void cancelOutput(boolean keep){}
        public void volumeSet(int target,long r){volume=target;}
        public void play(String f,boolean m,long t){file=f;token=t;}
        public void synthesize(String s,long t){speech=s;token=t;}
        public void pause(){} public void resume(){} public void volume(int d,long r){} public void show(int f,String s){} public void motion(int f,String c,String s){}
        public void queryMusic(String q,long t){query=q;token=t;}
    }
    static void controller() {
        Port p=new Port();CoreState s=new CoreState();CoreController c=new CoreController(core(),s,p);
        c.accept("公子小哥讲个在线儿童故事",c.revision(),1,0,50);
        check("online:儿童故事".equals(p.query)&&p.speech.isEmpty(),"story query fell into TTS");
        long old=p.token;check(c.waitingForMusic(old),"shared pending ownership");
        c.accept("公子小哥讲小红帽",c.revision(),2,0,50);
        check(p.file.endsWith("story_xiaohongmao.mp3"),"local story replaced by query");
        c.musicResult(old,false,"stale",120);
        check(p.speech.isEmpty()&&!c.waitingForMusic(old),"stale story result spoken");
        c.accept("公子小哥用Navi搜晴天",c.revision(),3,0,50);
        check("navidrome:晴天".equals(p.query),"selector lost before MusicClient");
        old=p.token;c.stop(4);c.musicResult(old,false,"stale",120);
        check(p.speech.isEmpty(),"stopped query emitted speech");
    }
    public static void main(String[] args) throws Exception {
        if("local".equals(args[0]))localStories();
        else if("online".equals(args[0]))onlineStories();
        else if("sources".equals(args[0]))sources();
        else if("boundaries".equals(args[0]))boundaries();
        else if("provider".equals(args[0]))provider();
        else if("controller".equals(args[0]))controller();
        else throw new AssertionError(args[0]);
        System.out.println("PASS "+args[0]);
    }
}
'''

class MediaSearchRoutingTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory(prefix='media-routing-')
        cls.addClassCleanup(cls.tmp.cleanup)
        work = Path(cls.tmp.name)
        h = work / 'MediaSearchHarness.java'
        h.write_text(HARNESS)
        bili = ROOT / 'bili-music'
        jars = sorted((bili / 'libs').glob('*.jar')) + [bili / 'tests/lib/android-json-0.0.20131108.vaadin1.jar']
        cls.cp = os.pathsep.join(map(str, [work] + jars))
        sources = [p for p in (bili / 'src').rglob('*.java') if p.name not in ('BiliMusicService.java', 'IMusicModule.java', 'IMusicEvents.java')]
        sources += [ROOT / 'offline-core/src/com/xiaobai/core' / (n + '.java') for n in ('Decision', 'Emotion', 'LocalRouter', 'CoreController', 'CoreState')]
        p = subprocess.run(['javac', '-sourcepath', hoststubs.SOURCEPATH, '--release', '8', '-encoding', 'UTF-8', '-cp', cls.cp, '-d', str(work), *map(str, sources), str(h)], capture_output=True, text=True, timeout=40)
        if p.returncode:
            raise AssertionError(p.stdout + p.stderr)

    def scenario(self, name):
        p = subprocess.run(['java', '-cp', self.cp, 'com.xiaobai.core.MediaSearchHarness', name], capture_output=True, text=True, timeout=10)
        self.assertEqual(0, p.returncode, p.stdout + p.stderr)
        self.assertIn('PASS ' + name, p.stdout)

for name in ('local', 'online', 'sources', 'boundaries', 'provider', 'controller'):
    setattr(MediaSearchRoutingTests, 'test_' + name, lambda self, name=name: self.scenario(name))
