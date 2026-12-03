import com.xiaobai.bilimusic.*;
import com.xiaobai.module.LocalProtocol;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Host-side unit test harness for BiliMusic multi-source module.
 * Executes offline regression scenarios without network or device dependencies.
 * Covers Local cache, Bilibili, Navidrome OpenSubsonic, NetEase, QQ Music,
 * waterfall degradation cascade, credential security, and proxy routing policies.
 */
public final class BiliMusicTestHarness {
    private static void check(boolean condition, String message) {
        if (!condition) {
            System.err.println("FAIL: " + message);
            throw new AssertionError(message);
        }
    }

    private static String readFile(File file) throws IOException {
        FileInputStream in = new FileInputStream(file);
        try {
            byte[] b = new byte[(int) file.length()];
            int n = in.read(b);
            return new String(b, 0, n, Charset.forName("UTF-8"));
        } finally {
            in.close();
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("Usage: BiliMusicTestHarness <scenario> [fixtures_dir]");
            System.exit(1);
        }
        String scenario = args[0];
        File fixturesDir = args.length > 1 ? new File(args[1]) : new File("fixtures");

        if ("search_parsing".equals(scenario)) {
            testSearchParsing(fixturesDir);
        } else if ("dash_stream_extraction".equals(scenario)) {
            testDashStreamExtraction(fixturesDir);
        } else if ("audio_zone_resolution".equals(scenario)) {
            testAudioZoneResolution(fixturesDir);
        } else if ("anti_hotlinking_headers".equals(scenario)) {
            testAntiHotlinkingHeaders();
        } else if ("interaction_lifecycle".equals(scenario)) {
            testInteractionLifecycle();
        } else if ("stream_proxy_url".equals(scenario)) {
            testStreamProxyUrl();
        } else if ("error_degradation".equals(scenario)) {
            testErrorDegradation();
        } else if ("tls_verification".equals(scenario)) {
            testTlsVerification();
        } else if ("navidrome_parsing".equals(scenario)) {
            testNavidromeParsing(fixturesDir);
        } else if ("navidrome_auth_token".equals(scenario)) {
            testNavidromeAuthToken();
        } else if ("navidrome_candidate_ranking".equals(scenario)) {
            testNavidromeCandidateRanking(fixturesDir);
        } else if ("netease_parsing".equals(scenario)) {
            testNetEaseParsing(fixturesDir);
        } else if ("qqmusic_parsing".equals(scenario)) {
            testQQMusicParsing(fixturesDir);
        } else if ("local_source_cache".equals(scenario)) {
            testLocalSourceCache();
        } else if ("waterfall_priority_fallback".equals(scenario)) {
            testWaterfallPriorityFallback(fixturesDir);
        } else if ("credential_security".equals(scenario)) {
            testCredentialSecurity();
        } else if ("proxy_routing_policy".equals(scenario)) {
            testProxyRoutingPolicy();
        } else if ("all".equals(scenario)) {
            testSearchParsing(fixturesDir);
            testDashStreamExtraction(fixturesDir);
            testAudioZoneResolution(fixturesDir);
            testAntiHotlinkingHeaders();
            testInteractionLifecycle();
            testStreamProxyUrl();
            testErrorDegradation();
            testTlsVerification();
            testNavidromeParsing(fixturesDir);
            testNavidromeAuthToken();
            testNavidromeCandidateRanking(fixturesDir);
            testNetEaseParsing(fixturesDir);
            testQQMusicParsing(fixturesDir);
            testLocalSourceCache();
            testWaterfallPriorityFallback(fixturesDir);
            testCredentialSecurity();
            testProxyRoutingPolicy();
            System.out.println("PASS all_scenarios");
        } else {
            System.err.println("Unknown scenario: " + scenario);
            System.exit(2);
        }
        System.out.println("PASS " + scenario);
    }

    private static void testSearchParsing(File fixturesDir) throws Exception {
        File file = new File(fixturesDir, "search_response.json");
        String json = readFile(file);

        List<BiliTrack> tracks = BiliMusicExtractor.parseSearchResponse(json, 10);
        check(tracks != null, "Tracks list must not be null");
        check(tracks.size() == 2, "Expected 2 tracks, got: " + tracks.size());

        BiliTrack t0 = tracks.get(0);
        check("BV1r7411p7R4".equals(t0.bvid), "bvid mismatch: " + t0.bvid);
        check(t0.aid == 86670567L, "aid mismatch: " + t0.aid);
        check("zyl2012_音乐无限".equals(t0.artist), "artist mismatch: " + t0.artist);
        check(t0.duration == 242, "duration mismatch: " + t0.duration + " (expected 242 from 4:02)");
        check(t0.title.contains("青花瓷"), "title must contain 青花瓷: " + t0.title);
        check(!t0.title.contains("<em"), "title must not contain raw HTML: " + t0.title);
        check(t0.coverUrl.startsWith("https://i0.hdslb.com"), "cover URL should be normalized: " + t0.coverUrl);

        BiliTrack t1 = tracks.get(1);
        check("BV1cEunzPEum".equals(t1.bvid), "bvid 1 mismatch");
        check(t1.duration == 238, "duration 1 mismatch (expected 238 from 03:58): " + t1.duration);
    }

