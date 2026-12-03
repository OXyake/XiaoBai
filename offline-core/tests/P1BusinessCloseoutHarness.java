package com.xiaobai.core;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.*;
import com.xiaobai.module.*;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Deterministic host test harness for P1 Business Closeout:
 * 1. LocalRouter music_query routing
 * 2. MusicClient waterfall relay to BiliMusic & Player & Hardware
 * 3. QWeatherEngine hourly 2-hour contract alignment & speech synthesis
 */
public final class P1BusinessCloseoutHarness {
    static CoreService service;
    static CoreController controller;
    static CoreState state;
    static ModuleClient audio;
    static ModuleClient hardware;
    static final List<String> statuses = new ArrayList<String>();
    static final List<Intent> startedServices = new ArrayList<Intent>();
    static final FakeMusic fakeMusic = new FakeMusic();
    static final FakeWeather fakeWeather = new FakeWeather();

    static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }


    /** The most recent SCENE bundle; STOP/other op bundles may follow it. */
    static Bundle lastScene() {
        for (int i = hardware.sent.size() - 1; i >= 0; i--) {
            Bundle b = hardware.sent.get(i);
            if (b.getInt("op") == LocalProtocol.SCENE) return b;
        }
        return hardware.sent.get(hardware.sent.size() - 1);
    }

    /** The fixture clock is frozen; a young mood intentionally masks the neutral face. */
    static void elapse(long ms) throws Exception {
        Class<?> clock = Class.forName("android.os.SystemClock");
        Field time = clock.getField("time");
        time.setLong(null, time.getLong(null) + ms);
    }

    static Object get(String name) throws Exception {
        Field f = CoreService.class.getDeclaredField(name); f.setAccessible(true); return f.get(service);
    }

    static void set(String name, Object value) throws Exception {
        Field f = CoreService.class.getDeclaredField(name); f.setAccessible(true); f.set(service, value);
    }

    static Object nested(String name, Class<?>[] types, Object... args) throws Exception {
        Constructor<?> c = Class.forName("com.xiaobai.core.CoreService$" + name).getDeclaredConstructor(types);
        c.setAccessible(true); return c.newInstance(args);
    }

    static final class FakeMusic extends IMusicModule.Stub {
        final List<String> ids = new ArrayList<String>();
        final List<String> keywords = new ArrayList<String>();
        final List<IMusicEvents> callbacks = new ArrayList<IMusicEvents>();
        int cancels;
        int requestsReceived() { return ids.size(); }
        @Override public int protocolVersion() { return BiliMusicContract.VERSION; }
        @Override public boolean query(String id, String keyword, int limit, IMusicEvents cb) {
            ids.add(id); keywords.add(keyword); callbacks.add(cb); return true;
        }
        @Override public void cancel(String id) { cancels++; }
        void replySuccess(int n, String title, String streamUrl, String proxyUrl) throws Exception {
            JSONObject ok = new JSONObject();
            ok.put("version", BiliMusicContract.VERSION);
            ok.put("ok", true);
            ok.put("status", BiliMusicContract.STATUS_SUCCESS);
            JSONObject track = new JSONObject();
            track.put("title", title);
            track.put("stream_url", streamUrl);
            track.put("proxy_url", proxyUrl);
            track.put("playable_url", proxyUrl != null && !proxyUrl.isEmpty() ? proxyUrl : streamUrl);
            ok.put("track", track);
            callbacks.get(n).onResult(ids.get(n), ok.toString());
            Handler.drain();
        }
        void replyNotFound(int n, String msg) throws Exception {
            JSONObject err = new JSONObject();
            err.put("version", BiliMusicContract.VERSION);
            err.put("ok", false);
            err.put("status", BiliMusicContract.STATUS_NOT_FOUND);
            err.put("message", msg);
            callbacks.get(n).onResult(ids.get(n), err.toString());
            Handler.drain();
        }
    }

    static final class FakeWeather extends IWeatherModule.Stub {
        final List<String> ids = new ArrayList<String>();
        final List<IWeatherEvents> callbacks = new ArrayList<IWeatherEvents>();
        final List<JSONObject> requests = new ArrayList<JSONObject>();
        int cancels;
        @Override public int protocolVersion() { return WeatherContract.VERSION; }
        @Override public boolean query(String id, String json, IWeatherEvents cb) {
            try { requests.add(new JSONObject(json)); } catch (JSONException e) { throw new AssertionError(e); }
            ids.add(id); callbacks.add(cb); return true;
        }
        @Override public void cancel(String id) { cancels++; }
        void reply(int n, JSONObject value) throws Exception {
            callbacks.get(n).onResult(ids.get(n), value.toString());
            Handler.drain();
        }
    }

    static void setup() throws Exception {
        statuses.clear();
        startedServices.clear();
        fakeMusic.ids.clear();
        fakeMusic.keywords.clear();
        fakeMusic.callbacks.clear();
        fakeMusic.cancels = 0;
        fakeWeather.ids.clear();
        fakeWeather.callbacks.clear();
        fakeWeather.requests.clear();
        fakeWeather.cancels = 0;

        service = new CoreService();
        state = (CoreState)get("state");
        LocalRouter router = (LocalRouter)get("router");
        router.setWeatherModuleEnabled(true);
        router.setMusicTitles(new String[]{"小星星", "两只老虎"}, new String[]{"music/twinkle.mp3", "music/tigers.mp3"});
        controller = new CoreController(router, state, service);
        set("controller", controller);
        set("mic", new MicCapture(service));
        set("wakeLock", new PowerManager.WakeLock());

        ModuleClient.Listener audioListener = (ModuleClient.Listener)nested("AudioEvents", new Class<?>[]{CoreService.class, int.class}, service, 0);
        audio = new ModuleClient(service, new Handler(), audioListener);
        set("audio", audio);

        ModuleClient.Listener hwListener = (ModuleClient.Listener)nested("HardwareEvents", new Class<?>[]{CoreService.class}, service);
        hardware = new ModuleClient(service, new Handler(), hwListener);
        set("hardware", hardware);

        set("ready", true); set("audioReady", true); set("enabled", true);
        AssetStore store = new AssetStore(new File(service.getFilesDir(), "p1-content"));
        set("content", store);
        for (String path : new String[]{"prompts/voice_unavailable.mp3", "prompts/greet_1.mp3", "prompts/sleep_1.mp3", "daily/goodbye_0.mp3", "music/tigers.mp3"}) {
            File f = store.resolve(path); f.getParentFile().mkdirs();
            Files.write(f.toPath(), new byte[]{1,2,3,4});
        }
        service.observe(new CoreService.Observer() {
            @Override public void status(String s) { statuses.add(s); }
        });

        service.pm.matches.clear();
        // Weather service registration
        ServiceInfo weatherInfo = new ServiceInfo();
        weatherInfo.packageName = "com.xiaobai.weather";
        weatherInfo.name = "WeatherService";
        weatherInfo.permission = WeatherContract.PERMISSION;
        weatherInfo.metaData.putInt(WeatherContract.META_VERSION, WeatherContract.VERSION);
        ResolveInfo weatherMatch = new ResolveInfo();
        weatherMatch.serviceInfo = weatherInfo;
        service.pm.matches.add(weatherMatch);

        // Music service registration
        ServiceInfo musicInfo = new ServiceInfo();
        musicInfo.packageName = "com.xiaobai.bilimusic";
        musicInfo.name = "BiliMusicService";
        musicInfo.permission = BiliMusicContract.PERMISSION;
        musicInfo.metaData.putInt(BiliMusicContract.META_VERSION, BiliMusicContract.VERSION);
        ResolveInfo musicMatch = new ResolveInfo();
        musicMatch.serviceInfo = musicInfo;
        service.pm.matches.add(musicMatch);
    }

    static void say(String text) throws Exception {
        if (service.suppressMic()) Handler.advance(251);
        Object input = nested("DecodeTask", new Class<?>[]{CoreService.class, short[].class, long.class},
                service, new short[0], controller.revision());
        ((Runnable)nested("Decoded", new Class<?>[]{CoreService.class, input.getClass(), String.class, long.class},
                service, input, text, 5L)).run();
        Handler.drain();
    }

    static void connectWeather() throws Exception {
        if (service.connection != null) {
            service.connection.onServiceConnected(
                    new ComponentName("com.xiaobai.weather", "WeatherService"), fakeWeather);
            Handler.drain();
        }
    }

    static void connectMusic() throws Exception {
        if (service.connection != null) {
            service.connection.onServiceConnected(
                    new ComponentName("com.xiaobai.bilimusic", "BiliMusicService"), fakeMusic);
            Handler.drain();
        }
    }

    static boolean hasStatus(String prefix) {
        for (String s : statuses) if (s.startsWith(prefix)) return true;
        return false;
    }

    public static void main(String[] args) throws Exception {
        String testCase = args.length > 0 ? args[0] : "all";
        System.out.println("Running P1 Closeout test case: " + testCase);

        if ("motion_control".equals(testCase)) {
            setup();
            say("公子小哥向左看");
            // Head movement is physical feedback and must not wait for the audio STARTED
            // round-trip (CoreService.motion(): "Turn on the spoken command itself").
            int before = 0;
            for (Bundle command : hardware.sent) if ("turn_left".equals(command.getString("motion_cue"))) before++;
            check(before == 1, "Head turns on the spoken command itself, got " + before);
            Bundle play = audio.sent.get(audio.sent.size() - 1);
            check(play.getInt("op") == LocalProtocol.SPEAK, "Motion acknowledgement output registered");
            Bundle started = new Bundle(play); started.putInt("state", LocalProtocol.STARTED);
            audio.listener.event(started); Handler.drain();
            int count = 0;
            for (Bundle command : hardware.sent) if ("turn_left".equals(command.getString("motion_cue"))) count++;
            check(count == 1, "STARTED must not repeat the side motion, got " + count);
            audio.listener.event(started); Handler.drain();
            count = 0;
            for (Bundle command : hardware.sent) if ("turn_left".equals(command.getString("motion_cue"))) count++;
            check(count == 1, "Duplicate STARTED cannot repeat motion");
            service.physicalStop(); Handler.drain();
            check("hold".equals(lastScene().getString("motion_cue")), "Stop face is non-moving");
            for (Bundle command : hardware.sent) check(!"turn_center".equals(command.getString("motion_cue")), "Stop/standby never recenter");
            System.out.println("PASS " + testCase); return;
        }

        if ("story_source_relay".equals(testCase) || "all".equals(testCase)) {
            testStorySourceRelay();
        }
        if ("router_music_query".equals(testCase) || "all".equals(testCase)) {
            testRouterMusicQuery();
        }
        if ("music_relay_bili_proxy".equals(testCase) || "all".equals(testCase)) {
            testMusicRelayBiliProxy();
        }
        if ("music_relay_direct_stream".equals(testCase) || "all".equals(testCase)) {
            testMusicRelayDirectStream();
        }
        if ("music_relay_stop_lifecycle".equals(testCase) || "all".equals(testCase)) {
            testMusicRelayStopLifecycle();
        }
        if ("music_relay_completed_lifecycle".equals(testCase) || "all".equals(testCase)) {
            testMusicRelayCompletedLifecycle();
        }
        if ("music_relay_not_found".equals(testCase) || "all".equals(testCase)) {
            testMusicRelayNotFound();
        }
        if ("qweather_hourly_contract".equals(testCase) || "all".equals(testCase)) {
            testQWeatherHourlyContract();
        }
        if ("qweather_hourly_speech_formatting".equals(testCase) || "all".equals(testCase)) {
            testQWeatherHourlySpeechFormatting();
        }

        System.out.println("PASS " + testCase);
    }

    static void testStorySourceRelay() throws Exception {
        String[][] cases = {{"公子小哥讲个在线儿童故事", "online:儿童故事"},
                {"公子小哥用Navi搜晴天", "navidrome:晴天"},
                {"公子小哥B站播放晴天", "bilibili:晴天"},
                {"公子小哥网易云播放儿童故事", "netease:儿童故事"}};
        for (String[] c : cases) {
            setup(); say(c[0]); connectMusic();
            check(fakeMusic.requestsReceived() == 1, "Exactly one query per utterance");
            check(c[1].equals(fakeMusic.keywords.get(0)), "MusicClient lost selector/story context");
            fakeMusic.replySuccess(0, "测试故事", "https://example.test/story.mp3", "");
            Bundle play = audio.sent.get(audio.sent.size() - 1);
            check(play.getInt("op") == LocalProtocol.PLAY_STREAM, "Story/source result must reach owned player");
            check(!state.media(), "Resolution not playback success");
            Bundle started = new Bundle(play); started.putInt("state", LocalProtocol.STARTED);
            audio.listener.event(started); Handler.drain();
            check(state.media(), "Story/source STARTED prepares media");
        }
        setup(); say("公子小哥讲个在线儿童故事"); connectMusic();
        say("公子小哥停止");
        int commands = audio.sent.size();
        fakeMusic.replySuccess(0, "旧故事", "https://example.test/stale.mp3", "");
        check(audio.sent.size() == commands && !state.media(), "Stopped story callback must remain inert");
    }

    static void testRouterMusicQuery() {
        LocalRouter router = new LocalRouter();
        router.setMusicTitles(new String[]{"小星星"}, new String[]{"music/twinkle.mp3"});

        // 1. Specific songs not in local library must yield music_query with face 104
        Decision d1 = router.route("播放周杰伦晴天", true, false, 0, 50);
        check("music_query".equals(d1.kind), "Expected music_query, got: " + d1.kind);
        check("周杰伦晴天".equals(d1.text), "Expected 周杰伦晴天, got: " + d1.text);
        check(d1.face == 104, "Expected face 104, got: " + d1.face);

        Decision d2 = router.route("放一首孤勇者", true, false, 0, 50);
        check("music_query".equals(d2.kind), "Expected music_query, got: " + d2.kind);
        check("孤勇者".equals(d2.text), "Expected 孤勇者, got: " + d2.text);

        Decision d3 = router.route("我想听青花瓷", true, false, 0, 50);
        check("music_query".equals(d3.kind), "Expected music_query, got: " + d3.kind);
        check("青花瓷".equals(d3.text), "Expected 青花瓷, got: " + d3.text);

        // 2. Local song exact match must take precedence
        Decision dLocal = router.route("播放小星星", true, false, 0, 50);
        check("music".equals(dLocal.kind), "Local song must route to music: " + dLocal.kind);
        check("music/twinkle.mp3".equals(dLocal.localFile), "Local file mismatch: " + dLocal.localFile);

        // 3. Generic music request rotates local songs
        Decision dGen = router.route("播放音乐", true, false, 0, 50);
        check("music".equals(dGen.kind), "Generic music with songs must route to music: " + dGen.kind);

        // 4. Story command preserved
        Decision dStory = router.route("我想听个睡前故事", true, false, 0, 50);
        check("story_query".equals(dStory.kind) && dStory.text.startsWith("online:"),
                "Generic story must query the child-story library: " + dStory.kind + "/" + dStory.text);

        System.out.println("PASS testRouterMusicQuery");
    }

    static void testMusicRelayBiliProxy() throws Exception {
        setup();
        say("公子小哥播放周杰伦晴天");
        connectMusic();
        check(fakeMusic.requestsReceived() == 1, "Music query dispatched to module");
        check("周杰伦晴天".equals(fakeMusic.keywords.get(0)), "Keyword received: " + fakeMusic.keywords.get(0));

        // Reply with Bilibili proxy stream URL
        fakeMusic.replySuccess(0, "晴天 - 周杰伦", "https://xy123.bilivideo.com/audio.m4s", "http://127.0.0.1:18234/stream?url=https%3A%2F%2Fxy123.bilivideo.com");

        Bundle play = audio.sent.get(audio.sent.size() - 1);
        check(play.getInt("op") == LocalProtocol.PLAY_STREAM, "Owned stream operation");
        check(play.getLong("generation") == state.generation(), "Controller generation preserved");
        check("http://127.0.0.1:18234/stream?url=https%3A%2F%2Fxy123.bilivideo.com".equals(play.getString("url")), "Proxy URL sent through owned Binder");
        check(!state.media(), "Resolution alone must not claim playing");
        Bundle started = new Bundle(play); started.putInt("state", LocalProtocol.STARTED);
        audio.listener.event(started); Handler.drain();
        check(state.media(), "Actual player STARTED prepares media");
        check(hasStatus("独立模块开始在线音乐／故事播放"), "Actual started event surfaced");
        for (String status : statuses) check(!status.contains("http://"), "No credentials/URLs in status");

        // Verify hardware cue
        check(!hardware.sent.isEmpty(), "Hardware cue dispatched");
        Bundle hw = hardware.sent.get(hardware.sent.size() - 1);
        check(hw.getInt("face") == 104, "Face must be 104 (Happy)");
        check("hold".equals(hw.getString("motion_cue")), "Playback animation never requests a head gesture");

        System.out.println("PASS testMusicRelayBiliProxy");
    }

    static void testMusicRelayDirectStream() throws Exception {
        setup();
        say("公子小哥我想听孤勇者");
        connectMusic();
        check(fakeMusic.requestsReceived() == 1, "Music query dispatched");

        // Reply with Navidrome/NetEase direct URL (no proxy required)
        fakeMusic.replySuccess(0, "孤勇者 - 陈奕迅", "http://192.168.124.245:4533/rest/stream.view?id=42", "");

        Bundle play = audio.sent.get(audio.sent.size() - 1);
        check(play.getInt("op") == LocalProtocol.PLAY_STREAM, "Stream uses signed module");
        check("http://192.168.124.245:4533/rest/stream.view?id=42".equals(play.getString("url")), "Direct stream URL sent");
        Bundle started = new Bundle(play); started.putInt("state", LocalProtocol.STARTED);
        audio.listener.event(started); Handler.drain();
        say("暂停");
        boolean pausedSent = false;
        for (Bundle command : audio.sent) if (command.getInt("op") == LocalProtocol.PAUSE
                && command.getLong("generation") == play.getLong("generation")) pausedSent = true;
        check(pausedSent, "Online pause reaches same owner");
        Bundle pause = new Bundle(play); pause.putInt("state", LocalProtocol.PAUSED); audio.listener.event(pause);
        check("paused".equals(hardware.sent.get(hardware.sent.size()-1).getString("scene_mode")), "Paused display");
        say("继续播放");
        boolean resumedSent = false;
        for (Bundle command : audio.sent) if (command.getInt("op") == LocalProtocol.RESUME
                && command.getLong("generation") == play.getLong("generation")) resumedSent = true;
        check(resumedSent, "Online resume same generation");
        elapse(6000);
        Bundle done = new Bundle(play); done.putInt("state", LocalProtocol.COMPLETED); audio.listener.event(done);
        check(!state.media(), "Online completion clears media");
        check("idle".equals(hardware.sent.get(hardware.sent.size()-1).getString("scene_mode")), "Online completion restores idle, got " + hardware.sent.get(hardware.sent.size()-1).getString("scene_mode"));

        System.out.println("PASS testMusicRelayDirectStream");
    }

    static void testMusicRelayStopLifecycle() throws Exception {
        setup();
        say("公子小哥播放周杰伦晴天");
        connectMusic();
        fakeMusic.replySuccess(0, "晴天", "https://stream.mp3", "http://127.0.0.1:18234/stream");

        // User says stop
        say("公子小哥停止播放");

        Bundle stop = audio.sent.get(audio.sent.size()-1);
        check(stop.getInt("op") == LocalProtocol.STOP, "Owned player STOP must be dispatched");
        check(stop.getLong("generation") == state.generation(), "Stop uses controller generation");

        // Hardware receives STOP separately; standby presentation remains non-moving.
        boolean standby = false;
        for (Bundle command : hardware.sent) if (command.getInt("op") == LocalProtocol.SCENE
                && command.getInt("face") == 102 && "hold".equals(command.getString("motion_cue"))) standby = true;
        check(standby, "Face must be 102 (Standby) with hold");
        boolean motorStop = false;
        for (Bundle command : hardware.sent) if (command.getInt("op") == LocalProtocol.STOP) motorStop = true;
        check(motorStop, "Stop reaches the motion scheduler");

        System.out.println("PASS testMusicRelayStopLifecycle");
    }

    static void testMusicRelayCompletedLifecycle() throws Exception {
        setup();
        say("公子小哥播放两只老虎");
        Handler.drain();
        long token = state.generation();

        ModuleClient.Listener audioListener = (ModuleClient.Listener)nested("AudioEvents", new Class<?>[]{CoreService.class, int.class}, service, 0);

        Bundle startEv = new Bundle();
        startEv.putLong("generation", token);
        startEv.putInt("state", LocalProtocol.STARTED);
        audioListener.event(startEv);
        Handler.drain();
        Bundle hwStart = hardware.sent.get(hardware.sent.size() - 1);
        check(hwStart.getInt("face") == 104, "Started face 104");

        elapse(6000);
        Bundle compEv = new Bundle();
        compEv.putLong("generation", token);
        compEv.putInt("state", LocalProtocol.COMPLETED);
        audioListener.event(compEv);
        Handler.drain();

        Bundle hwDone = hardware.sent.get(hardware.sent.size() - 1);
        check(hwDone.getInt("face") == 102, "Completed face 102 (Standby), got " + hwDone.getInt("face"));
        check("turn_center".equals(hwDone.getString("motion_cue")), "Completed motion_cue turn_center, got " + hwDone.getString("motion_cue"));

        System.out.println("PASS testMusicRelayCompletedLifecycle");
    }

    static void testMusicRelayNotFound() throws Exception {
        setup();
        say("公子小哥播放一首根本不存在的歌啊啊啊");
        connectMusic();
        fakeMusic.replyNotFound(0, "未找到歌曲");

        check(hasStatus("点歌失败 generation="), "Failure status logged");
        // The puzzled face is repainted with "hold" right after the recenter cue, so the
        // cue must be looked up across the burst rather than on the newest bundle.
        boolean puzzled = false, recentered = false;
        for (Bundle command : hardware.sent) {
            if (command.getInt("op") != LocalProtocol.SCENE || command.getInt("face") != 120) continue;
            puzzled = true;
            if ("turn_center".equals(command.getString("motion_cue"))) recentered = true;
        }
        check(puzzled, "Face must be 120 (Puzzled)");
        check(recentered, "Motion cue must be turn_center");

        System.out.println("PASS testMusicRelayNotFound");
    }

    static void testQWeatherHourlyContract() throws Exception {
        setup();
        long now = System.currentTimeMillis();
        long hour1 = (now / 3600000L + 1) * 3600000L;
        long hour2 = hour1 + 3600000L;

        // Authentic QWeatherEngine output format:
        // kind="hourly", rows with at_ms, temp_c, weather_code (100-999), description, precipitation_probability
        JSONObject qweatherResult = new JSONObject();
        qweatherResult.put("version", WeatherContract.VERSION);
        qweatherResult.put("ok", true);
        qweatherResult.put("provider", "QWeather");
        qweatherResult.put("kind", "hourly");
        qweatherResult.put("fetched_at_ms", now);
        qweatherResult.put("source", "network");
        qweatherResult.put("stale", false);

        JSONObject loc = new JSONObject();
        loc.put("city", "上海");
        loc.put("timezone", "Asia/Shanghai");
        qweatherResult.put("location", loc);

        JSONArray hours = new JSONArray();
        JSONObject h1 = new JSONObject();
        h1.put("at_ms", hour1);
        h1.put("temp_c", 18.5);
        h1.put("weather_code", 101); // QWeather code: 多云
        h1.put("description", "多云");
        h1.put("precipitation_probability", 10.0);
        hours.put(h1);

        JSONObject h2 = new JSONObject();
        h2.put("at_ms", hour2);
        h2.put("temp_c", 17.2);
        h2.put("weather_code", 305); // QWeather code: 小雨
        h2.put("description", "小雨");
        h2.put("precipitation_probability", 65.0);
        hours.put(h2);

        qweatherResult.put("hours", hours);
        qweatherResult.put("speech", "上海的逐小时天气预报：接下来两小时多云转小雨。");
        qweatherResult.put("face", 122);

        say("上海未来两小时天气预报");
        connectWeather();
        check(fakeWeather.requests.size() == 1, "Weather query sent");
        JSONObject req = fakeWeather.requests.get(0);
        check("hourly".equals(req.optString("forecast_type", req.optString("kind", ""))), "Hourly requested");

        fakeWeather.reply(0, qweatherResult);

        check(hasStatus("天气结果 source=network forecast_type=hourly times=" + hour1 + "," + hour2),
                "QWeather hourly result successfully accepted and logged");

        System.out.println("PASS testQWeatherHourlyContract");
    }

    static void testQWeatherHourlySpeechFormatting() throws Exception {
        setup();
        long now = System.currentTimeMillis();
        long hour1 = (now / 3600000L + 1) * 3600000L;
        long hour2 = hour1 + 3600000L;

        // QWeatherEngine response without pre-baked speech -> CoreService must format it
        JSONObject qweatherRaw = new JSONObject();
        qweatherRaw.put("version", WeatherContract.VERSION);
        qweatherRaw.put("ok", true);
        qweatherRaw.put("provider", "QWeather");
        qweatherRaw.put("kind", "hourly");
        qweatherRaw.put("fetched_at_ms", now);
        qweatherRaw.put("source", "network");
        qweatherRaw.put("stale", false);
        qweatherRaw.put("speech", ""); // Empty speech

        JSONObject loc = new JSONObject();
        loc.put("city", "北京");
        loc.put("timezone", "Asia/Shanghai");
        qweatherRaw.put("location", loc);

        JSONArray hours = new JSONArray();
        JSONObject h1 = new JSONObject();
        h1.put("at_ms", hour1);
        h1.put("temp_c", 12.0);
        h1.put("weather_code", 100);
        h1.put("description", "晴");
        h1.put("precipitation_probability", JSONObject.NULL);
        hours.put(h1);

        JSONObject h2 = new JSONObject();
        h2.put("at_ms", hour2);
        h2.put("temp_c", 11.0);
        h2.put("weather_code", 101);
        h2.put("description", "多云");
        h2.put("precipitation_probability", 20.0);
        hours.put(h2);

        qweatherRaw.put("hours", hours);
        qweatherRaw.put("face", 104);

        say("北京未来两小时天气");
        connectWeather();
        fakeWeather.reply(0, qweatherRaw);

        // CoreService should synthesize formatted hourly speech
        check(!audio.sent.isEmpty(), "Audio speech synthesized");
        Bundle lastSpeak = null;
        for (Bundle b : audio.sent) {
            if (b.getInt("op") == LocalProtocol.SPEAK) lastSpeak = b;
        }
        check(lastSpeak != null, "SPEAK command sent to audio service");
        String text = lastSpeak.getString("text");
        check(text.contains("北京的逐小时天气预报"), "Generated speech contains city prefix: " + text);
        check(text.contains("晴") && text.contains("12度"), "Generated speech contains hour 1 data: " + text);
        check(text.contains("多云") && text.contains("11度"), "Generated speech contains hour 2 data: " + text);

        System.out.println("PASS testQWeatherHourlySpeechFormatting");
    }
}
