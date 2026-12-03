"""Spoken-command regressions against real router/controller code, no device I/O."""
import hoststubs  # android doubles for the host javac harnesses
from pathlib import Path
import subprocess
import tempfile
import unittest

SRC = Path(__file__).resolve().parents[1] / 'src/com/xiaobai/core'

HARNESS = r'''
package com.xiaobai.core;
import java.util.ArrayList;
import java.util.List;

public final class SpokenHarness {
    static void check(boolean value, String why) {
        if (!value) throw new AssertionError(why);
    }
    static LocalRouter router() {
        LocalRouter r = new LocalRouter();
        r.setMusicTitles(new String[]{"小星星", "两只老虎", "测试儿歌曲", "啊朋友再见", "夜曲啊"},
            new String[]{"music/twinkle.mp3", "music/two_tigers.mp3", "music/children.mp3",
                "music/friends.mp3", "music/night.mp3"});
        return r;
    }
    static Decision expect(LocalRouter r, String input, String kind, String file,
                           boolean active, boolean media, boolean woke) {
        Decision d = r.route(input, active, media, 0, 50);
        check(kind.equals(d.kind), input + ": expected " + kind + ", got " + d.kind + " / " + d.text);
        check(file.equals(d.localFile), input + ": unexpected file " + d.localFile);
        check(woke == d.wake, input + ": wake flag lost or fabricated");
        return d;
    }
    static class Ports implements CoreController.Port {
        List<String> events = new ArrayList<String>();
        String file = ""; long token; int plays, tts;
        public void cancelOutput() { events.add("cancel"); }
        public void play(String f, boolean media, long t) { file=f; token=t; plays++; events.add("play:"+f); }
        public void synthesize(String text, long t) { file=""; token=t; tts++; events.add("tts"); }
        public void pause() { events.add("pause"); }
        public void resume() { events.add("resume"); }
        public void volume(int delta, long revision) { events.add("volume:"+delta); }
        public void volumeSet(int target, long revision) { events.add("volumeSet:"+target); }
        public void cancelOutput(boolean keepMedia) {}
        public void show(int face, String status) { events.add("show"); }
        public void motion(int face, String cue, String s) { events.add("motion:"+cue); }
    }
    static void pureWake() {
        for (String input : new String[]{"公子小哥呀", "喂，公子小哥啊！", "公子小哥呀，公子小哥哥啊",
                "诶，公子小歌呢，公子小哥！", "公子小哥啊，公子小哥呀，公子小哥哦"}) {
            Ports p=new Ports(); CoreState s=new CoreState(); CoreController c=new CoreController(router(),s,p);
            c.accept(input,c.revision(),1000,0,50);
            check(p.plays==1 && p.tts==0 && p.file.equals("prompts/zaine.mp3"),
                input+": pure wake must use exactly one cached prompt");
            check(c.prepared(p.token,false,1001),"owned wake callback");
            c.finished(p.token,true,1002);
            check(s.active(1003),"wake reply keeps follow-up window");
        }
    }
    static void wakePayload() {
        LocalRouter r=router();
        for (String input : new String[]{"公子小哥呀，播放小星星", "喂，公子小哥啊放首歌",
                "播放小星星，公子小哥呀", "公子小哥呀，公子小哥啊，播放小星星吧",
                "公子小哥啊，播放小星星，公子小哥哥呢"}) {
            // Fresh cursor per phrase keeps generic music deterministic.
            expect(router(),input,"music","music/twinkle.mp3",false,false,true);
        }
        for (String input : new String[]{"公子小哥呀，讲个小红帽的故事吧", "讲个小红帽的故事，公子小哥啊",
                "公子小哥哥呢，公子小歌啊，讲个小红帽"})
            expect(r,input,"story","stories/story_xiaohongmao.mp3",false,false,true);
        expect(r,"公子小哥呀，暂停音乐","pause","",false,true,true);
    }
    static void colloquialMedia() {
        for (String input : new String[]{"来首歌", "给我来一首歌", "我想听一首歌", "请帮我放首歌"})
            expect(router(),input,"music","music/twinkle.mp3",true,false,false);
        LocalRouter r=router();
        for (String input : new String[]{"来一首小星星", "帮我播放小星星", "我想听一首小星星", "请给我放一首小星星吧"})
            expect(r,input,"music","music/twinkle.mp3",true,false,false);
        expect(r,"给我来一首儿歌","music","music/children.mp3",true,false,false);
        // LocalRouter.storyRequest(): a generic request searches the owner library first
        // (online:儿童故事) and queues the next packaged story behind the query.
        for (String input : new String[]{"我想听一个故事", "帮我讲个故事", "给我来一段故事"}) {
            Decision d=expect(router(),input,"story_query","",true,false,false);
            check(d.text.equals("online:儿童故事"),input+": generic story must keep child-story context");
        }
        for (String input : new String[]{"我想听一个小红帽的故事", "请帮我讲个小红帽", "放一个小红帽的故事"})
            expect(r,input,"story","stories/story_xiaohongmao.mp3",true,false,false);
        for (String input : new String[]{"我想听白雪公主的故事", "放一个白雪公主的故事", "来一个白雪公主的故事"}) {
            Decision d=expect(r,input,"story_query","",true,false,false);
            check(d.text.equals("online:白雪公主 儿童故事"),input+": missing story must retain child-story context");
        }
        Decision missing=expect(r,"来一首不存在的歌","music_query","",true,false,false);
        check(missing.text.equals("不存在的歌"),"missing title preserved as query");
    }
    static void controls() {
        String[][] groups={
            {"停止音乐", "停止播放故事", "音乐停止播放", "故事关掉"},
            {"暂停音乐", "暂停播放故事", "音乐暂停", "故事停一下", "先暂停一下"},
            {"继续音乐", "继续播放故事", "音乐继续播放", "故事接着讲"},
            {"下一个", "换一个", "切歌"}
        };
        String[] kinds={"stop","pause","resume","next"}; LocalRouter r=router();
        for(int i=0;i<groups.length;i++) for(String input:groups[i]) {
            expect(r,input,kinds[i],"",true,true,false);
            expect(r,input,"ignore","",false,false,false);
            expect(r,input,kinds[i],"",false,true,false);
            expect(r,"公子小哥呀，"+input,kinds[i],"",false,true,true);
        }
        // "接着讲故事" is a story request, not a media resume (LocalRouter STORY_CONTINUE).
        expect(r,"接着讲故事","story_resume","stories/story_wuyasheshui.mp3",true,true,false);
        expect(r,"公子小哥呀，接着讲故事","story_resume","stories/story_wuyasheshui.mp3",false,true,true);
        for(String input:new String[]{"停止一下", "停止播放一下", "停下来", "关掉嘛"})
            expect(r,input,"stop","",false,true,false);
        for(String input:new String[]{"不要停止", "不是停止", "他说停止", "停止不了", "停止了吗", "停止是啥", "停止音乐然后继续", "停下来了以后再说"})
            expect(r,input,"ignore","",false,true,false);
    }
    static void titleIntegrity() {
        LocalRouter r=router();
        // Greetings are pre-rendered daily lines (LocalRouter.daily(): daily_text + daily/reply_*.mp3).
        Decision greeting=expect(r,"公子小哥哈喽","daily_text","daily/reply_0_0.mp3",false,false,true);
        check(!greeting.text.contains("还不懂"),"wake particles must preserve greeting characters");
        expect(router(),"公子小哥啊，哈喽","daily_text","daily/reply_0_0.mp3",false,false,true);
        expect(r,"公子小哥呀，播放啊朋友再见","music","music/friends.mp3",false,false,true);
        expect(r,"播放夜曲啊","music","music/night.mp3",true,false,false);
        expect(r,"播放夜曲啊吧","music","music/night.mp3",true,false,false);
        r.setMusicTitles(new String[]{"夜曲", "夜曲啊"},new String[]{"music/short.mp3", "music/long.mp3"});
        expect(r,"播放夜曲啊","music","music/long.mp3",true,false,false);
        expect(r,"播放夜曲啊吧","music","music/long.mp3",true,false,false);
        r.setMusicTitles(new String[]{"龟兔赛跑", "小红帽主题曲"},new String[]{"music/collision.mp3","music/red.mp3"});
        expect(r,"播放龟兔赛跑","story","stories/story_guitusaipao.mp3",true,false,false);
        expect(r,"来一首小红帽主题曲","music","music/red.mp3",true,false,false);
    }
    static void boundaries() {
        LocalRouter r=router();
        for(String input:new String[]{"故事里的公子小哥很勇敢", "我想听一个故事", "来首歌", "你好", "嗯", "。"})
            expect(r,input,"ignore","",false,false,false);
        // Negated/quoted controls execute nothing. The router now drops them silently
        // instead of speaking an acknowledgement; the bounded set is still enforced.
        for(String input:new String[]{"别暂停音乐", "不要停止播放故事", "下一首是什么歌", "不是要播放小星星",
                "故事里的人说停止了", "我看到播放音乐四个字", "我不想睡觉"})
            expect(r,input,"ignore","",true,true,false);
        Decision negated=expect(r,"不要调大音量","reply","",true,true,false);
        check(negated.text.contains("不动"),"negated volume must answer without changing the speaker");
        for(String input:new String[]{"不要播放小星星", "别讲小红帽", "我不想听故事"})
            expect(r,input,"stop","",true,true,false);
    }
    static void nextMusic() {
        LocalRouter r=new LocalRouter(); r.setMusicTitles(new String[]{"小星星","两只老虎"},
            new String[]{"music/twinkle.mp3","music/two_tigers.mp3"});
        CoreState s=new CoreState(); Ports p=new Ports(); CoreController c=new CoreController(r,s,p);
        c.accept("公子小哥播放小星星",c.revision(),1000,0,50); long old=p.token;
        check(c.prepared(old,true,1001),"prepare named song");
        c.accept("公子小哥下一首",c.revision(),1002,0,50);
        check(p.file.equals("music/two_tigers.mp3"),"next must follow explicitly selected song, not repeat it");
        int events=p.events.size(); c.finished(old,false,1003);
        check(p.events.size()==events,"stale completion after next stays silent");
        check(c.prepared(p.token,true,1004),"prepare next song");
        c.accept("公子小哥下一首",c.revision(),1005,0,50);
        check(p.file.equals("music/twinkle.mp3"),"playlist wraps");
    }
    static void nextStory() {
        CoreState s=new CoreState(); Ports p=new Ports(); CoreController c=new CoreController(router(),s,p);
        c.accept("公子小哥讲个小红帽",c.revision(),1000,0,50);
        check(c.prepared(p.token,true,1001),"prepare named story");
        c.accept("公子小哥下一个",c.revision(),1002,0,50);
        check(p.file.equals("stories/story_xiaomaguoghe.mp3"),"next follows named story, not music or first story");
        c.accept("公子小哥讲个乌鸦喝水",c.revision(),1003,0,50);
        c.accept("公子小哥换一个",c.revision(),1004,0,50);
        check(p.file.equals("stories/story_guitusaipao.mp3"),"stories wrap");
    }
    static void nextWake() {
        CoreState s=new CoreState(); Ports p=new Ports(); CoreController c=new CoreController(new LocalRouter(),s,p);
        c.accept("公子小哥下一首",c.revision(),1000,0,50);
        check(p.tts==1 && p.plays==0,"empty music gives a local reply");
        check(s.active(1001),"next resolution must preserve explicit wake flag");
        check(c.prepared(p.token,false,1002),"prepare missing-media reply"); c.finished(p.token,true,1003);
        c.accept("你好",c.revision(),1004,0,50);
        check(p.file.equals("daily/reply_0_0.mp3"),"follow-up accepted after empty playlist response");
    }
    static void controllerControls() {
        for(String start:new String[]{"公子小哥呀，播放小星星", "公子小哥呀，讲个小红帽"}) {
            CoreState s=new CoreState(); Ports p=new Ports(); CoreController c=new CoreController(router(),s,p);
            c.accept(start,c.revision(),1000,0,50); long token=p.token;
            check(p.plays==1 && p.tts==0,"same-turn wake payload outputs only requested media");
            check(c.prepared(token,true,1001),"media prepared");
            c.accept("暂停音乐",c.revision(),1002,0,50);
            check(s.paused() && p.events.contains("pause"),"qualified pause delegates to current media");
            int n=p.events.size();
            c.accept("继续播放",c.revision(),1003,0,50);
            check(!s.paused() && p.events.size()>n,"resume in owned media session executes without another wake");
            c.accept("公子小哥啊，继续播放故事",c.revision(),1004,0,50);
            check(!s.paused() && p.events.contains("resume"),"qualified resume preserves output");
            c.accept("公子小哥呀，大声一点",c.revision(),1005,0,50);
            check(p.events.contains("volume:1"),"volume delegates without replay");
            check(s.generation()==token && p.plays==1 && p.tts==0,"controls never replace media with speech");
            c.accept("停止播放故事",c.revision(),1006,0,50);
            check(!s.media() && !s.active(1007),"stop ends session");
            n=p.events.size(); c.finished(token,false,1008);
            check(p.events.size()==n,"late stopped-media failure stays silent");
        }
    }
    public static void main(String[] args) {
        switch(args[0]) {
            case "pure_wake": pureWake(); break;
            case "wake_payload": wakePayload(); break;
            case "colloquial_media": colloquialMedia(); break;
            case "controls": controls(); break;
            case "title_integrity": titleIntegrity(); break;
            case "boundaries": boundaries(); break;
            case "next_music": nextMusic(); break;
            case "next_story": nextStory(); break;
            case "next_wake": nextWake(); break;
            case "controller_controls": controllerControls(); break;
            default: throw new AssertionError(args[0]);
        }
        System.out.println("PASS " + args[0]);
    }
}
'''


class SpokenRoutingTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='xiaobai-spoken-routing-')
        cls.addClassCleanup(cls.temp.cleanup)
        cls.folder = Path(cls.temp.name)
        harness = cls.folder / 'SpokenHarness.java'
        harness.write_text(HARNESS, encoding='utf-8')
        sources = [SRC / (name + '.java') for name in
                   ('Decision', 'LocalRouter', 'CoreState', 'CoreController', 'Emotion')]
        result = subprocess.run(['javac', '-sourcepath', hoststubs.SOURCEPATH, '--release', '8', '-encoding', 'UTF-8',
            '-Xlint:all,-options', '-Werror', '-d', str(cls.folder),
            *map(str, sources), str(harness)], capture_output=True, text=True, timeout=30)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def scenario(self, name):
        result = subprocess.run(['java', '-ea', '-cp', str(self.folder),
            'com.xiaobai.core.SpokenHarness', name], capture_output=True, text=True, timeout=10)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('PASS ' + name, result.stdout)

    def test_repeated_particle_wake_uses_one_cached_prompt(self):
        self.scenario('pure_wake')

    def test_prefix_suffix_particles_preserve_same_turn_payload(self):
        self.scenario('wake_payload')

    def test_colloquial_requests_and_missing_story_classification(self):
        self.scenario('colloquial_media')

    def test_media_qualified_controls_keep_standby_gate(self):
        self.scenario('controls')

    def test_media_stop_tolerates_only_bounded_asr_tail(self):
        self.scenario('controls')

    def test_title_particles_and_story_music_collision(self):
        self.scenario('title_integrity')

    def test_negated_quoted_and_ambient_input_stays_bounded(self):
        self.scenario('boundaries')

    def test_next_music_advances_named_selection_and_wraps(self):
        self.scenario('next_music')

    def test_next_story_retains_type_and_advances_named_selection(self):
        self.scenario('next_story')

    def test_next_missing_media_retains_wake_session(self):
        self.scenario('next_wake')

    def test_spoken_controls_delegate_without_replacing_current_media(self):
        self.scenario('controller_controls')


if __name__ == '__main__':
    unittest.main(verbosity=2)