    private static void testDashStreamExtraction(File fixturesDir) throws Exception {
        File file = new File(fixturesDir, "playurl_response.json");
        String json = readFile(file);

        BiliTrack base = new BiliTrack("BV1r7411p7R4", 86670567L, 321818216L, 0,
                "青花瓷", "周杰伦", 242, "http://cover.jpg",
                "", "", "", "未知", "mp4a.40.2", 0);

        BiliTrack resolved = BiliMusicExtractor.parsePlayUrlResponse(json, base);
        check(resolved != null, "Resolved track must not be null");
        check(!resolved.streamUrl.isEmpty(), "Stream URL must be populated");
        // Decodable-first rule: on this 1 GHz board the heaviest DASH tier stalls
        // the renderer, so the lowest-bandwidth AAC (30216, 64k) must be chosen.
        check(resolved.streamUrl.contains("321818216_da-64k.m4a"),
                "Lowest-bandwidth AAC (64k) must be selected: " + resolved.streamUrl);
        check(resolved.bandwidth == 47652, "Bandwidth mismatch: " + resolved.bandwidth);
        check("64kbps (标准音质)".equals(resolved.quality), "Quality mismatch: " + resolved.quality);
        check(!resolved.backupUrl.isEmpty(), "Backup URL must be populated");
    }

    private static void testAudioZoneResolution(File fixturesDir) throws Exception {
        File file = new File(fixturesDir, "audio_url_response.json");
        String json = readFile(file);
        JSONObject root = new JSONObject(json);
        String infoJson = root.getJSONObject("info").toString();
        String urlJson = root.getJSONObject("url").toString();

        BiliTrack track = BiliMusicExtractor.parseAudioZoneResponse(infoJson, urlJson, 15664L);
        check(track != null, "Audio zone track must not be null");
        check(track.sid == 15664L, "sid mismatch: " + track.sid);
        check("稻香".equals(track.title), "title mismatch: " + track.title);
        check("周杰伦".equals(track.artist), "artist mismatch: " + track.artist);
        check(track.duration == 223, "duration mismatch: " + track.duration);
        check(track.streamUrl.contains("7bf6a3a3e94421ccc653f005457b1e8c-192k.m4a"),
                "stream URL mismatch: " + track.streamUrl);
        check(!track.backupUrl.isEmpty(), "backup URL should exist");
    }

    private static void testAntiHotlinkingHeaders() {
        Map<String, String> headers = BiliTrack.getAntiHotlinkingHeaders();
        check(headers.containsKey("User-Agent"), "Must contain User-Agent");
        check(headers.containsKey("Referer"), "Must contain Referer");
        check("https://www.bilibili.com".equals(headers.get("Referer")),
                "Referer must be https://www.bilibili.com");
        check(headers.get("User-Agent").contains("Mozilla/5.0"),
                "User-Agent must look like modern browser");
    }

    private static void testInteractionLifecycle() {
        BiliMusicInteraction interaction = new BiliMusicInteraction();

        // 1. Search Start: face 141 (THINK), motion hold
        BiliMusicInteraction.InteractionScene s1 = interaction.onSearchStart(1L, "青花瓷");
        check(s1.state == BiliMusicInteraction.STATE_SEARCHING, "State must be SEARCHING");
        check(s1.face == BiliMusicContract.FACE_THINK, "Face must be 141 THINK: " + s1.face);
        check(BiliMusicContract.MOTION_HOLD.equals(s1.motionCue), "Motion must be hold");
        check(!s1.visualizerActive, "Visualizer should be inactive while searching");
        check(LocalProtocol.face(s1.face), "Face must be approved by LocalProtocol");

        // 2. Playback Start (Happy track): face 104 (HAPPY), motion gentle_sway
        BiliTrack normalTrack = new BiliTrack("BV1", 1, 1, 0, "青花瓷 - 周杰伦", "周杰伦", 242, "", "", "", "", "", "", 0);
        BiliMusicInteraction.InteractionScene s2 = interaction.onPlaybackStart(1L, normalTrack);
        check(s2.state == BiliMusicInteraction.STATE_PLAYING, "State must be PLAYING");
        check(s2.face == BiliMusicContract.FACE_HAPPY, "Face must be 104 HAPPY: " + s2.face);
        check(BiliMusicContract.MOTION_GENTLE_SWAY.equals(s2.motionCue), "Motion must be gentle_sway: " + s2.motionCue);
        check(s2.visualizerActive, "Visualizer must be active during playback");
        check(LocalProtocol.face(s2.face), "Face must be approved by LocalProtocol");

        // 3. Playback Start (Playful track): face 137 (PLAYFUL)
        BiliTrack playfulTrack = new BiliTrack("BV2", 2, 2, 0, "搞笑鬼畜神曲 调皮大合唱", "UP", 180, "", "", "", "", "", "", 0);
        BiliMusicInteraction.InteractionScene sPlayful = interaction.onPlaybackStart(2L, playfulTrack);
        check(sPlayful.face == BiliMusicContract.FACE_PLAYFUL, "Face must be 137 PLAYFUL: " + sPlayful.face);
        check(LocalProtocol.face(sPlayful.face), "Face must be approved by LocalProtocol");

        // 4. Playing tick
        BiliMusicInteraction.InteractionScene sTick = interaction.onPlayingTick(2L, 45);
        check(sTick != null, "Tick scene should not be null");
        check(sTick.face == BiliMusicContract.FACE_PLAYFUL, "Should maintain playing face");
        check(sTick.visualizerActive, "Visualizer active");

        // 5. Pause
        BiliMusicInteraction.InteractionScene sPause = interaction.onPause(2L);
        check(sPause.face == BiliMusicContract.FACE_STANDBY, "Pause face must be 102 STANDBY: " + sPause.face);
        check(!sPause.visualizerActive, "Visualizer false on pause");

        // 6. Resume
        BiliMusicInteraction.InteractionScene sResume = interaction.onResume(2L);
        check(sResume.face == BiliMusicContract.FACE_PLAYFUL, "Resume face must restore 137: " + sResume.face);
        check(sResume.visualizerActive, "Visualizer restored on resume");

        // 7. Completion: face 101 (BLINK) / 102, turn_center
        BiliMusicInteraction.InteractionScene sDone = interaction.onPlaybackCompleted(2L);
        check(sDone.state == BiliMusicInteraction.STATE_COMPLETED, "State must be COMPLETED");
        check(sDone.face == BiliMusicContract.FACE_BLINK, "Face must be 101 BLINK on completion: " + sDone.face);
        check(BiliMusicContract.MOTION_TURN_CENTER.equals(sDone.turnAction),
                "Turn action must be turn_center: " + sDone.turnAction);
        check(!sDone.visualizerActive, "Visualizer off");
        check(LocalProtocol.face(sDone.face), "Face must be approved");

        // 8. Explicit Stop: face 102 (STANDBY), turn_center
        BiliMusicInteraction.InteractionScene sStop = interaction.onPlaybackStopped(3L);
        check(sStop.state == BiliMusicInteraction.STATE_STOPPED, "State must be STOPPED");
        check(sStop.face == BiliMusicContract.FACE_STANDBY, "Face must be 102 STANDBY on stop: " + sStop.face);
        check(BiliMusicContract.MOTION_TURN_CENTER.equals(sStop.turnAction), "Turn action must be turn_center");
        check(LocalProtocol.face(sStop.face), "Face must be approved");

        // 9. Error degradation: face 120 (PUZZLED), turn_center
        BiliMusicInteraction.InteractionScene sErr = interaction.onError(4L, 2, "network timeout");
        check(sErr.state == BiliMusicInteraction.STATE_ERROR, "State must be ERROR");
        check(sErr.face == BiliMusicContract.FACE_PUZZLED, "Face must be 120 PUZZLED on error: " + sErr.face);
        check(BiliMusicContract.MOTION_TURN_CENTER.equals(sErr.turnAction), "Turn action must be turn_center on error");
        check(LocalProtocol.face(sErr.face), "Face must be approved");
    }

