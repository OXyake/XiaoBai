package com.xiaobai.core;

import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import com.xiaobai.module.LocalProtocol;
import com.xiaobai.module.ModuleClient;
import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.json.JSONObject;

/** Host-only display-file readback. Actual commands run through the production controller. */
public final class G08TitleHarness {
    static final String OLD = "虫儿飞（儿童合唱版）";
    static final Path DIR = Paths.get("xiaobai-now");
    final CoreService service = new CoreService();
    final CoreState state = (CoreState) field("state").get(service);
    final LocalRouter router = (LocalRouter) field("router").get(service);
    final CoreController controller = new CoreController(router, state, service);
    ModuleClient audio;

    G08TitleHarness() throws Exception {
        check(DIR.toString().equals(NowPlaying.DIR), "test must not touch a device path");
        field("controller").set(service, controller);
        router.setNaviOnlyMusic(true);
    }

    static Field field(String name) throws Exception {
        Field f = CoreService.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    static void check(boolean ok, String why) { if (!ok) throw new AssertionError(why); }

    static void legacyFile() throws Exception {
        // No writer state in this core process: only the vc61 file survives.
        byte[] bytes = new JSONObject().put("title", OLD).toString().getBytes(StandardCharsets.UTF_8);
        Files.write(DIR.resolve("title.json"), bytes);
        expectTitle(OLD);
    }

    static void expectTitle(String expected) throws Exception {
        String actual;
        try {
            byte[] bytes = Files.readAllBytes(DIR.resolve("title.json"));
            actual = new JSONObject(new String(bytes, StandardCharsets.UTF_8)).getString("title");
        } catch (NoSuchFileException absent) { actual = ""; }
        check(expected.equals(actual), "expected title '" + expected + "', found '" + actual + "'");
    }

    void command(String text) {
        controller.accept(text, controller.revision(), SystemClock.elapsedRealtime(), 0, 50);
    }

    ModuleClient.Listener audioEvents(int epoch) throws Exception {
        Constructor<?> c = Class.forName("com.xiaobai.core.CoreService$AudioEvents")
                .getDeclaredConstructor(CoreService.class, int.class);
        c.setAccessible(true);
        return (ModuleClient.Listener)c.newInstance(service, epoch);
    }

    void connectAudio() throws Exception {
        field("connectionEpoch").setInt(service, 1);
        audio = new ModuleClient(service, new Handler(), audioEvents(1));
        field("audio").set(service, audio);
        field("audioReady").setBoolean(service, true);
    }

    Bundle latest(int op) {
        for (int i = audio.sent.size() - 1; i >= 0; i--)
            if (audio.sent.get(i).getInt("op") == op) return new Bundle(audio.sent.get(i));
        throw new AssertionError("no audio operation " + op);
    }

    void event(Bundle output, int kind) {
        Bundle callback = new Bundle(output);
        callback.putInt("state", kind);
        audio.listener.event(callback);
    }

    long query(String name) {
        command("小白小白播放" + name);
        long token = state.generation();
        check(controller.waitingForMusic(token) && MusicClient.latest.generation == token,
                "no pending provider query: " + name);
        return token;
    }

    Bundle resolve(String title) throws Exception {
        long token = query(title);
        JSONObject track = new JSONObject().put("title", title).put("source", "navidrome")
                .put("stream_url", "https://example.test/fixture.mp3");
        MusicClient.latest.listener.result(token, new JSONObject().put("ok", true).put("track", track));
        Bundle play = latest(LocalProtocol.PLAY_STREAM);
        check(play.getLong("generation") == token, "stream not handed to player");
        expectTitle(title);
        return play;
    }

    void lookupMiss() throws Exception {
        connectAudio();
        long token = query("一首不存在的测试甲乙丙");
        // Seed the observed legacy file at callback time so this checks the miss itself,
        // independently of successful cleanup at query admission.
        legacyFile();
        MusicClient.latest.listener.result(token, new JSONObject().put("ok", false).put("message", "未找到歌曲"));
        Bundle speech = latest(LocalProtocol.SPEAK);
        check(speech.getLong("generation") == token && "未找到歌曲".equals(speech.getString("text")),
                "expected spoken miss, not a replacement song");
        expectTitle("");
        event(speech, LocalProtocol.STARTED);
        event(speech, LocalProtocol.COMPLETED);
        expectTitle("");
    }

    Bundle start(String name) throws Exception {
        Bundle play = resolve(name);
        event(play, LocalProtocol.STARTED);
        check(state.media(), "player STARTED was not accepted");
        return play;
    }

    void supersededByMiss() throws Exception {
        connectAudio();
        Bundle old = start(OLD);
        long missing = query("一首不存在的测试甲乙丙");
        check(missing != old.getLong("generation"), "replacement did not advance");
        expectTitle(""); // while resolving, not just after the spoken error completes
        MusicClient.latest.listener.result(missing, new JSONObject().put("ok", false).put("message", "未找到歌曲"));
        check(latest(LocalProtocol.SPEAK).getLong("generation") == missing, "missing song must be spoken");
        event(old, LocalProtocol.COMPLETED);
        expectTitle("");
    }

    void pauseResumeStop() throws Exception {
        connectAudio();
        Bundle play = start(OLD);
        command("小白小白暂停播放");
        Bundle pause = latest(LocalProtocol.PAUSE);
        event(pause, LocalProtocol.PAUSED);
        event(pause, LocalProtocol.COMPLETED); // control ack, not the song's completion
        check(state.paused() && state.media(), "not paused");
        expectTitle(OLD);
        command("小白小白继续播放");
        event(latest(LocalProtocol.RESUME), LocalProtocol.RESUMED);
        check(!state.paused() && state.generation() == play.getLong("generation"), "not warm resume");
        expectTitle(OLD);
        command("小白小白停止播放");
        expectTitle("");
        event(latest(LocalProtocol.STOP), LocalProtocol.STOPPED);
        event(play, LocalProtocol.COMPLETED);
        expectTitle("");
    }

    void lateCallbacks() throws Exception {
        connectAudio();
        Bundle old = start(OLD);
        long oldToken = old.getLong("generation");
        MusicClient.Listener provider = MusicClient.latest.listener;
        String next = "情已逝";
        Bundle replacement = start(next);
        long current = replacement.getLong("generation");
        check(current != oldToken, "missing replacement");
        for (int kind : new int[]{LocalProtocol.STARTED, LocalProtocol.FAILED, LocalProtocol.REJECTED,
                LocalProtocol.STOPPED, LocalProtocol.COMPLETED}) {
            event(old, kind);
            expectTitle(next);
        }
        // The STOP emitted when admitting the next command has the *new* generation.
        Bundle delayedStop = latest(LocalProtocol.STOP);
        check(delayedStop.getLong("generation") == current, "same-generation STOP fixture");
        event(delayedStop, LocalProtocol.STOPPED);
        Bundle previousSession = new Bundle(replacement);
        previousSession.putInt("state", LocalProtocol.STOPPED);
        audioEvents(0).event(previousSession);
        provider.failed(oldToken, "late_timeout");
        provider.result(oldToken, new JSONObject().put("ok", false));
        provider.failed(current, "duplicate_after_resolution");
        check(state.media() && state.generation() == current, "replacement no longer owns output");
        expectTitle(next);
    }

    void continuation() throws Exception {
        connectAudio();
        Bundle old = start(OLD);
        event(old, LocalProtocol.COMPLETED);
        long next = state.generation();
        check(controller.waitingForMusic(next) && next != old.getLong("generation"), "no automatic next query");
        expectTitle("");
    }

    void playbackFailure() throws Exception {
        connectAudio();
        Bundle pending = resolve(OLD);
        event(pending, LocalProtocol.FAILED); // title published, but prepare failed before STARTED
        check(!state.hasOutput() && state.failed(), "expected terminal preparation failure");
        expectTitle("");
    }

    void storyFallback() throws Exception {
        connectAudio();
        AssetStore store = new AssetStore(new File("content"));
        String path = "stories/story_guitusaipao.mp3";
        Path asset = store.resolve(path).toPath();
        Files.createDirectories(asset.getParent());
        Files.write(asset, new byte[]{1}); // file-descriptor handoff only; no audio decoding
        field("content").set(service, store);
        command("小白小白讲个故事");
        long token = state.generation();
        check(controller.waitingForMusic(token), "story lookup not pending");
        MusicClient.latest.listener.failed(token, "not_found");
        Bundle fallback = latest(LocalProtocol.PLAY);
        check(fallback.getLong("generation") != token && path.equals(fallback.getString("resume_key")),
                "failed lookup did not synchronously dispatch local story");
        expectTitle("龟兔赛跑");
        MusicClient.latest.listener.failed(token, "late_duplicate");
        expectTitle("龟兔赛跑");
    }

    void settingsHasScreen() throws Exception {
        connectAudio(); field("hardware").set(service, audio); audio.connected = true;
        java.lang.reflect.Method attention = CoreService.class.getDeclaredMethod("sendAttention", String.class, Integer.TYPE);
        java.lang.reflect.Method scene = CoreService.class.getDeclaredMethod("sendScene", Long.TYPE,Integer.TYPE,String.class);
        attention.setAccessible(true); scene.setAccessible(true);
        java.lang.reflect.Method gate = null;
        try { gate = CoreService.class.getDeclaredMethod("consoleVisible",Object.class,Boolean.TYPE); gate.setAccessible(true); }
        catch (NoSuchMethodException baseline) { }
        Object p = new Object(), next = new Object();
        if (gate != null) {gate.invoke(null,p,true);gate.invoke(null,next,true);gate.invoke(null,p,false);}
        int count=audio.sent.size();attention.invoke(service,"thinking",141);scene.invoke(service,5L,102,"hold");
        check(audio.sent.size()==count,"decorative SCENE stole settings ownership");
        scene.invoke(service,6L,104,"turn_left");check(audio.sent.size()==count+1,"lost explicit actuator request");
        if(gate!=null)gate.invoke(null,next,false);
        attention.invoke(service,"listening",136);scene.invoke(service,7L,102,"hold");
        check(audio.sent.size()==count+3,"normal display not restored after exit");
    }

    void orphanStop() throws Exception {
        legacyFile();
        check(!state.hasOutput(), "fresh service must have no media token");
        long before = state.generation();
        command("小白小白停止播放");
        check(state.generation() > before && !state.hasOutput(), "stop not dispatched");
        expectTitle("");
    }

    public static void main(String[] args) throws Exception {
        G08TitleHarness h = new G08TitleHarness();
        Files.createDirectories(DIR);
        Path progress = DIR.resolve("now.json");
        byte[] playerOwned = "{\"position_ms\":7288}".getBytes(StandardCharsets.UTF_8);
        Files.write(progress, playerOwned);
        if ("orphan_stop".equals(args[0])) h.orphanStop();
        else if ("lookup_miss".equals(args[0])) h.lookupMiss();
        else if ("superseded_by_miss".equals(args[0])) h.supersededByMiss();
        else if ("continuation".equals(args[0])) h.continuation();
        else if ("pause_resume_stop".equals(args[0])) h.pauseResumeStop();
        else if ("late_callbacks".equals(args[0])) h.lateCallbacks();
        else if ("playback_failure".equals(args[0])) h.playbackFailure();
        else if ("story_fallback".equals(args[0])) h.storyFallback();
        else if ("settings_has_screen".equals(args[0])) h.settingsHasScreen();
        else throw new AssertionError(args[0]);
        check(java.util.Arrays.equals(playerOwned, Files.readAllBytes(progress)), "core touched player progress");
    }
}
