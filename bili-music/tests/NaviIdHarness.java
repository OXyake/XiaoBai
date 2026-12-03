package com.xiaobai.bilimusic;

import org.json.JSONObject;
import android.content.Intent;
import com.xiaobai.module.IMusicEvents;
import com.xiaobai.module.IMusicModule;

import java.io.IOException;
import java.io.File;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;

/** Exercises the production provider with an in-memory Subsonic transport, never a socket. */
public final class NaviIdHarness {
    private static final String BASE = "https://library.invalid/navi";
    private static final String USER = "fixture +& user";
    private static final String ID = "aZ0_9-original";
    private final MusicConfig config = new MusicConfig();
    private final Transport transport = new Transport();
    private final MusicSourceRouter router;

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message); // Never include URLs in failures.
    }

    private static final class Transport implements BiliMusicClient.Transport {
        final List<String> requests = new ArrayList<String>();
        String response;
        boolean fail;
        public String get(String url, Map<String, String> headers) throws IOException {
            check(headers == null || headers.isEmpty(), "unexpected headers");
            requests.add(url);
            if (fail) throw new IOException("private request: " + url);
            return response;
        }
    }

    private NaviIdHarness() {
        config.setNavidromeBaseUrl(BASE + "/");
        config.setNavidromeUser(USER);
        config.setNavidromePassword("fixture only");
        router = new MusicSourceRouter(config, new BiliMusicExtractor(new BiliMusicClient(transport)), null);
    }

    private static String reply(JSONObject song) throws Exception {
        return new JSONObject().put("subsonic-response", new JSONObject().put("status", "ok")
                .put("song", song)).toString();
    }

    private static Map<String, String> query(String url) throws Exception {
        Map<String, String> result = new HashMap<String, String>();
        for (String part : new URI(url).getRawQuery().split("&")) {
            String[] pair = part.split("=", 2);
            check(pair.length == 2, "malformed parameter");
            String key = URLDecoder.decode(pair[0], "UTF-8");
            check(!result.containsKey(key), "duplicate parameter");
            result.put(key, URLDecoder.decode(pair[1], "UTF-8"));
        }
        return result;
    }

    private void exact() throws Exception {
        transport.response = reply(new JSONObject().put("id", ID).put("title", "改过名的原曲"));
        List<BiliTrack> result = router.searchAndResolve("navidrome:@id/" + ID, 5);
        check(transport.requests.size() == 1 && transport.requests.get(0).startsWith(BASE + "/rest/getSong.view?"),
                "resume must issue one getSong lookup, not a title search");
        Map<String, String> lookup = query(transport.requests.get(0));
        check(ID.equals(lookup.get("id")) && "json".equals(lookup.get("f")), "wrong lookup id or format");
        check(result.size() == 1, "expected one playable track");
        BiliTrack track = result.get(0);
        check("改过名的原曲".equals(track.title) && "navidrome".equals(track.source), "track metadata");
        check(track.streamUrl.startsWith(BASE + "/rest/stream.view?") && track.streamUrl.equals(track.proxyUrl), "direct Navi stream");
        Map<String, String> stream = query(track.streamUrl);
        check(ID.equals(stream.get("id")) && "192".equals(stream.get("maxBitRate")) && "mp3".equals(stream.get("format")),
                "wrong stream identity or codec");
    }

    private void wrongRecording() throws Exception {
        String id = "1203";
        JSONObject sameTitle = new JSONObject().put("title", "同名曲目");
        for (Object returned : new Object[]{"1204", "1203 ", 1203, JSONObject.NULL, "1203&id=another"}) {
            transport.response = reply(sameTitle.put("id", returned));
            int before = transport.requests.size();
            check(router.searchAndResolve("navidrome:@id/" + id, 1).isEmpty(),
                    "a different or non-string id must never produce a playable track");
            check(transport.requests.size() == before + 1 && transport.requests.get(before).startsWith(BASE + "/rest/getSong.view?"),
                    "mismatch must not trigger a second lookup or search");
        }
        transport.response = reply(sameTitle.put("id", ID.toUpperCase(Locale.ROOT)));
        check(router.searchAndResolve("navidrome:@id/" + ID, 1).isEmpty(), "case-altered id accepted");
    }

    private void invalidBookmarks() throws Exception {
        String max = new String(new char[64]).replace('\0', 'Z');
        for (String bad : new String[]{"@id", "@id/", "@id/ leading", "@id/end ", "@id/end\n", "@id/ab\0",
                "@id/abc&id=x", "@id/%26id%3dx", "@id/a/b", "@id//host", "@id/..", "@id/a?u=x",
                "@id/id#1", "@id/汉字", "@id/a=b", "@id/https://other.invalid/", "@id/" + max + "Z"}) {
            int before = transport.requests.size();
            check(router.searchAndResolve("navidrome:" + bad, 1).isEmpty() && transport.requests.size() == before,
                    "unsafe bookmark reached the transport via Binder query path");
            check(router.searchSource("navidrome", bad, 1).isEmpty() && transport.requests.size() == before,
                    "unsafe bookmark reached the transport via source query path");
        }
        for (String ok : new String[]{"A", max}) {
            transport.response = reply(new JSONObject().put("id", ok));
            List<BiliTrack> result = router.searchAndResolve("navidrome:@id/" + ok, 1);
            check(result.size() == 1 && ok.equals(query(result.get(0).streamUrl).get("id")), "id length boundary");
        }
    }

    private void currentConfig(File folder) throws Exception {
        File privateFile = new File(folder, "private.json"), external = new File(folder, "external.json");
        JSONObject settings = new JSONObject().put("navidrome_base_url", BASE).put("navidrome_user", USER);
        Files.write(privateFile.toPath(), settings.put("navidrome_password", "initial fixture").toString().getBytes("UTF-8"));
        Files.write(external.toPath(), settings.put("navidrome_base_url", BASE + "/external").toString().getBytes("UTF-8"));
        MusicConfig fromDisk = MusicConfig.loadDefault(privateFile, external, privateFile);
        MusicSourceRouter fromPrivate = new MusicSourceRouter(fromDisk, new BiliMusicExtractor(new BiliMusicClient(transport)), null);
        transport.response = reply(new JSONObject().put("id", ID));
        Set<String> salts = new HashSet<String>();
        for (String pass : new String[]{"initial fixture", "rotated fixture", "rotated fixture"}) {
            String base = BASE + (pass.startsWith("rotated") ? "/new" : "");
            settings.put("navidrome_password", pass).put("navidrome_base_url", base);
            Files.write(privateFile.toPath(), settings.toString().getBytes("UTF-8"));
            int before = transport.requests.size();
            List<BiliTrack> tracks = fromPrivate.searchAndResolve("navidrome:@id/" + ID, 1);
            check(tracks.size() == 1 && transport.requests.size() == before + 1, "must refresh for every lookup");
            String request = transport.requests.get(before), stream = tracks.get(0).streamUrl;
            check(request.startsWith(base + "/rest/getSong.view?") && stream.startsWith(base + "/rest/stream.view?"),
                    "resume used stale or external config instead of current private endpoint");
            for (String url : Arrays.asList(request, stream)) {
                Map<String, String> q = query(url);
                Set<String> keys = new HashSet<String>(Arrays.asList("u", "s", "t", "v", "c", "id"));
                if (url.equals(request)) keys.add("f"); else { keys.add("format"); keys.add("maxBitRate"); }
                check(q.keySet().equals(keys) && USER.equals(q.get("u")) && ID.equals(q.get("id")), "unexpected auth parameters");
                String salt = q.get("s");
                check(salt.matches("[a-zA-Z0-9]{8}") && salts.add(salt), "reused salt");
                check(NavidromeMusicSource.md5Hex(pass + salt).equals(q.get("t")), "stale token after config rotation");
            }
        }
        int before = transport.requests.size();
        for (String invalid : new String[]{settings.put("navidrome_enabled", false).toString(), "{}", "{"}) {
            Files.write(privateFile.toPath(), invalid.getBytes("UTF-8"));
            check(fromPrivate.searchAndResolve("navidrome:@id/" + ID, 1).isEmpty(), "invalid or disabled private config");
        }
        Files.delete(privateFile.toPath());
        check(fromPrivate.searchAndResolve("navidrome:@id/" + ID, 1).isEmpty() && transport.requests.size() == before,
                "missing private config must not reuse stale credentials or fall back to external settings");
    }

    private void ordinaryQueries() throws Exception {
        JSONObject original = new JSONObject().put("id", ID).put("title", "原曲");
        JSONObject another = new JSONObject().put("id", "other").put("title", "另一首");
        JSONObject list = new JSONObject().put("song", new org.json.JSONArray().put(original).put(another));
        transport.response = new JSONObject().put("status", "ok").put("randomSongs", list).toString();
        check(router.searchAndResolve(" nAvI : @random ", 1).size() == 1, "lost explicit random route");
        List<BiliTrack> next = router.searchAndResolve("navidrome:@random/" + ID, 1);
        check(next.size() == 1 && "other".equals(query(next.get(0).streamUrl).get("id")), "random exclusion changed");
        transport.response = new JSONObject().put("status", "ok").put("searchResult3", list).toString();
        List<BiliTrack> named = router.searchAndResolve(" nAvI : 原曲 ", 5);
        check(named.size() == 1 && ID.equals(query(named.get(0).streamUrl).get("id")), "lost ordinary title selection");
        check(transport.requests.size() == 3 && transport.requests.get(0).contains("/getRandomSongs.view?") &&
                transport.requests.get(1).contains("/getRandomSongs.view?") && transport.requests.get(2).contains("/search3.view?"),
                "incorrect random/title endpoint");
    }

    private static JSONObject binderQuery(IMusicModule binder, final String keyword) throws Exception {
        final CountDownLatch done = new CountDownLatch(1);
        final String[] result = new String[1];
        check(binder.query("req", keyword, 1, new IMusicEvents.Stub() {
            public void onResult(String id, String json) {
                if ("req".equals(id)) result[0] = json;
                done.countDown();
            }
        }), "binder rejected job");
        check(done.await(3, TimeUnit.SECONDS) && result[0] != null, "binder returned no result");
        return new JSONObject(result[0]);
    }

    private void binder() throws Exception {
        BiliMusicService service = new BiliMusicService();
        PrintStream out = System.out, err = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        PrintStream capture = new PrintStream(captured, true, "UTF-8");
        try {
            System.setOut(capture);
            System.setErr(capture);
            java.lang.reflect.Field r = BiliMusicService.class.getDeclaredField("router");
            r.setAccessible(true); r.set(service, router);
            java.lang.reflect.Field i = BiliMusicService.class.getDeclaredField("interaction");
            i.setAccessible(true); i.set(service, new BiliMusicInteraction());
            IMusicModule binder = (IMusicModule) service.onBind(new Intent(BiliMusicContract.ACTION));
            String key = "navidrome:@id/" + ID;
            transport.response = reply(new JSONObject().put("id", ID));
            JSONObject success = binderQuery(binder, key);
            check(success.getBoolean("ok") && ID.equals(query(success.getJSONObject("track").getString("playable_url")).get("id")),
                    "binder must return exact playable recording");
            for (String invalid : new String[]{null, "broken", "{}", "{\"subsonic-response\":{\"status\":\"failed\"}}",
                    "{\"subsonic-response\":{\"status\":\"ok\",\"searchResult3\":{}}}",
                    reply(new JSONObject().put("id", ID).put("isDir", true)), reply(new JSONObject().put("id", ID).put("isVideo", true))}) {
                int before = transport.requests.size();
                transport.response = invalid;
                JSONObject failed = binderQuery(binder, key);
                check(!failed.getBoolean("ok") && !failed.has("track") && transport.requests.size() == before + 1,
                        "bad metadata must not play or search again");
            }
            transport.fail = true;
            JSONObject failure = binderQuery(binder, key);
            check(!failure.getBoolean("ok") && !failure.has("track") && !failure.toString().contains("&t="), "transport error exposed private URL");
            int before = transport.requests.size();
            failure = binderQuery(binder, key + "?t=fixture-secret");
            check(!failure.getBoolean("ok") && !failure.toString().contains("fixture-secret") && transport.requests.size() == before,
                    "invalid bookmark echoed private parameters");
        } finally {
            service.onDestroy(); System.setOut(out); System.setErr(err);
        }
        String log = captured.toString("UTF-8");
        check(!log.contains(BASE) && !log.contains("&t=") && !log.contains("fixture-secret"), "logged tokenized URL");
    }

    public static void main(String[] args) throws Exception {
        NaviIdHarness h = new NaviIdHarness();
        if ("exact".equals(args[0])) h.exact();
        else if ("wrong_recording".equals(args[0])) h.wrongRecording();
        else if ("invalid_bookmarks".equals(args[0])) h.invalidBookmarks();
        else if ("current_config".equals(args[0])) h.currentConfig(new File(args[1]));
        else if ("binder".equals(args[0])) h.binder();
        else if ("ordinary".equals(args[0])) h.ordinaryQueries();
        else throw new AssertionError("unknown scenario");
        System.out.println("PASS " + args[0]);
    }
}