    private static void testStreamProxyUrl() throws Exception {
        BiliStreamProxy proxy = new BiliStreamProxy(0);
        proxy.start();
        try {
            check(proxy.isRunning(), "Proxy must be running");
            check(proxy.getPort() > 0, "Proxy port must be allocated: " + proxy.getPort());
            String target = "https://upos-sz-mirrorcos.bilivideo.com/test.m4a?deadline=123";
            String proxyUrl = proxy.getProxyUrl(target);
            check(proxyUrl.startsWith("http://127.0.0.1:" + proxy.getPort() + "/stream?target="),
                    "Proxy URL must be format http://127.0.0.1:port/stream?target=...: " + proxyUrl);
        } finally {
            proxy.stop();
            check(!proxy.isRunning(), "Proxy must be stopped");
        }
    }

    private static void testErrorDegradation() {
        // Invalid/empty query
        check(BiliMusicExtractor.parseSearchResponse("", 5).isEmpty(), "Empty json should return empty list");
        check(BiliMusicExtractor.parseSearchResponse("{\"code\":-400}", 5).isEmpty(), "Error code should return empty list");
        check(BiliMusicExtractor.parseSearchResponse("{\"code\":0,\"data\":{\"result\":[]}}", 5).isEmpty(),
                "Empty results should return empty list");

        // Invalid duration strings
        check(BiliTrack.parseDuration(null) == 0, "Null duration should be 0");
        check(BiliTrack.parseDuration("abc") == 0, "Malformed duration should be 0");
        check(BiliTrack.parseDuration("12:34") == 754, "12:34 should be 754s");
        check(BiliTrack.parseDuration("1:02:03") == 3723, "1:02:03 should be 3723s");

        // HTML stripping
        check("Hello World".equals(BiliTrack.cleanHtml("Hello World")), "Plain text unaffected");
        check("周杰伦 青花瓷".equals(BiliTrack.cleanHtml("<em class=\"keyword\">周杰伦</em> <em class=\"keyword\">青花瓷</em>")),
                "em keyword stripped");
    }

    private static void testTlsVerification() throws Exception {
        check(BiliTls.socketFactory() != null, "SSLSocketFactory must not be null");
        check(BiliTls.trustManager() != null, "X509TrustManager must not be null");
        check(BiliTls.trustManager().getAcceptedIssuers().length > 0, "Must have accepted issuers");
    }

    // ==========================================
    // Multi-Source Integration Regression Tests
    // ==========================================

    private static void testNavidromeParsing(File fixturesDir) throws Exception {
        File file = new File(fixturesDir, "navidrome_search_response.json");
        String json = readFile(file);

        MusicConfig config = new MusicConfig();
        config.setNavidromeBaseUrl("http://192.168.124.245:4533");
        config.setNavidromeUser("yake");
        config.setNavidromePassword("secret123");

        NavidromeMusicSource source = new NavidromeMusicSource(config);
        List<BiliTrack> tracks = source.parseSearchResponse(json, config.getNavidromeBaseUrl(),
                config.getNavidromeUser(), config.getNavidromePassword(), 10);

        check(tracks != null, "Tracks list must not be null");
        check(tracks.size() == 2, "Expected 2 Navidrome tracks, got: " + tracks.size());

        BiliTrack t0 = tracks.get(0);
        check("晴天".equals(t0.title), "title mismatch: " + t0.title);
        check("周杰伦".equals(t0.artist), "artist mismatch: " + t0.artist);
        check(t0.duration == 269, "duration mismatch: " + t0.duration);
        check(BiliTrack.SOURCE_NAVIDROME.equals(t0.source), "source mismatch: " + t0.source);
        check(t0.streamUrl.contains("/rest/stream.view?id=navi-1001"), "streamUrl id missing: " + t0.streamUrl);
        check(t0.streamUrl.contains("u=yake"), "streamUrl user missing: " + t0.streamUrl);
        check(t0.streamUrl.contains("&t="), "streamUrl token missing: " + t0.streamUrl);
        check(t0.streamUrl.contains("&s="), "streamUrl salt missing: " + t0.streamUrl);
        check(t0.coverUrl.contains("/rest/getCoverArt.view?id=al-2001"), "coverUrl mismatch: " + t0.coverUrl);

        BiliTrack t1 = tracks.get(1);
        check("青花瓷".equals(t1.title), "t1 title mismatch");
        check(t1.duration == 240, "t1 duration mismatch");
        check(!t1.needsProxy(), "Navidrome tracks do not need proxying");
    }

