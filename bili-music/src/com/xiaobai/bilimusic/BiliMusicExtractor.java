package com.xiaobai.bilimusic;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Core parser and extractor for Bilibili public APIs.
 * Resolves keyword search into candidate tracks, and extracts DASH / direct audio streams.
 * Fully compatible with Android 4.4 (API 19) and Java 7.
 */
public final class BiliMusicExtractor {
    private static final String SEARCH_API = "https://api.bilibili.com/x/web-interface/search/all/v2?keyword=";
    private static final String VIEW_API = "https://api.bilibili.com/x/web-interface/view?bvid=";
    private static final String PLAYURL_API = "https://api.bilibili.com/x/player/playurl?fnval=16&bvid=";
    private static final String AUDIO_INFO_API = "https://www.bilibili.com/audio/music-service-c/web/song/info?sid=";
    private static final String AUDIO_URL_API = "https://www.bilibili.com/audio/music-service-c/web/url?sid=";

    private final BiliMusicClient client;

    public BiliMusicExtractor() {
        this(new BiliMusicClient());
    }

    public BiliMusicExtractor(BiliMusicClient client) {
        if (client == null) throw new IllegalArgumentException("Client must not be null");
        this.client = client;
    }

    public BiliMusicClient getClient() {
        return client;
    }

    /**
     * Searches Bilibili for music videos matching the keyword.
     * Uses public unauthenticated search API.
     *
     * @param keyword User query, e.g. "青花瓷 周杰伦"
     * @param limit   Max items to return (clamped between 1 and 20)
     * @return List of BiliTrack objects
     */
    public List<BiliTrack> search(String keyword, int limit) throws IOException {
        if (keyword == null || keyword.trim().isEmpty()) {
            return Collections.emptyList();
        }
        int clampedLimit = Math.max(1, Math.min(limit, 20));
        String trimmed = keyword.trim();

        // If the query is directly a BV id, resolve it directly
        if (trimmed.startsWith("BV") && trimmed.length() == 12) {
            BiliTrack direct = resolveDirectBvid(trimmed);
            if (direct != null) {
                List<BiliTrack> single = new ArrayList<BiliTrack>(1);
                single.add(direct);
                return single;
            }
        }

        String encodedQuery = URLEncoder.encode(trimmed, "UTF-8");
        String url = SEARCH_API + encodedQuery;
        String response = client.get(url);
        return parseSearchResponse(response, clampedLimit);
    }

    /**
     * Parses the search JSON response.
     */
    public static List<BiliTrack> parseSearchResponse(String jsonString, int limit) {
        List<BiliTrack> tracks = new ArrayList<BiliTrack>();
        if (jsonString == null || jsonString.trim().isEmpty()) {
            return tracks;
        }
        try {
            JSONObject root = new JSONObject(jsonString);
            if (root.optInt("code", -1) != 0) {
                return tracks;
            }
            JSONObject data = root.optJSONObject("data");
            if (data == null) return tracks;

            JSONArray results = data.optJSONArray("result");
            if (results == null) return tracks;

            JSONArray videoList = null;
            for (int i = 0; i < results.length(); i++) {
                JSONObject section = results.optJSONObject(i);
                if (section != null && "video".equals(section.optString("result_type"))) {
                    videoList = section.optJSONArray("data");
                    break;
                }
            }
            if (videoList == null) return tracks;

            for (int i = 0; i < videoList.length() && tracks.size() < limit; i++) {
                JSONObject item = videoList.optJSONObject(i);
                if (item == null) continue;

                String bvid = item.optString("bvid", "");
                if (bvid.isEmpty()) continue;

                long aid = item.optLong("aid", 0);
                String rawTitle = item.optString("title", "");
                String artist = item.optString("author", "未知UP主");
                String rawDuration = item.optString("duration", "00:00");
                long durationSec = BiliTrack.parseDuration(rawDuration);
                String pic = item.optString("pic", "");
                if (pic.startsWith("//")) pic = "https:" + pic;

                tracks.add(new BiliTrack(
                        bvid, aid, 0, 0,
                        rawTitle, artist, durationSec, pic,
                        "", "", "", "未知音质", "mp4a.40.2", 0
                ));
            }
        } catch (JSONException ignored) { }
        return tracks;
    }

    /**
     * Resolves the CID and audio stream for a given BiliTrack.
     */
    public BiliTrack resolveTrack(BiliTrack track) throws IOException {
        if (track == null) return null;
        if (track.sid > 0) {
            return resolveAudioZone(track.sid);
        }
        long cid = track.cid;
        BiliTrack base = track;
        if (cid <= 0 && !track.bvid.isEmpty()) {
            base = resolveViewInfo(track.bvid, track);
            cid = base.cid;
        }
        if (cid <= 0) {
            throw new IOException("Unable to resolve CID for bvid: " + track.bvid);
        }

        String playUrl = PLAYURL_API + base.bvid + "&cid=" + cid;
        String playResponse = client.get(playUrl);
        return parsePlayUrlResponse(playResponse, base);
    }

