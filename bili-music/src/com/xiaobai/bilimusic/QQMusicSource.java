package com.xiaobai.bilimusic;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Priority 5: QQ Music unauthenticated public search and stream source.
 * Search endpoint: https://c.y.qq.com/soso/fcgi-bin/client_search_cp
 * Direct stream format: http://ws.stream.qqmusic.qq.com/C400{songmid}.m4a
 * Fully compatible with Android 4.4 (API 19) and Java 7.
 */
public final class QQMusicSource implements IMusicSource {
    private static final String SEARCH_ENDPOINT = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp?p=1&format=json&w=";
    private static final String STREAM_BASE = "http://ws.stream.qqmusic.qq.com/C400";
    private static final String COVER_BASE = "https://y.gtimg.cn/music/photo_new/T002R300x300M000";
    private static final String REFERER = "https://y.qq.com";

    private final MusicConfig config;
    private final BiliMusicClient client;

    public QQMusicSource(MusicConfig config) {
        this(config, new BiliMusicClient());
    }

    public QQMusicSource(MusicConfig config, BiliMusicClient client) {
        this.config = config != null ? config : new MusicConfig();
        this.client = client != null ? client : new BiliMusicClient();
    }

    @Override
    public String getSourceId() {
        return BiliTrack.SOURCE_QQ;
    }

    @Override
    public String getSourceName() {
        return "QQ音乐";
    }

    @Override
    public boolean isAvailable() {
        return config.isQqMusicEnabled();
    }

    public BiliMusicClient getClient() {
        return client;
    }

    private static Map<String, String> buildHeaders() {
        Map<String, String> headers = new HashMap<String, String>();
        headers.put("User-Agent", BiliMusicContract.USER_AGENT);
        headers.put("Referer", REFERER);
        headers.put("Accept", "*/*");
        return headers;
    }

    @Override
    public List<BiliTrack> search(String keyword, int limit) throws IOException {
        if (!isAvailable() || keyword == null || keyword.trim().isEmpty()) {
            return Collections.emptyList();
        }
        int clampedLimit = Math.max(1, Math.min(limit, 20));
        String encoded = URLEncoder.encode(keyword.trim(), "UTF-8");
        String url = SEARCH_ENDPOINT + encoded + "&n=" + clampedLimit;

        String response = client.getRaw(url, buildHeaders());
        return parseSearchResponse(response, clampedLimit);
    }

    /**
     * Parses QQ Music search API response (handles pure JSON and JSONP callbacks).
     */
    public static List<BiliTrack> parseSearchResponse(String rawResponse, int limit) {
        List<BiliTrack> tracks = new ArrayList<BiliTrack>();
        if (rawResponse == null || rawResponse.trim().isEmpty()) {
            return tracks;
        }

        String jsonString = rawResponse.trim();
        if (jsonString.startsWith("callback(") || jsonString.startsWith("MusicJsonCallback(")) {
            int openParen = jsonString.indexOf('(');
            int closeParen = jsonString.lastIndexOf(')');
            if (openParen >= 0 && closeParen > openParen) {
                jsonString = jsonString.substring(openParen + 1, closeParen).trim();
            }
        }

        try {
            JSONObject root = new JSONObject(jsonString);
            if (root.optInt("code", -1) != 0) {
                return tracks;
            }
            JSONObject data = root.optJSONObject("data");
            if (data == null) return tracks;

            JSONObject songObj = data.optJSONObject("song");
            if (songObj == null) return tracks;

            JSONArray list = songObj.optJSONArray("list");
            if (list == null) return tracks;

            for (int i = 0; i < list.length() && tracks.size() < limit; i++) {
                JSONObject item = list.optJSONObject(i);
                if (item == null) continue;

                long songId = item.optLong("songid", 0);
                String songMid = item.optString("songmid", "");
                if (songMid.isEmpty()) continue;

                String title = BiliTrack.cleanHtml(item.optString("songname", ""));
                String artist = parseSingers(item.optJSONArray("singer"));
                long durationSec = item.optLong("interval", 0);

                String albumMid = item.optString("albummid", "");
                String coverUrl = !albumMid.isEmpty() ? (COVER_BASE + albumMid + ".jpg") : "";
                String streamUrl = STREAM_BASE + songMid + ".m4a";

                tracks.add(new BiliTrack(
                        "", songId, 0, 0,
                        title, artist, durationSec, coverUrl,
                        streamUrl, "", streamUrl,
                        "标准音质", "m4a", 128000,
                        BiliTrack.SOURCE_QQ
                ));
            }
        } catch (JSONException ignored) { }
        return tracks;
    }

    private static String parseSingers(JSONArray singers) {
        if (singers == null || singers.length() == 0) return "未知歌手";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < singers.length(); i++) {
            JSONObject s = singers.optJSONObject(i);
            if (s != null) {
                String name = s.optString("name", "");
                if (!name.isEmpty()) {
                    if (sb.length() > 0) sb.append('/');
                    sb.append(name);
                }
            }
        }
        return sb.length() > 0 ? sb.toString() : "未知歌手";
    }

    @Override
    public BiliTrack resolve(BiliTrack track) {
        return track;
    }
}