    private static void testNavidromeAuthToken() {
        String salt = "c1o7d3";
        String password = "sesame";
        String token = NavidromeMusicSource.md5Hex(password + salt);
        // md5("sesamec1o7d3") = 3b154068feae22af9d1345398e864f6d
        check("3b154068feae22af9d1345398e864f6d".equalsIgnoreCase(token),
                "Subsonic MD5 token mismatch: " + token);

        String authParams = NavidromeMusicSource.buildAuthParams("yake", "sesame", salt);
        check(authParams.contains("u=yake"), "Auth params missing u=yake: " + authParams);
        check(authParams.contains("t=" + token), "Auth params missing token: " + authParams);
        check(authParams.contains("s=" + salt), "Auth params missing salt: " + authParams);
        check(authParams.contains("v=1.16.1"), "Auth params missing version 1.16.1: " + authParams);
        check(authParams.contains("c=xiaobai"), "Auth params missing client name xiaobai: " + authParams);
    }

    private static void testNavidromeCandidateRanking(File fixturesDir) throws Exception {
        // Fixture reproduces the reported mis-play: the Subsonic server returns the
        // Japanese 「しとど晴天大迷惑」 first, followed by 周杰伦's 「晴天」.
        final String json = readFile(new File(fixturesDir, "navidrome_search_mixed_response.json"));

        MusicConfig config = new MusicConfig();
        config.setNavidromeBaseUrl("http://192.168.124.245:4533");
        config.setNavidromeUser("yake");
        config.setNavidromePassword("secret123");

        // --- Integration: full search() path with mocked transport ---
        NavidromeMusicSource source = new NavidromeMusicSource(config, new BiliMusicClient(
                new BiliMusicClient.Transport() {
                    @Override
                    public String get(String url, Map<String, String> headers) {
                        check(url.startsWith("http://192.168.124.245:4533/rest/search3.view?query="),
                                "search URL mismatch: " + url);
                        return json;
                    }
                }));
        List<BiliTrack> ranked = source.search("晴天", 10);
        check(ranked.size() == 4, "Expected 4 candidates, got: " + ranked.size());
        check("晴天".equals(ranked.get(0).title),
                "Best candidate must be 晴天, got: " + ranked.get(0).title);
        check(ranked.get(0).streamUrl.contains("/rest/stream.view?id=navi-1001"),
                "Top candidate must carry the 晴天 stream URL: " + ranked.get(0).streamUrl);

        int japIndex = -1;
        for (int i = 0; i < ranked.size(); i++) {
            if ("しとど晴天大迷惑".equals(ranked.get(i).title)) japIndex = i;
        }
        check(japIndex > 0, "しとど晴天大迷惑 must NOT be ranked first for keyword 晴天");
        check("晴天 (Live)".equals(ranked.get(1).title),
                "Higher clean contains must rank second, got: " + ranked.get(1).title);

        // --- Score tier unit checks ---
        check(TrackMatcher.matchScore("晴天", "晴天") == 100, "exact title match must score 100");
        check(TrackMatcher.matchScore("晴天", "晴天 (Live)") == 75,
                "different longer title is a contains match, not the requested title");
        check(TrackMatcher.matchScore("晴天", "雨过晴天") == 75, "clean contains must score 75");
        check(TrackMatcher.matchScore("晴天", "しとど晴天大迷惑") == 60,
                "Japanese contains match must be script-penalized to 60");
        check(TrackMatcher.matchScore("晴天", "晴天 Story") == 75,
                "Latin suffix tag must not be penalized");
        check(TrackMatcher.matchScore("晴天", "Story 晴天") < 75,
                "Latin-anchored prefix must be penalized");
        check(TrackMatcher.isExactTitle("晴天", "晴天"), "exact title is accepted");
        check(TrackMatcher.isExactTitle("晴天", "晴天 (Live)"), "live tag is accepted");
        check(TrackMatcher.isExactTitle("晴天", "晴天 翻唱"), "cover tag is accepted");
        check(!TrackMatcher.isExactTitle("晴天", "一直是晴天"), "another song title must be rejected");
        check(!TrackMatcher.isExactTitle("晴天", "しとど晴天大迷惑"), "fuzzy title must be rejected");
        check(TrackMatcher.matchScore("晴天", "青花瓷") == 0, "no char overlap must score 0");
        check(TrackMatcher.matchScore("晴天大合唱", "晴天") == 70,
                "title prefix of longer keyword must score 70");
        check(TrackMatcher.matchScore("周杰伦 晴天", "晴天") == 100,
                "multi-token: exact title token must win");
        check(TrackMatcher.matchScore("周杰伦 晴天", "青花瓷") < 100,
                "multi-token: unrelated title must not outrank exact match");
        check(TrackMatcher.matchScore("晴天", "稻香") == 0, "no overlap must score 0");

        // --- Stability: equal scores keep server order ---
        List<BiliTrack> tie = new ArrayList<BiliTrack>();
        tie.add(new BiliTrack("", 0, 0, 0, "晴天", "周杰伦", 269, "",
                "http://192.168.124.245:4533/rest/stream.view?id=a", "",
                "http://192.168.124.245:4533/rest/stream.view?id=a",
                "无损/原音", "flac", 900000, BiliTrack.SOURCE_NAVIDROME));
        tie.add(new BiliTrack("", 0, 0, 0, "晴天", "其他歌手", 250, "",
                "http://192.168.124.245:4533/rest/stream.view?id=b", "",
                "http://192.168.124.245:4533/rest/stream.view?id=b",
                "无损/原音", "flac", 900000, BiliTrack.SOURCE_NAVIDROME));
        tie.add(new BiliTrack("", 0, 0, 0, "しとど晴天大迷惑", "メロディー", 210, "",
                "http://192.168.124.245:4533/rest/stream.view?id=c", "",
                "http://192.168.124.245:4533/rest/stream.view?id=c",
                "无损/原音", "flac", 900000, BiliTrack.SOURCE_NAVIDROME));

        List<BiliTrack> rankedTie = NavidromeMusicSource.rankCandidates("晴天", tie);
        check("周杰伦".equals(rankedTie.get(0).artist), "equal scores must keep original server order");
        check("其他歌手".equals(rankedTie.get(1).artist), "equal scores must keep original server order");
        check("メロディー".equals(rankedTie.get(2).artist), "penalized candidate must come last");

        // Empty keyword keeps original order
        List<BiliTrack> asIs = NavidromeMusicSource.rankCandidates("   ", tie);
        check("周杰伦".equals(asIs.get(0).artist), "blank keyword must preserve server order");

        // Immutable input lists must never be mutated
        List<BiliTrack> immutable = Collections.unmodifiableList(tie);
        List<BiliTrack> safe = NavidromeMusicSource.rankCandidates("晴天", immutable);
        check("周杰伦".equals(safe.get(0).artist), "unmodifiable input must be handled");
    }