    /**
     * Directly resolves a video by its BVID.
     */
    public BiliTrack resolveDirectBvid(String bvid) throws IOException {
        BiliTrack empty = new BiliTrack(bvid, 0, 0, 0, "", "", 0, "", "", "", "", "", "", 0);
        BiliTrack withView = resolveViewInfo(bvid, empty);
        if (withView.cid <= 0) return null;
        return resolveTrack(withView);
    }

    /**
     * Fetches video info (CID, title, owner, pic) from view API.
     */
    public BiliTrack resolveViewInfo(String bvid, BiliTrack existing) throws IOException {
        String url = VIEW_API + bvid;
        String response = client.get(url);
        return parseViewResponse(response, bvid, existing);
    }

    /**
     * Parses the view API response to extract CID and metadata.
     */
    public static BiliTrack parseViewResponse(String jsonString, String bvid, BiliTrack existing) {
        if (jsonString == null || jsonString.trim().isEmpty()) return existing;
        try {
            JSONObject root = new JSONObject(jsonString);
            if (root.optInt("code", -1) != 0) return existing;
            JSONObject data = root.optJSONObject("data");
            if (data == null) return existing;

            long aid = data.optLong("aid", existing != null ? existing.aid : 0);
            long cid = data.optLong("cid", 0);
            if (cid <= 0) {
                JSONArray pages = data.optJSONArray("pages");
                if (pages != null && pages.length() > 0) {
                    JSONObject page0 = pages.optJSONObject(0);
                    if (page0 != null) cid = page0.optLong("cid", 0);
                }
            }

            String title = data.optString("title", existing != null ? existing.title : "");
            String pic = data.optString("pic", existing != null ? existing.coverUrl : "");
            if (pic.startsWith("//")) pic = "https:" + pic;
            long duration = data.optLong("duration", existing != null ? existing.duration : 0);

            String author = existing != null ? existing.artist : "未知UP主";
            JSONObject owner = data.optJSONObject("owner");
            if (owner != null) {
                author = owner.optString("name", author);
            }

            return new BiliTrack(
                    bvid, aid, cid, 0,
                    title, author, duration, pic,
                    existing != null ? existing.streamUrl : "",
                    existing != null ? existing.backupUrl : "",
                    existing != null ? existing.proxyUrl : "",
                    existing != null ? existing.quality : "标准音质",
                    existing != null ? existing.codecs : "mp4a.40.2",
                    existing != null ? existing.bandwidth : 0
            );
        } catch (JSONException ignored) { }
        return existing;
    }

    /**
     * Parses playurl response and selects the optimal DASH audio stream.
     */
    public static BiliTrack parsePlayUrlResponse(String jsonString, BiliTrack base) {
        if (jsonString == null || jsonString.trim().isEmpty()) return base;
        try {
            JSONObject root = new JSONObject(jsonString);
            if (root.optInt("code", -1) != 0) return base;
            JSONObject data = root.optJSONObject("data");
            if (data == null) return base;

            // 1. Check DASH audio streams (preferred)
            JSONObject dash = data.optJSONObject("dash");
            if (dash != null) {
                JSONArray audios = dash.optJSONArray("audio");
                if (audios != null && audios.length() > 0) {
                    List<JSONObject> audioList = new ArrayList<JSONObject>();
                    for (int i = 0; i < audios.length(); i++) {
                        JSONObject a = audios.optJSONObject(i);
                        if (a != null) audioList.add(a);
                    }
                    JSONObject best = selectDecodableAudio(audioList);
                    String baseUrl = best.optString("baseUrl", best.optString("base_url", ""));
                    String backupUrl = "";
                    JSONArray backups = best.optJSONArray("backupUrl");
                    if (backups == null) backups = best.optJSONArray("backup_url");
                    if (backups != null && backups.length() > 0) {
                        backupUrl = backups.optString(0, "");
                    }
                    int audioId = best.optInt("id", 0);
                    String codecs = best.optString("codecs", "mp4a.40.2");
                    int bandwidth = best.optInt("bandwidth", 0);
                    String qualityDesc = describeAudioQuality(audioId, bandwidth);

                    return base.withStream(base.cid, baseUrl, backupUrl, "", qualityDesc, codecs, bandwidth);
                }
            }

            // 2. Fallback to durl
            JSONArray durl = data.optJSONArray("durl");
            if (durl != null && durl.length() > 0) {
                JSONObject d = durl.optJSONObject(0);
                if (d != null) {
                    String url = d.optString("url", "");
                    String backup = "";
                    JSONArray backupUrls = d.optJSONArray("backup_url");
                    if (backupUrls != null && backupUrls.length() > 0) {
                        backup = backupUrls.optString(0, "");
                    }
                    return base.withStream(base.cid, url, backup, "", "传统流媒体", "flv", 0);
                }
            }
        } catch (JSONException ignored) { }
        return base;
    }

