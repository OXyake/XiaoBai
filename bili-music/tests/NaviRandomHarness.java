import android.content.Intent;
import com.xiaobai.bilimusic.*;
import com.xiaobai.module.IMusicModule;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Real source/router/Service, injected transport only: no external network or device. */
public final class NaviRandomHarness {
    private static final String BASE = "https://library.example.test/music";
    private static final String USER = "测试 +& user";
    private static final String PASSWORD = "fixture-only-password";
    private static String fixture;

    static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }

    static Map<String, String> params(String url) throws Exception {
        Map<String, String> result = new HashMap<String, String>();
        for (String pair : new URI(url).getRawQuery().split("&")) {
            String[] kv = pair.split("=", 2);
            String key = URLDecoder.decode(kv[0], "UTF-8");
            check(!result.containsKey(key), "duplicate query parameter: " + key);
            result.put(key, URLDecoder.decode(kv.length == 2 ? kv[1] : "", "UTF-8"));
        }
        return result;
    }

    static void auth(String url) throws Exception {
        Map<String, String> q = params(url);
        check(USER.equals(q.get("u")), "user encoding");
        check(q.get("s").matches("[a-zA-Z0-9]{8}"), "salt format");
        check(NavidromeMusicSource.md5Hex(PASSWORD + q.get("s")).equals(q.get("t")), "token");
        check("1.16.1".equals(q.get("v")) && "xiaobai".equals(q.get("c")), "protocol");
        check(!q.containsKey("p") && !url.contains(PASSWORD), "plaintext password leak");
    }

    static final class Transport implements BiliMusicClient.Transport {
        volatile String response = fixture;
        volatile boolean fail;
        final List<String> urls = new ArrayList<String>();
        public String get(String url, Map<String, String> headers) throws IOException {
            urls.add(url);
            check(headers == null || !headers.containsKey("Referer"), "Bili Referer leaked into Navi");
            if (fail) throw new IOException("private URL: " + url + " password=" + PASSWORD);
            return response;
        }
    }

    static MusicConfig config() {
        MusicConfig c = new MusicConfig();
        c.setNavidromeBaseUrl(BASE + "///");
        c.setNavidromeUser(USER);
        c.setNavidromePassword(PASSWORD);
        return c;
    }

    static NavidromeMusicSource source(MusicConfig c, Transport t) {
        return new NavidromeMusicSource(c, new BiliMusicClient(t));
    }

    static MusicSourceRouter router(IMusicSource navi, ServiceRoutingHarness.Source local,
                                    ServiceRoutingHarness.Source bili, BiliStreamProxy proxy) {
        return new MusicSourceRouter(new MusicConfig(), proxy, Arrays.asList(local, bili, navi));
    }

    static void testRequest() throws Exception {
        Transport t = new Transport();
        MusicConfig c = config();
        NavidromeMusicSource s = source(c, t);
        int[] limits = {Integer.MIN_VALUE, 0, 1, 2, 20, Integer.MAX_VALUE};
        for (int limit : limits) {
            int expected = Math.max(1, Math.min(limit, 20));
            List<BiliTrack> songs = s.random(limit);
            String url = t.urls.get(t.urls.size() - 1);
            check(url.startsWith(BASE + "/rest/getRandomSongs.view?"), "random endpoint");
            Map<String, String> q = params(url);
            check(Integer.toString(expected).equals(q.get("size")), "size clamp");
            check("json".equals(q.get("f")) && !q.containsKey("query"), "not a search");
            auth(url);
            check(songs.size() == Math.min(expected, 3), "response limit");
            check("服务端首选".equals(songs.get(0).title), "random must not rank titles");
        }
        int calls = t.urls.size();
        c.setNavidromePassword("");
        check(s.random(5).isEmpty() && t.urls.size() == calls, "missing credentials must not request");
        c.setNavidromePassword(PASSWORD);
        c.setNavidromeEnabled(false);
        check(s.random(5).isEmpty() && t.urls.size() == calls, "disabled source must not request");
    }

    static void original(BiliTrack song) throws Exception {
        Map<String, String> q = params(song.streamUrl);
        check("mp3".equals(q.get("format")), "device-compatible stream");
        check("192".equals(q.get("maxBitRate")), "compatibility bitrate");
        check(!q.containsKey("f"), "JSON response format must not leak to audio stream");
        check(song.streamUrl.equals(song.proxyUrl) && !song.needsProxy(), "direct original stream");
        check(song.backupUrl.isEmpty(), "no lossy fallback URL");
        check("MP3 192kbps（Navi兼容流）".equals(song.quality), "do not claim lossless for unknown/lossy files");
        auth(song.streamUrl);
    }

    static void testOriginal() throws Exception {
        Transport t = new Transport();
        NavidromeMusicSource s = source(config(), t);
        List<BiliTrack> random = s.random(5);
        for (BiliTrack song : random) original(song);
        BiliTrack first = random.get(0);
        check("song /一+&format=mp3#?".equals(params(first.streamUrl).get("id")), "song ID encoding");
        check("cover /一+&#?".equals(params(first.coverUrl).get("id")), "cover ID encoding");
        check(!params(first.coverUrl).containsKey("format"), "audio flags must not affect artwork");
        auth(first.coverUrl);
        check("mp3".equals(first.codecs) && first.bandwidth == 192000, "original MP3 metadata");
        check("mp3".equals(random.get(1).codecs) && random.get(1).bandwidth == 192000, "FLAC metadata");
        check("mp3".equals(random.get(2).codecs) && random.get(2).coverUrl.isEmpty(), "unknown is not FLAC");
        original(BiliTrack.fromJson(first.toJson()));
        // The very same constraints apply to named-song search, not just randomSongs.
        t.response = fixture.replace("randomSongs", "searchResult3");
        List<BiliTrack> search = s.search("random", 5);
        check("random".equals(search.get(0).title), "named search still ranks candidates");
        for (BiliTrack song : search) original(song);
        String url = t.urls.get(t.urls.size() - 1);
        check(url.startsWith(BASE + "/rest/search3.view?"), "named search endpoint");
        check("random".equals(params(url).get("query")), "literal title search");
        check(s.searchExact("不存在", 5).isEmpty(), "exact title rejection remains intact");
        JSONArray late = new JSONArray();
        for (int i = 0; i < 10; i++) late.put(new JSONObject().put("id", "unrelated-" + i).put("title", "unrelated"));
        late.put(new JSONObject().put("id", "correct").put("title", "痴情意外"));
        t.response = new JSONObject().put("status", "ok").put("searchResult3",
                new JSONObject().put("song", late)).toString();
        List<BiliTrack> exact = s.searchExact("痴情意外", 1);
        check(exact.size() == 1 && "correct".equals(params(exact.get(0).streamUrl).get("id")),
                "rank before truncating: late exact title must win");
    }

    static void testParsing() throws Exception {
        NavidromeMusicSource s = source(config(), new Transport());
        String[] invalid = {null, "", "broken", "[]", "{}",
            "{\"subsonic-response\":{\"status\":\"failed\",\"error\":{\"code\":40}}}",
            "{\"status\":\"ok\",\"randomSongs\":{}}",
            fixture.replace("randomSongs", "searchResult3")};
        for (String json : invalid) {
            check(s.parseRandomResponse(json, BASE, USER, PASSWORD, 5).isEmpty(), "invalid random response");
        }
        JSONObject response = new JSONObject(fixture).getJSONObject("subsonic-response");
        JSONObject item = response.getJSONObject("randomSongs").getJSONArray("song").getJSONObject(0);
        response.put("randomSongs", new JSONObject().put("song", item));
        check(s.parseRandomResponse(response.toString(), BASE, USER, PASSWORD, 1).size() == 1, "single object");
        JSONArray songs = new JSONArray().put(JSONObject.NULL).put("invalid")
                .put(new JSONObject()).put(new JSONObject().put("id", JSONObject.NULL))
                .put(new JSONObject().put("id", "   "))
                .put(new JSONObject().put("id", "directory").put("isDir", true))
                .put(new JSONObject().put("id", "video").put("isVideo", true));
        for (int i = 0; i < 25; i++) songs.put(new JSONObject().put("id", "song-" + i));
        response.put("randomSongs", new JSONObject().put("song", songs));
        check(s.parseRandomResponse(response.toString(), BASE, USER, PASSWORD, 99).size() == 20, "skip bad rows/cap");
        check(s.parseRandomResponse(response.toString(), BASE, USER, PASSWORD, 0).size() == 1, "minimum limit");
    }

    static void testRouting() throws Exception {
        Transport t = new Transport();
        MusicConfig c = config();
        ServiceRoutingHarness.Source local = new ServiceRoutingHarness.Source("local");
        ServiceRoutingHarness.Source bili = new ServiceRoutingHarness.Source("bilibili");
        BiliStreamProxy proxy = new BiliStreamProxy(0);
        proxy.start();
        try {
            MusicSourceRouter r = router(source(c, t), local, bili, proxy);
            String[] requests = {"navidrome:@random", "navi:random", " NaVi : 随机 ", "NAVIDROME: @RANDOM "};
            for (String request : requests) {
                int requestsBefore = t.urls.size();
                List<BiliTrack> songs = r.searchAndResolve(request, 2);
                check(t.urls.size() == requestsBefore + 1, "each random request must reach the server");
                check(songs.size() == 2 && "服务端首选".equals(songs.get(0).title), "explicit random routing");
                original(songs.get(0));
            }
            check(r.searchSource("Navi", "@random", 1).size() == 1, "Intent routing entry");
            for (String generic : new String[]{"播放音乐", "音乐", "放首歌", "来点音乐呀"}) {
                int n = t.urls.size();
                check(r.searchAndResolve(generic, 3).size() == 3, "panel generic must randomize: " + generic);
                check(t.urls.get(n).contains("/getRandomSongs.view?"), "generic used a title search: " + generic);
            }
            check(!r.searchAndResolve("播放虫儿飞", 3).isEmpty(), "title still resolves");
            String unique = "{\"status\":\"ok\",\"randomSongs\":{\"song\":["
                    + "{\"id\":\"played\",\"title\":\"old\"},"
                    + "{\"id\":\"next\",\"title\":\"new\"},"
                    + "{\"id\":\"next\",\"title\":\"duplicate\"}]}}";
            t.response = unique;
            List<BiliTrack> different = r.searchAndResolve("navidrome:@random/played", 5);
            check(different.size() == 1 && "next".equals(params(different.get(0).streamUrl).get("id")),
                    "exclude previous id and deduplicate");
            int beforeInvalid = t.urls.size();
            check(r.searchAndResolve("navi:@random/bad&id=x", 5).isEmpty()
                    && beforeInvalid == t.urls.size(), "invalid exclusion must not request");
            t.response = "{\"status\":\"ok\",\"randomSongs\":{\"song\":[{\"id\":\"played\"}]}}";
            check(r.searchAndResolve("navidrome:@random/played", 5).size() == 1,
                    "one-song library keeps playing instead of falling silent");
            t.response = fixture;
            check(r.randomSource("Navi", 1).size() == 1, "typed random API");
            check(bili.calls == 0, "random visited Bili");
            t.response = "{\"status\":\"ok\",\"randomSongs\":{\"song\":[]}}";
            int localBefore = local.calls;
            check(r.searchAndResolve("navi:@random", 5).isEmpty() && local.calls == localBefore,
                    "empty Navi random must not search another library");
            t.fail = true;
            PrintStream stderr = System.err;
            ByteArrayOutputStream captured = new ByteArrayOutputStream();
            try {
                System.setErr(new PrintStream(captured, true, "UTF-8"));
                check(r.searchAndResolve("navi:@random", 5).isEmpty() && local.calls == localBefore, "network failure remains pinned");
            } finally { System.setErr(stderr); }
            String log = captured.toString("UTF-8");
            check(!log.contains(PASSWORD) && !log.contains("https://") && !log.contains("&t="), "credential log leak");
            c.setNavidromePassword("");
            int calls = t.urls.size();
            check(r.searchAndResolve("navi:random", 5).isEmpty() && t.urls.size() == calls, "unconfigured source");
            check(r.randomSource("missing", 5).isEmpty(), "unknown random source");
            check(r.randomSource("online", 5).isEmpty(), "random must not use waterfall");
            check(r.searchAndResolve("bili:@random", 5).isEmpty(), "unsupported capability");
            check(r.searchAndResolve("navi:", 5).isEmpty(), "blank is not random");
            check(bili.calls == 0, "Bili disabled/stubbed");
            // Existing titles remain normal searches outside explicit Navi random requests.
            check(!r.searchAndResolve("随机", 5).isEmpty(), "waterfall still resolves titles");
            check(!r.searchSource("bili", "random", 5).isEmpty() && bili.calls == 1, "Bili title intercepted");
            check(!r.searchSource("bili", "随机", 5).isEmpty() && bili.calls == 2, "Bili Chinese title intercepted");
            t.fail = false;
            c.setNavidromePassword(PASSWORD);
            t.response = fixture.replace("randomSongs", "searchResult3");
            check(r.searchSource("navi", "随机的歌", 5).isEmpty(), "substring is not a random command");
            check(t.urls.get(t.urls.size() - 1).contains("/search3.view?"), "named query must use search3");
        } finally { proxy.stop(); }
    }

    static final class RandomStub implements IMusicSource, RandomMusicSource {
        List<BiliTrack> result;
        BiliTrack resolved;
        int limit;
        public String getSourceId() { return "navidrome"; }
        public String getSourceName() { return "fixture"; }
        public boolean isAvailable() { return true; }
        List<BiliTrack> searchResult = Collections.<BiliTrack>emptyList();
        public List<BiliTrack> search(String keyword, int limit) { return searchResult; }
        public List<BiliTrack> random(int limit) { this.limit = limit; return result; }
        public BiliTrack resolve(BiliTrack track) { return resolved; }
    }

    static void testProviderContract() throws Exception {
        // Production registration order is the user's preference: Navi first.
        MusicSourceRouter defaults = new MusicSourceRouter(new MusicConfig(), (BiliMusicExtractor) null, (BiliStreamProxy) null);
        String[] order = {"navidrome", "local", "bilibili", "netease", "qqmusic"};
        for (int i = 0; i < order.length; i++)
            check(order[i].equals(defaults.getSources().get(i).getSourceId()), "waterfall order " + i);
        RandomStub s = new RandomStub();
        MusicSourceRouter r = new MusicSourceRouter(new MusicConfig(), null, Arrays.<IMusicSource>asList(s));
        BiliTrack track = source(config(), new Transport()).random(1).get(0);
        s.result = Collections.unmodifiableList(Arrays.asList(track, track));
        s.resolved = track.withProxyUrl("stale");
        check(r.randomSource("navi", 0).size() == 1 && s.limit == 1, "clamp and immutable provider list");
        check(s.result.get(0) == track, "provider result mutated");
        original(r.randomSource("navi", 999).get(0));
        check(s.limit == 20, "upper limit");
        s.resolved = null;
        check(r.randomSource("navi", 1).isEmpty(), "null resolve");
        s.resolved = track.withStream(0, " ", "", "", "", "", 0);
        check(r.randomSource("navi", 1).isEmpty(), "empty stream");
        s.result = null;
        check(r.randomSource("navi", 1).isEmpty(), "null list");
        s.result = Collections.singletonList((BiliTrack) null);
        check(r.randomSource("navi", 1).isEmpty(), "null first track");
    }

    static void testService(boolean intent) throws Exception {
        Transport t = new Transport();
        ServiceRoutingHarness.Source local = new ServiceRoutingHarness.Source("local");
        ServiceRoutingHarness.Source bili = new ServiceRoutingHarness.Source("bilibili");
        BiliMusicService service = new BiliMusicService();
        final BiliMusicInteraction interaction = new BiliMusicInteraction();
        final CountDownLatch played = new CountDownLatch(1);
        interaction.addListener(new BiliMusicInteraction.Listener() {
            public void onInteraction(BiliMusicInteraction.InteractionScene scene) {
                if (scene.state == BiliMusicInteraction.STATE_PLAYING) played.countDown();
            }
        });
        try {
            ServiceRoutingHarness.set(service, "router", router(source(config(), t), local, bili, null));
            ServiceRoutingHarness.set(service, "interaction", interaction);
            if (intent) {
                service.onStartCommand(new Intent(BiliMusicContract.ACTION)
                        .putExtra(BiliMusicContract.KEY_OP, BiliMusicContract.OP_SEARCH_SOURCE)
                        .putExtra(BiliMusicContract.KEY_SOURCE, "Navi")
                        .putExtra(BiliMusicContract.KEY_KEYWORD, BiliMusicContract.RANDOM_KEYWORD), 0, 1);
                check(played.await(3, TimeUnit.SECONDS), "random Intent did not complete playback preparation");
            } else {
                IMusicModule binder = (IMusicModule) service.onBind(new Intent(BiliMusicContract.ACTION));
                check(binder.protocolVersion() == 1, "Binder ABI changed");
                ServiceRoutingHarness.Events e = new ServiceRoutingHarness.Events();
                check(binder.query("random-id", "navidrome:@random", 5, e), "Binder rejected random");
                JSONObject result = e.result();
                check(result.getBoolean("ok") && "random-id".equals(e.id), "Binder callback success/identity");
                JSONObject track = result.getJSONObject("track");
                original(BiliTrack.fromJson(track));
                check("navidrome".equals(track.getString("source")), "wrong Binder source");
                check(track.getString("playable_url").equals(track.getString("stream_url")), "Binder raw URL");
                check("服务端首选".equals(track.getString("title")), "Binder performed exact title matching");
                t.fail = true;
                e = new ServiceRoutingHarness.Events();
                check(binder.query("failed-id", "navi:随机", 5, e), "failure request admission");
                result = e.result();
                check(!result.getBoolean("ok") && !result.has("track") && local.calls == 0,
                        "Navi network failure must not substitute a track");
                check(!e.raw.contains(PASSWORD) && !e.raw.contains("&t="), "Binder credential leak");
            }
            check(bili.calls == 0, "Service random stayed off Bili");
            check(t.urls.get(0).contains("/getRandomSongs.view?"), "Service hit wrong endpoint");
        } finally { service.onDestroy(); }
    }

    public static void main(String[] args) throws Exception {
        fixture = new String(Files.readAllBytes(Paths.get(args[1])), Charset.forName("UTF-8"));
        String scenario = args[0];
        if ("request".equals(scenario)) testRequest();
        else if ("original".equals(scenario)) testOriginal();
        else if ("parsing".equals(scenario)) testParsing();
        else if ("routing".equals(scenario)) testRouting();
        else if ("provider_contract".equals(scenario)) testProviderContract();
        else if ("binder".equals(scenario)) testService(false);
        else if ("intent".equals(scenario)) testService(true);
        else throw new AssertionError(scenario);
        System.out.println("PASS " + scenario);
    }
}