    private static void testNetEaseParsing(File fixturesDir) throws Exception {
        File file = new File(fixturesDir, "netease_search_response.json");
        String json = readFile(file);

        List<BiliTrack> tracks = NetEaseMusicSource.parseSearchResponse(json, 10);
        check(tracks != null, "NetEase tracks must not be null");
        check(tracks.size() == 2, "Expected 2 NetEase tracks, got: " + tracks.size());

        BiliTrack t0 = tracks.get(0);
        check("青花瓷".equals(t0.title), "title mismatch: " + t0.title);
        check("刘芳".equals(t0.artist), "artist mismatch: " + t0.artist);
        check(t0.duration == 268, "duration sec mismatch (expected 268 from 268878ms): " + t0.duration);
        check(BiliTrack.SOURCE_NETEASE.equals(t0.source), "source mismatch: " + t0.source);
        check("http://music.163.com/song/media/outer/url?id=259138.mp3".equals(t0.streamUrl),
                "streamUrl mismatch: " + t0.streamUrl);
        check(t0.coverUrl.contains("cover_netease_25819.jpg"), "coverUrl mismatch: " + t0.coverUrl);
        check(!t0.needsProxy(), "NetEase tracks do not need proxying");

        BiliTrack t1 = tracks.get(1);
        check("晴天".equals(t1.title), "t1 title mismatch");
        check("周杰伦".equals(t1.artist), "t1 artist mismatch");
        check("http://music.163.com/song/media/outer/url?id=1819582.mp3".equals(t1.streamUrl), "t1 streamUrl mismatch");
    }

    private static void testQQMusicParsing(File fixturesDir) throws Exception {
        File file = new File(fixturesDir, "qqmusic_search_response.json");
        String json = readFile(file);

        List<BiliTrack> tracks = QQMusicSource.parseSearchResponse(json, 10);
        check(tracks != null, "QQMusic tracks must not be null");
        check(tracks.size() == 2, "Expected 2 QQMusic tracks, got: " + tracks.size());

        BiliTrack t0 = tracks.get(0);
        check("青花瓷".equals(t0.title), "title mismatch: " + t0.title);
        check("周杰伦".equals(t0.artist), "artist mismatch: " + t0.artist);
        check(t0.duration == 239, "duration mismatch: " + t0.duration);
        check(BiliTrack.SOURCE_QQ.equals(t0.source), "source mismatch: " + t0.source);
        check("http://ws.stream.qqmusic.qq.com/C400002qU5aY3Qu24y.m4a".equals(t0.streamUrl),
                "streamUrl mismatch: " + t0.streamUrl);
        check(t0.coverUrl.contains("002eFUFm2XYZ7z.jpg"), "coverUrl mismatch: " + t0.coverUrl);
        check(!t0.needsProxy(), "QQ Music tracks do not need proxying");

        // Verify JSONP wrapper stripping
        String jsonpWrapped = "callback(" + json + ");";
        List<BiliTrack> jsonpTracks = QQMusicSource.parseSearchResponse(jsonpWrapped, 10);
        check(jsonpTracks.size() == 2, "JSONP callback stripping failed");
        check("青花瓷".equals(jsonpTracks.get(0).title), "JSONP track title mismatch");
    }

