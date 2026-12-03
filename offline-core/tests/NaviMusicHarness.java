package com.xiaobai.core;

import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import com.xiaobai.module.LocalProtocol;
import org.json.JSONObject;
import static com.xiaobai.core.P1BusinessCloseoutHarness.*;

/** Real core + MusicClient, deterministic Binder/clock/audio boundary fixtures. */
public final class NaviMusicHarness {
    static final String RANDOM = "navidrome:@random";

    static void setupNavi() throws Exception {
        setup();
        ((LocalRouter)get("router")).setNaviOnlyMusic(true);
    }
    static void command(String text) {
        controller.accept(text, controller.revision(), SystemClock.elapsedRealtime(), 0, 50);
        Handler.drain();
    }
    static void reply(int index, String source) throws Exception {
        JSONObject track = new JSONObject().put("title", "fixture song")
                .put("source", source).put("stream_url", "https://example.test/song.mp3");
        fakeMusic.callbacks.get(index).onResult(fakeMusic.ids.get(index),
                new JSONObject().put("version", 1).put("ok", true).put("track", track).toString());
        Handler.drain();
    }
    static Bundle latest(int op) {
        for (int i = audio.sent.size() - 1; i >= 0; i--)
            if (audio.sent.get(i).getInt("op") == op) return new Bundle(audio.sent.get(i));
        throw new AssertionError("missing op " + op);
    }
    static int count(int op) {
        int n = 0;
        for (Bundle b : audio.sent) if (b.getInt("op") == op) n++;
        return n;
    }
    static void event(Bundle play, int kind) {
        Bundle ev = new Bundle(play); ev.putInt("state", kind);
        audio.listener.event(ev); Handler.drain();
    }
    static Bundle startMusic() throws Exception {
        setupNavi(); command("小白播放晴天"); connectMusic();
        check(fakeMusic.keywords.get(0).equals("navidrome:晴天"), "unpackaged song starts the Navi-first waterfall");
        reply(0, "navidrome");
        check(!state.media(), "resolved is not started");
        Bundle play = latest(LocalProtocol.PLAY_STREAM);
        event(play, LocalProtocol.STARTED);
        check(state.media(), "STARTED prepares real media");
        return play;
    }
    static LocalRouter router() {
        LocalRouter r = new LocalRouter();
        // Empty packaged catalog: this fixture exercises the Navi library only.
        r.setMusicTitles(new String[0], new String[0]);
        r.setNaviOnlyMusic(true); return r;
    }
    static void routing(String name) {
        LocalRouter r = router();
        if (name.equals("route_generic")) {
            for (String s : new String[]{"播放音乐", "放首歌", "音乐", "歌曲", "我想听音乐", "搜索音乐", "播放在线音乐", "用Navi播放音乐", "随机放一首歌", "随便来首歌", "播放随机歌曲"}) {
                Decision d = r.route(s, true, false, 0, 50);
                check("music_query".equals(d.kind) && RANDOM.equals(d.text), s + " -> " + d.kind + ":" + d.text);
            }
        } else if (name.equals("route_named")) {
            // Unprefixed requests are waterfall queries (Navi first, then fallbacks).
            String[][] cases = {{"播放两只老虎", "navidrome:两只老虎"}, {"播放哈喽", "navidrome:哈喽"}, {"播放晴天", "navidrome:晴天"},
                    {"搜索青花瓷", "navidrome:青花瓷"}, {"我想听Never Gonna Give You Up", "navidrome:Never Gonna Give You Up"},
                    {"播放在线晴天", "navidrome:晴天"}, {"播放在线音乐", "navidrome:@random"}, {"播放摇滚", "navidrome:摇滚"}, {"播放晴天啊", "navidrome:晴天"}};
            for (String[] c : cases) {
                Decision d = r.route(c[0], true, false, 0, 50);
                check("music_query".equals(d.kind) && c[1].equals(d.text), c[0] + " -> " + d.text);
            }
            check("navidrome:晴天".equals(r.route("用Navi搜晴天", true, false, 0, 50).text), "explicit Navi stays direct");
        } else if (name.equals("route_sources")) {
            String[][] named = {{"B站播放晴天", "bilibili:晴天"}, {"用网易云搜晴天", "netease:晴天"},
                    {"QQ音乐播放晴天", "qqmusic:晴天"}, {"播放本地两只老虎", "local:两只老虎"},
                    {"播放离线音乐", "local:音乐"}};
            for (String[] c : named) {
                Decision d = r.route(c[0], true, false, 0, 50);
                check("music_query".equals(d.kind) && c[1].equals(d.text), c[0] + " -> " + d.text);
            }
        } else if (name.equals("route_boundaries")) {
            for (String s : new String[]{"播放音乐", "随机放首歌", "用Navi搜晴天"}) {
                check("ignore".equals(r.route(s, false, false, 0, 50).kind), "wake gate " + s);
                check("music_query".equals(r.route("小白" + s, false, false, 0, 50).kind), "wake payload " + s);
            }
            for (String s : new String[]{"不要播放音乐", "别放随机歌曲"})
                check("stop".equals(r.route(s, true, false, 0, 50).kind), "negation " + s);
            for (String s : new String[]{"Navi是什么", "随机是什么意思"}) {
                Decision ambient = r.route(s, true, false, 0, 50);
                check("reply".equals(ambient.kind), "ambient " + s + " -> " + ambient.kind + ":" + ambient.text);
            }
            // Owner decision (2026-12-03): a bare mention of 音乐 in navi-only mode is
            // allowed to fall through to random playback; no clarifying question.
            Decision ambientMusic = r.route("我看到播放音乐几个字", true, false, 0, 50);
            check("music_query".equals(ambientMusic.kind) && "navidrome:@random".equals(ambientMusic.text),
                    "ambient music -> " + ambientMusic.kind + ":" + ambientMusic.text);
            check("wake".equals(r.route("播放报纸小哥", true, false, 0, 50).kind), "misheard name");
        } else if (name.equals("route_stories")) {
            check("story".equals(r.route("讲小红帽", true, false, 0, 50).kind), "local story");
            check("online:儿童故事".equals(r.route("讲在线儿童故事", true, false, 0, 50).text), "online story preserved");
            check("bilibili:小红帽 儿童故事".equals(r.route("B站讲小红帽", true, false, 0, 50).text), "story source preserved");
            check("story".equals(r.adjacent("story", 1, false).kind), "story navigation");
        } else if (name.equals("route_legacy")) {
            r.setMusicTitles(new String[]{"两只老虎"}, new String[]{"music/tigers.mp3"});
            r.setNaviOnlyMusic(false);
            check("music".equals(r.route("播放两只老虎", true, false, 0, 50).kind), "opt out retains local");
            check("bilibili:晴天".equals(r.route("B站播放晴天", true, false, 0, 50).text), "opt out retains source");
        } else throw new AssertionError(name);
    }
    static void lifecycle(String name) throws Exception {
        Bundle play = startMusic();
        long old = play.getLong("generation");
        if (name.equals("exclusion")) {
            controller.naviTrack(old, "track-A"); // too late: query already completed, must be inert.
            check("navidrome:@random/track-A".equals(router().randomMusic(false, "track-A").text), "safe exclusion encoding");
            check(RANDOM.equals(router().randomMusic(false, "bad&id").text), "unsafe metadata rejected");
            setupNavi(); command("小白播放音乐"); connectMusic();
            JSONObject track = new JSONObject().put("title", "fixture")
                    .put("source", "navidrome").put("stream_url", "https://example.test/rest/stream.view?id=track-A&format=mp3");
            fakeMusic.callbacks.get(0).onResult(fakeMusic.ids.get(0), new JSONObject()
                    .put("version", 1).put("ok", true).put("track", track).toString());
            Handler.drain();
            play = latest(LocalProtocol.PLAY_STREAM); event(play, LocalProtocol.STARTED);
            event(play, LocalProtocol.COMPLETED);
            check("navidrome:@random/track-A".equals(fakeMusic.keywords.get(1)), "natural completion excludes played library id");
        } else if (name.equals("natural")) {
            long rev = controller.revision();
            event(play, LocalProtocol.COMPLETED);
            check(fakeMusic.requestsReceived() == 2 && RANDOM.equals(fakeMusic.keywords.get(1)), "one random continuation");
            check(state.generation() > old && controller.revision() > rev, "new output/input generation");
            check(!state.media() && !state.active(SystemClock.elapsedRealtime()), "pending continuation not playing/awake");
            check(controller.waitingForMusic(state.generation()), "continuation query owned");
            Bundle lastScene = null;
            for (Bundle sent : hardware.sent)
                if (sent.getInt("op") == LocalProtocol.SCENE) lastScene = sent;
            check(lastScene != null && lastScene.getInt("face") == 104
                    && "idle".equals(lastScene.getString("scene_mode")),
                    "old completion must not overwrite new scene: "
                            + (lastScene == null ? "none" : lastScene.getInt("face") + "/" + lastScene.getString("scene_mode")));
            event(play, LocalProtocol.COMPLETED); event(play, LocalProtocol.FAILED); event(play, LocalProtocol.STARTED);
            check(fakeMusic.requestsReceived() == 2 && !state.failed(), "duplicate/stale terminal inert");
            reply(0, "navidrome"); check(count(LocalProtocol.PLAY_STREAM) == 1, "stale query ignored");
            reply(1, "navidrome");
            Bundle next = latest(LocalProtocol.PLAY_STREAM);
            event(next, LocalProtocol.STARTED); event(next, LocalProtocol.COMPLETED);
            check(fakeMusic.requestsReceived() == 3 && RANDOM.equals(fakeMusic.keywords.get(2)), "second natural completion");
            check(count(LocalProtocol.SPEAK) == 0 && count(LocalProtocol.PLAY) == 0, "no TTS/local fallback on success");
        } else if (name.equals("pause_resume") || name.equals("paused_completion")) {
            command("暂停"); check(state.paused(), "pause accepted");
            check(fakeMusic.requestsReceived() == 1, "pause not next");
            if (name.equals("pause_resume")) {
                event(play, LocalProtocol.PAUSED); command("继续播放"); event(play, LocalProtocol.RESUMED);
                check(state.generation() == old, "resume owns same generation");
                event(play, LocalProtocol.COMPLETED);
                check(fakeMusic.requestsReceived() == 2, "resume restores natural continuation");
            } else {
                event(play, LocalProtocol.COMPLETED);
                check(fakeMusic.requestsReceived() == 1, "paused completion must not continue");
            }
        } else if (name.equals("volume")) {
            command("大声一点"); event(play, LocalProtocol.COMPLETED);
            check(fakeMusic.requestsReceived() == 2, "volume preserves continuation");
        } else if (name.equals("next") || name.equals("previous")) {
            command(name.equals("next") ? "下一首" : "上一首");
            check(fakeMusic.requestsReceived() == 2 && RANDOM.equals(fakeMusic.keywords.get(1)), "navigation stays Navi");
            event(play, LocalProtocol.COMPLETED);
            check(fakeMusic.requestsReceived() == 2 && count(LocalProtocol.PLAY) == 0, "stale completion/local playlist excluded");
        } else if (name.equals("control_completed")) {
            Bundle control = new Bundle(play); control.putInt("op", LocalProtocol.PAUSE);
            event(control, LocalProtocol.COMPLETED);
            check(state.media() && fakeMusic.requestsReceived() == 1, "control completion not media completion");
            event(play, LocalProtocol.COMPLETED);
            check(fakeMusic.requestsReceived() == 2, "natural completion still works");
        } else if (name.equals("stop") || name.equals("sleep") || name.equals("replace") || name.equals("alarm")) {
            if (name.equals("stop")) command("停止");
            if (name.equals("sleep")) command("小白晚安");
            if (name.equals("replace")) command("现在几点");
            if (name.equals("alarm")) check(controller.announce("闹钟", SystemClock.elapsedRealtime(), true), "alarm admitted");
            event(play, LocalProtocol.COMPLETED);
            check(fakeMusic.requestsReceived() == 1 && !state.media(), "superseded music must not continue");
            Bundle speech = name.equals("sleep") ? latest(LocalProtocol.PLAY) : name.equals("stop") ? null : latest(LocalProtocol.SPEAK);
            if (speech != null) { event(speech, LocalProtocol.STARTED); event(speech, LocalProtocol.COMPLETED); }
            check(fakeMusic.requestsReceived() == 1, "replacement completion must not revive music");
        } else if (name.equals("failure") || name.equals("rejected") || name.equals("stopped")) {
            event(play, name.equals("failure") ? LocalProtocol.FAILED : name.equals("rejected") ? LocalProtocol.REJECTED : LocalProtocol.STOPPED);
            event(play, LocalProtocol.COMPLETED);
            check(!state.hasOutput() && !state.media() && fakeMusic.requestsReceived() == 1, "non-natural terminal has no continuation");
        } else if (name.equals("disconnect")) {
            audio.connected = false; audio.listener.unavailable("fixture_disconnect"); Handler.drain();
            event(play, LocalProtocol.COMPLETED);
            check(fakeMusic.requestsReceived() == 1 && !state.hasOutput(), "audio loss clears session");
        } else if (name.equals("destroy")) {
            service.onDestroy(); event(play, LocalProtocol.COMPLETED);
            check(fakeMusic.requestsReceived() == 1 && !state.hasOutput(), "destroy clears session");
        } else if (name.equals("continuation_stop") || name.equals("continuation_timeout") || name.equals("continuation_empty")) {
            event(play, LocalProtocol.COMPLETED);
            check(fakeMusic.requestsReceived() == 2, "continuation pending");
            if (name.equals("continuation_stop")) {
                command("停止"); reply(1, "navidrome");
                check(count(LocalProtocol.PLAY_STREAM) == 1 && !state.hasOutput(), "stop cancels pending continuation");
            } else {
                if (name.equals("continuation_timeout")) Handler.advance(15001);
                else fakeMusic.replyNotFound(1, "Navi曲库没有歌曲");
                Bundle speech = latest(LocalProtocol.SPEAK);
                event(speech, LocalProtocol.STARTED); event(speech, LocalProtocol.COMPLETED);
                Handler.advance(20000);
                check(fakeMusic.requestsReceived() == 2 && !state.hasOutput(), "failed query must not retry after error speech");
            }
        } else throw new AssertionError(name);
    }
    static void other(String name) throws Exception {
        setupNavi();
        if (name.equals("service_default")) {
            ((LocalRouter)get("router")).setNaviOnlyMusic(false);
            service.onCreate();
            check(((LocalRouter)get("router")).naviOnlyMusic(), "production default enabled");
            service.onDestroy(); return;
        }
        boolean story = name.equals("online_story");
        command(story ? "小白用Navi讲白雪公主" : "小白播放音乐"); connectMusic();
        if (name.equals("wrong_source") || name.equals("missing_source")) {
            reply(0, name.equals("wrong_source") ? "spotify" : "");
            check(count(LocalProtocol.PLAY_STREAM) == 0, "wrong/missing provider must not play");
            Bundle speech = latest(LocalProtocol.SPEAK);
            event(speech, LocalProtocol.STARTED); event(speech, LocalProtocol.COMPLETED);
            check(fakeMusic.requestsReceived() == 1, "source failure no continuation"); return;
        }
        reply(0, "navidrome"); Bundle play = latest(LocalProtocol.PLAY_STREAM);
        if (name.equals("before_started")) {
            event(play, LocalProtocol.COMPLETED);
            check(fakeMusic.requestsReceived() == 1 && !state.media(), "completion before started ignored");
            Handler.advance(20001);
            check(state.failed() && fakeMusic.requestsReceived() == 1, "prepare deadline terminal");
        } else if (story) {
            event(play, LocalProtocol.STARTED); event(play, LocalProtocol.COMPLETED);
            check(fakeMusic.requestsReceived() == 1 && !state.media(), "Navi story not a music session");
            command("小白下一首");
            check(fakeMusic.requestsReceived() == 1, "story next must not become Navi music");
        } else throw new AssertionError(name);
    }
    public static void main(String[] args) throws Exception {
        String name = args[0];
        if (name.startsWith("route_")) routing(name);
        else if (name.equals("service_default") || name.equals("before_started") || name.equals("wrong_source")
                || name.equals("missing_source") || name.equals("online_story")) other(name);
        else lifecycle(name);
        System.out.println("PASS " + name);
    }
}