    /**
     * Resolves an audio track from the Bilibili Audio/Music zone by SID.
     */
    public BiliTrack resolveAudioZone(long sid) throws IOException {
        String infoUrl = AUDIO_INFO_API + sid;
        String infoResp = client.get(infoUrl);

        String streamUrlApi = AUDIO_URL_API + sid;
        String urlResp = client.get(streamUrlApi);

        return parseAudioZoneResponse(infoResp, urlResp, sid);
    }

    /**
     * Parses Audio zone info and stream url responses.
     */
    public static BiliTrack parseAudioZoneResponse(String infoJson, String urlJson, long sid) {
        String title = "音频 " + sid;
        String artist = "未知歌手";
        String cover = "";
        long duration = 0;
        String streamUrl = "";
        String backupUrl = "";

        if (infoJson != null && !infoJson.isEmpty()) {
            try {
                JSONObject root = new JSONObject(infoJson);
                if (root.optInt("code", -1) == 0) {
                    JSONObject data = root.optJSONObject("data");
                    if (data != null) {
                        title = data.optString("title", title);
                        artist = data.optString("author", data.optString("uname", artist));
                        cover = data.optString("cover", "");
                        duration = data.optLong("duration", 0);
                    }
                }
            } catch (JSONException ignored) { }
        }

        if (urlJson != null && !urlJson.isEmpty()) {
            try {
                JSONObject root = new JSONObject(urlJson);
                if (root.optInt("code", -1) == 0) {
                    JSONObject data = root.optJSONObject("data");
                    if (data != null) {
                        JSONArray cdns = data.optJSONArray("cdns");
                        if (cdns != null && cdns.length() > 0) {
                            streamUrl = cdns.optString(0, "");
                            if (cdns.length() > 1) {
                                backupUrl = cdns.optString(1, "");
                            }
                        }
                    }
                }
            } catch (JSONException ignored) { }
        }

        return new BiliTrack("", 0, 0, sid,
                title, artist, duration, cover,
                streamUrl, backupUrl, "", "192kbps (音频专区)", "audio/mp4", 192000);
    }

    /**
     * Selects the most decodable DASH audio stream. This board (1 GHz Cortex-A7,
     * small toy speaker) stalls on the heaviest tier: the renderer reports fatal
     * PCM-format errors and the playhead freezes. Prefer AAC (mp4a) and, within
     * it, the lowest bandwidth (fastest decode, still adequate for the speaker).
     * Falls back to the full list when no AAC stream is offered.
     */
    static JSONObject selectDecodableAudio(List<JSONObject> audioList) {
        List<JSONObject> aac = new ArrayList<JSONObject>();
        for (int i = 0; i < audioList.size(); i++) {
            String c = audioList.get(i).optString("codecs", "").toLowerCase(Locale.ROOT);
            if (c.contains("mp4a") || c.contains("aac")) aac.add(audioList.get(i));
        }
        List<JSONObject> chosen = aac.isEmpty() ? audioList : aac;
        // Stable insertion sort, bandwidth ascending. No generic comparators:
        // the API19 D8 toolchain is not trusted with Comparator generics.
        for (int i = 1; i < chosen.size(); i++) {
            JSONObject key = chosen.get(i);
            int kb = key.optInt("bandwidth", 0);
            int j = i - 1;
            while (j >= 0 && chosen.get(j).optInt("bandwidth", 0) > kb) {
                chosen.set(j + 1, chosen.get(j)); j--;
            }
            chosen.set(j + 1, key);
        }
        return chosen.get(0);
    }

    private static String describeAudioQuality(int audioId, int bandwidth) {
        switch (audioId) {
            case 30280: return "192kbps (极高音质)";
            case 30232: return "132kbps (标准高音质)";
            case 30216: return "64kbps (标准音质)";
            case 30250: return "杜比全景声";
            case 30251: return "Hi-Res 无损";
            default:
                if (bandwidth > 150000) return "高品质音频 (" + (bandwidth / 1000) + "kbps)";
                if (bandwidth > 80000) return "标准音频 (" + (bandwidth / 1000) + "kbps)";
                return "音频流 (ID: " + audioId + ")";
        }
    }
}