    private static void testLocalSourceCache() throws Exception {
        File tempDir = new File(System.getProperty("java.io.tmpdir"), "xiaobai_music_test_" + System.currentTimeMillis());
        check(tempDir.mkdirs(), "Failed to create temp test directory");
        try {
            // Create dummy audio files
            File f1 = new File(tempDir, "周杰伦 - 晴天.mp3");
            File f2 = new File(tempDir, "青花瓷.flac");
            File f3 = new File(tempDir, "readme.txt");
            new FileOutputStream(f1).close();
            new FileOutputStream(f2).close();
            new FileOutputStream(f3).close();

            MusicConfig config = new MusicConfig();
            config.setLocalMusicDir(tempDir.getAbsolutePath());
            config.setLocalCacheDir(tempDir.getAbsolutePath());

            LocalMusicSource localSource = new LocalMusicSource(config);

            // Search "晴天"
            List<BiliTrack> r1 = localSource.search("晴天", 5);
            check(r1.size() == 1, "Expected 1 local track for 晴天, got: " + r1.size());
            BiliTrack t1 = r1.get(0);
            check("晴天".equals(t1.title), "Local title mismatch: " + t1.title);
            check("周杰伦".equals(t1.artist), "Local artist mismatch: " + t1.artist);
            check(BiliTrack.SOURCE_LOCAL.equals(t1.source), "Source must be local");
            check(t1.streamUrl.startsWith("file://"), "Stream URL must be file:// : " + t1.streamUrl);
            check(!t1.needsProxy(), "Local tracks do not need proxy");

            // Search "青花瓷"
            List<BiliTrack> r2 = localSource.search("青花瓷", 5);
            check(r2.size() == 1, "Expected 1 local track for 青花瓷, got: " + r2.size());
            check("青花瓷".equals(r2.get(0).title), "Local title mismatch: " + r2.get(0).title);

            // Search non-existent
            List<BiliTrack> rNone = localSource.search("不存在的歌曲xyz", 5);
            check(rNone.isEmpty(), "Non-existent track must return empty list");

            // Test memory cache hit
            localSource.putCache("缓存曲目", Collections.singletonList(t1));
            List<BiliTrack> cached = localSource.search("缓存曲目", 5);
            check(cached.size() == 1, "Memory cache hit failed");
            check("晴天".equals(cached.get(0).title), "Cached track mismatch");
        } finally {
            File[] files = tempDir.listFiles();
            if (files != null) {
                for (int i = 0; i < files.length; i++) {
                    files[i].delete();
                }
            }
            tempDir.delete();
        }
    }

