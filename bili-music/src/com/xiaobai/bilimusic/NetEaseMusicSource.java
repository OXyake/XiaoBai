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
 * Priority 4: NetEase Cloud Music unauthenticated public search and stream source.
 * Search endpoint: https://music.163.com/api/search/get
 * Direct audio stream: http://music.163.com/song/media/outer/url?id={id}.mp3
 * Fully compatible with Android 4.4 (API 19) and Java 7.
 */
public final class NetEaseMusicSource implements IMusicSource {
    private static final String SEARCH_ENDPOINT = "https://music.163.com/api/search/get?type=1&s=";
    private static final String STREAM_BASE = "http://music.163.com/song/media/outer/url?id=";
    private static final String REFERER = "https://music.163.com/";

    private final MusicConfig config;
    private final BiliMusicClient client;

    public NetEaseMusicSource(MusicConfig config) {
        this(config, new BiliMusicClient());
    }

    public NetEaseMusicSource(MusicConfig config, BiliMusicClient client) {
        this.config = config != null ? config : new MusicConfig();
        this.client = client != null ? client : new BiliMusicClient();
    }

    @Override
    public String getSourceId() {
        return BiliTrack.SOURCE_NETEASE;
    }

    @Override
    public String getSourceName() {
        return "网易云音乐";
    }

    @Override
    public boolean isAvailable() {
        return config.isNeteaseEnabled();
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
        String url = SEARCH_ENDPOINT + encoded + "&limit=" + clampedLimit;

        String response = client.getRaw(url, buildHeaders());
        return parseSearchResponse(response, clampedLimit);
    }

    /**
     * Parses NetEase search API response.
     */
    public static List<BiliTrack> parseSearchResponse(String jsonString, int limit) {
        List<BiliTrack> tracks = new ArrayList<BiliTrack>();
        if (jsonString == null || jsonString.trim().isEmpty()) {
            return tracks;
        }
        try {
            JSONObject root = new JSONObject(jsonString);
            if (root.optInt("code", 0) != 200 && root.optInt("code", -1) != 0) {
                return tracks;
            }
            JSONObject result = root.optJSONObject("result");
            if (result == null) return tracks;

            JSONArray songs = result.optJSONArray("songs");
            if (songs == null) return tracks;

            for (int i = 0; i < songs.length() && tracks.size() < limit; i++) {
                JSONObject song = songs.optJSONObject(i);
                if (song == null) continue;

                long id = song.optLong("id", 0);
                if (id <= 0) continue;

                String title = BiliTrack.cleanHtml(song.optString("name", ""));
                String artist = parseArtists(song.optJSONArray("artists"));
                long durationMs = song.optLong("duration", 0);
                long durationSec = durationMs > 0 ? (durationMs / 1000) : 0;

                String coverUrl = "";
                JSONObject album = song.optJSONObject("album");
                if (album != null) {
                    coverUrl = album.optString("picUrl", "");
                }

                String streamUrl = STREAM_BASE + id + ".mp3";

                tracks.add(new BiliTrack(
                        "", id, 0, 0,
                        title, artist, durationSec, coverUrl,
                        streamUrl, "", streamUrl,
                        "标准音质", "mp3", 128000,
                        BiliTrack.SOURCE_NETEASE
                ));
            }
        } catch (JSONException ignored) { }
        return tracks;
    }

    private static String parseArtists(JSONArray artists) {
        if (artists == null || artists.length() == 0) return "未知歌手";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < artists.length(); i++) {
            JSONObject a = artists.optJSONObject(i);
            if (a != null) {
                String name = a.optString("name", "");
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