    private static void testWaterfallPriorityFallback(File fixturesDir) throws Exception {
        final String naviJson = readFile(new File(fixturesDir, "navidrome_search_response.json"));
        final String neteaseJson = readFile(new File(fixturesDir, "netease_search_response.json"));
        final String qqJson = readFile(new File(fixturesDir, "qqmusic_search_response.json"));

        MusicConfig config = new MusicConfig();
        config.setNavidromeBaseUrl("http://192.168.124.245:4533");
        config.setNavidromeUser("yake");
        config.setNavidromePassword("dynamic_pwd");

        BiliStreamProxy proxy = new BiliStreamProxy(0);
        proxy.start();

        try {
            // Case 1: Priority 1 (Local hit)
            BiliTrack mockLocal = new BiliTrack("", 0, 0, 0, "晴天", "周杰伦", 260, "",
                    "file:///sdcard/Music/晴天.mp3", "", "file:///sdcard/Music/晴天.mp3",
                    "原音", "mp3", 0, BiliTrack.SOURCE_LOCAL);

            MockSource s1Local = new MockSource(BiliTrack.SOURCE_LOCAL, "本地曲目", true, mockLocal);
            MockSource s2Bili = new MockSource(BiliTrack.SOURCE_BILI, "哔哩哔哩", true, null);
            MockSource s3Navi = new MockSource(BiliTrack.SOURCE_NAVIDROME, "Navidrome", true, null);
            MockSource s4Netease = new MockSource(BiliTrack.SOURCE_NETEASE, "网易云", true, null);
            MockSource s5QQ = new MockSource(BiliTrack.SOURCE_QQ, "QQ音乐", true, null);

            List<IMusicSource> list1 = new ArrayList<IMusicSource>();
            list1.add(s1Local);
            list1.add(s2Bili);
            list1.add(s3Navi);
            list1.add(s4Netease);
            list1.add(s5QQ);

            MusicSourceRouter router1 = new MusicSourceRouter(config, proxy, list1);
            List<BiliTrack> res1 = router1.searchAndResolve("晴天", 5);
            check(!res1.isEmpty(), "Router 1 should find song");
            check(BiliTrack.SOURCE_LOCAL.equals(res1.get(0).source), "Priority 1 must be Local");
            check(res1.get(0).proxyUrl.startsWith("file://"), "Local stream must not be proxied");

            // Case 2: Local empty -> Priority 2 (Bili hit)
            BiliTrack mockBili = new BiliTrack("BV1r7411p7R4", 1, 1, 0, "青花瓷", "UP", 242, "",
                    "https://upos-sz-mirrorcos.bilivideo.com/audio.m4a", "", "",
                    "192kbps", "m4a", 192000, BiliTrack.SOURCE_BILI);
            MockSource s1Empty = new MockSource(BiliTrack.SOURCE_LOCAL, "本地曲目", true, null);
            MockSource s2BiliHit = new MockSource(BiliTrack.SOURCE_BILI, "哔哩哔哩", true, mockBili);

            List<IMusicSource> list2 = new ArrayList<IMusicSource>();
            list2.add(s1Empty);
            list2.add(s2BiliHit);
            list2.add(s3Navi);
            list2.add(s4Netease);
            list2.add(s5QQ);

            MusicSourceRouter router2 = new MusicSourceRouter(config, proxy, list2);
            List<BiliTrack> res2 = router2.searchAndResolve("青花瓷", 5);
            check(!res2.isEmpty(), "Router 2 should find song");
            check(BiliTrack.SOURCE_BILI.equals(res2.get(0).source), "Priority 2 must be Bilibili");
            check(res2.get(0).proxyUrl.startsWith("http://127.0.0.1:" + proxy.getPort()),
                    "Bilibili track MUST be routed through local stream proxy: " + res2.get(0).proxyUrl);

            // Case 3: Local & Bili fail -> Priority 3 (Navidrome hit)
            BiliTrack mockNavi = new BiliTrack("", 0, 0, 0, "晴天", "周杰伦", 269, "",
                    "http://192.168.124.245:4533/rest/stream.view?id=1001&u=yake", "",
                    "http://192.168.124.245:4533/rest/stream.view?id=1001&u=yake",
                    "无损", "flac", 920000, BiliTrack.SOURCE_NAVIDROME);
            MockSource s2BiliError = new MockSource(BiliTrack.SOURCE_BILI, "哔哩哔哩", true, null, true); // throws exception
            MockSource s3NaviHit = new MockSource(BiliTrack.SOURCE_NAVIDROME, "Navidrome", true, mockNavi);

            List<IMusicSource> list3 = new ArrayList<IMusicSource>();
            list3.add(s1Empty);
            list3.add(s2BiliError);
            list3.add(s3NaviHit);
            list3.add(s4Netease);
            list3.add(s5QQ);

            MusicSourceRouter router3 = new MusicSourceRouter(config, proxy, list3);
            List<BiliTrack> res3 = router3.searchAndResolve("晴天", 5);
            check(!res3.isEmpty(), "Router 3 should find song");
            check(BiliTrack.SOURCE_NAVIDROME.equals(res3.get(0).source), "Priority 3 must be Navidrome");
            check(!res3.get(0).proxyUrl.contains("127.0.0.1"), "Navidrome direct URL must not be proxied");

            // Case 4: Local, Bili & Navidrome fail -> Priority 4 (NetEase hit)
            BiliTrack mockNetEase = new BiliTrack("", 259138, 0, 0, "青花瓷", "刘芳", 268, "",
                    "http://music.163.com/song/media/outer/url?id=259138.mp3", "",
                    "http://music.163.com/song/media/outer/url?id=259138.mp3",
                    "标准", "mp3", 128000, BiliTrack.SOURCE_NETEASE);
            MockSource s3NaviEmpty = new MockSource(BiliTrack.SOURCE_NAVIDROME, "Navidrome", true, null);
            MockSource s4NeteaseHit = new MockSource(BiliTrack.SOURCE_NETEASE, "网易云", true, mockNetEase);

            List<IMusicSource> list4 = new ArrayList<IMusicSource>();
            list4.add(s1Empty);
            list4.add(s2BiliError);
            list4.add(s3NaviEmpty);
            list4.add(s4NeteaseHit);
            list4.add(s5QQ);

            MusicSourceRouter router4 = new MusicSourceRouter(config, proxy, list4);
            List<BiliTrack> res4 = router4.searchAndResolve("青花瓷", 5);
            check(!res4.isEmpty(), "Router 4 should find song");
            check(BiliTrack.SOURCE_NETEASE.equals(res4.get(0).source), "Priority 4 must be NetEase");
            check("http://music.163.com/song/media/outer/url?id=259138.mp3".equals(res4.get(0).proxyUrl),
                    "NetEase direct URL must pass through directly");

            // Case 5: 1-4 fail -> Priority 5 (QQ Music hit)
            BiliTrack mockQQ = new BiliTrack("", 410316, 0, 0, "青花瓷", "周杰伦", 239, "",
                    "http://ws.stream.qqmusic.qq.com/C400002qU5aY3Qu24y.m4a", "",
                    "http://ws.stream.qqmusic.qq.com/C400002qU5aY3Qu24y.m4a",
                    "标准", "m4a", 128000, BiliTrack.SOURCE_QQ);
            MockSource s4NeteaseEmpty = new MockSource(BiliTrack.SOURCE_NETEASE, "网易云", true, null);
            MockSource s5QQHit = new MockSource(BiliTrack.SOURCE_QQ, "QQ音乐", true, mockQQ);

            List<IMusicSource> list5 = new ArrayList<IMusicSource>();
            list5.add(s1Empty);
            list5.add(s2BiliError);
            list5.add(s3NaviEmpty);
            list5.add(s4NeteaseEmpty);
            list5.add(s5QQHit);

            MusicSourceRouter router5 = new MusicSourceRouter(config, proxy, list5);
            List<BiliTrack> res5 = router5.searchAndResolve("青花瓷", 5);
            check(!res5.isEmpty(), "Router 5 should find song");
            check(BiliTrack.SOURCE_QQ.equals(res5.get(0).source), "Priority 5 must be QQ Music");

            // Case 6: All fail -> graceful degradation with empty list
            MockSource s5QQError = new MockSource(BiliTrack.SOURCE_QQ, "QQ音乐", true, null, true);
            List<IMusicSource> list6 = new ArrayList<IMusicSource>();
            list6.add(s1Empty);
            list6.add(s2BiliError);
            list6.add(s3NaviEmpty);
            list6.add(s4NeteaseEmpty);
            list6.add(s5QQError);

            MusicSourceRouter router6 = new MusicSourceRouter(config, proxy, list6);
            List<BiliTrack> res6 = router6.searchAndResolve("未知曲目", 5);
            check(res6.isEmpty(), "When all sources fail, router must return empty list smoothly without crashing");
        } finally {
            proxy.stop();
        }
    }

    private static void testCredentialSecurity() throws Exception {
        // 1. Verify default MusicConfig has empty password (never hardcoded)
        MusicConfig defaultConfig = new MusicConfig();
        check(defaultConfig.getNavidromePassword().isEmpty(), "Default config must NOT have hardcoded password");
        check(!defaultConfig.isNavidromeReady(), "Navidrome must not be ready without password");
        check("http://192.168.124.245:4533".equals(defaultConfig.getNavidromeBaseUrl()), "Default baseUrl mismatch");
        check("yake".equals(defaultConfig.getNavidromeUser()), "Default user mismatch");

        // 2. Test dynamic loading from external JSON file
        File tempFile = File.createTempFile("music_config_test", ".json");
        try {
            String testJson = "{\n" +
                    "  \"navidrome\": {\n" +
                    "    \"base_url\": \"http://192.168.124.245:4533\",\n" +
                    "    \"user\": \"yake\",\n" +
                    "    \"password\": \"dynamic_loaded_password_abc\",\n" +
                    "    \"enabled\": true\n" +
                    "  },\n" +
                    "  \"local_music_dir\": \"/sdcard/CustomMusic\"\n" +
                    "}";
            FileOutputStream out = new FileOutputStream(tempFile);
            out.write(testJson.getBytes("UTF-8"));
            out.close();

            MusicConfig loaded = new MusicConfig();
            loaded.loadFromFile(tempFile);

            check("dynamic_loaded_password_abc".equals(loaded.getNavidromePassword()),
                    "Dynamically loaded password mismatch: " + loaded.getNavidromePassword());
            check(loaded.isNavidromeReady(), "Navidrome should now be ready");
            check("/sdcard/CustomMusic".equals(loaded.getLocalMusicDir()), "Custom local dir mismatch");

            // Verify password masking in JSON dump
            JSONObject masked = loaded.toJson(true);
            check("******".equals(masked.getJSONObject("navidrome").getString("password")),
                    "Password should be masked in public JSON dump");
        } finally {
            tempFile.delete();
        }
    }

    private static void testProxyRoutingPolicy() {
        // Bilibili track -> needsProxy = true
        BiliTrack biliTrack = new BiliTrack("BV1", 1, 1, 0, "BiliSong", "UP", 200, "",
                "https://upos-sz-mirrorcos.bilivideo.com/stream.m4a", "", "", "192k", "m4a", 192000,
                BiliTrack.SOURCE_BILI);
        check(biliTrack.needsProxy(), "Bilibili track MUST need proxy");

        // Navidrome track -> needsProxy = false
        BiliTrack naviTrack = new BiliTrack("", 0, 0, 0, "NaviSong", "Art", 200, "",
                "http://192.168.124.245:4533/rest/stream.view?id=123", "", "", "flac", "flac", 900000,
                BiliTrack.SOURCE_NAVIDROME);
        check(!naviTrack.needsProxy(), "Navidrome track must NOT need proxy");

        // NetEase track -> needsProxy = false
        BiliTrack neteaseTrack = new BiliTrack("", 123, 0, 0, "NeteaseSong", "Art", 200, "",
                "http://music.163.com/song/media/outer/url?id=123.mp3", "", "", "128k", "mp3", 128000,
                BiliTrack.SOURCE_NETEASE);
        check(!neteaseTrack.needsProxy(), "NetEase track must NOT need proxy");

        // QQ Music track -> needsProxy = false
        BiliTrack qqTrack = new BiliTrack("", 456, 0, 0, "QQSong", "Art", 200, "",
                "http://ws.stream.qqmusic.qq.com/C400123.m4a", "", "", "128k", "m4a", 128000,
                BiliTrack.SOURCE_QQ);
        check(!qqTrack.needsProxy(), "QQ Music track must NOT need proxy");

        // Local track -> needsProxy = false
        BiliTrack localTrack = new BiliTrack("", 0, 0, 0, "LocalSong", "Art", 200, "",
                "file:///sdcard/Music/test.mp3", "", "", "原音", "mp3", 0,
                BiliTrack.SOURCE_LOCAL);
        check(!localTrack.needsProxy(), "Local track must NOT need proxy");
    }

    private static final class MockSource implements IMusicSource {
        private final String sourceId;
        private final String sourceName;
        private final boolean available;
        private final BiliTrack trackToReturn;
        private final boolean throwException;

        MockSource(String sourceId, String sourceName, boolean available, BiliTrack trackToReturn) {
            this(sourceId, sourceName, available, trackToReturn, false);
        }

        MockSource(String sourceId, String sourceName, boolean available, BiliTrack trackToReturn, boolean throwException) {
            this.sourceId = sourceId;
            this.sourceName = sourceName;
            this.available = available;
            this.trackToReturn = trackToReturn;
            this.throwException = throwException;
        }

        @Override
        public String getSourceId() {
            return sourceId;
        }

        @Override
        public String getSourceName() {
            return sourceName;
        }

        @Override
        public boolean isAvailable() {
            return available;
        }

        @Override
        public List<BiliTrack> search(String keyword, int limit) throws Exception {
            if (throwException) {
                throw new IOException("Simulated network failure on source: " + sourceName);
            }
            if (trackToReturn != null) {
                List<BiliTrack> list = new ArrayList<BiliTrack>();
                list.add(trackToReturn);
                return list;
            }
            return Collections.emptyList();
        }

        @Override
        public BiliTrack resolve(BiliTrack track) throws Exception {
            if (throwException) {
                throw new IOException("Simulated resolve failure");
            }
            return track;
        }
    }
}
