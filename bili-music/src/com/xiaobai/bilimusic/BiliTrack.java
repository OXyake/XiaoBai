package com.xiaobai.bilimusic;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Metadata and stream information for a track across all supported sources
 * (Local cache, Bilibili, Navidrome OpenSubsonic, NetEase Cloud Music, and QQ Music).
 * Immutable data object with JSON serialization and anti-hotlinking headers.
 * Fully compatible with Android 4.4 (API 19) and Java 7.
 */
public final class BiliTrack {
    private static final Pattern HTML_TAG_PATTERN = Pattern.compile("<[^>]+>");

    // Source constants
    public static final String SOURCE_LOCAL = "local";
    public static final String SOURCE_BILI = "bilibili";
    public static final String SOURCE_NAVIDROME = "navidrome";
    public static final String SOURCE_NETEASE = "netease";
    public static final String SOURCE_QQ = "qqmusic";

    public final String bvid;
    public final long aid;
    public final long cid;
    public final long sid;
    public final String title;
    public final String artist;
    public final long duration;         // Duration in seconds
    public final String coverUrl;
    public final String streamUrl;      // Direct audio stream URL
    public final String backupUrl;      // Secondary/backup stream URL
    public final String proxyUrl;       // Local proxy stream URL or direct stream URL
    public final String quality;        // Human-readable quality description
    public final String codecs;         // Codec identifier, e.g. mp4a.40.2
    public final int bandwidth;         // Bandwidth requirement in bps
    public final String source;         // Track source identifier

    /** Backward-compatible 14-parameter constructor defaulting to Bilibili source */
    public BiliTrack(String bvid, long aid, long cid, long sid,
                     String title, String artist, long duration,
                     String coverUrl, String streamUrl, String backupUrl,
                     String proxyUrl, String quality, String codecs, int bandwidth) {
        this(bvid, aid, cid, sid, title, artist, duration, coverUrl,
             streamUrl, backupUrl, proxyUrl, quality, codecs, bandwidth, SOURCE_BILI);
    }

    /** Full 15-parameter constructor including source identifier */
    public BiliTrack(String bvid, long aid, long cid, long sid,
                     String title, String artist, long duration,
                     String coverUrl, String streamUrl, String backupUrl,
                     String proxyUrl, String quality, String codecs, int bandwidth,
                     String source) {
        this.bvid = bvid != null ? bvid : "";
        this.aid = aid;
        this.cid = cid;
        this.sid = sid;
        this.title = cleanHtml(title);
        this.artist = artist != null ? artist.trim() : "未知歌手";
        this.duration = duration >= 0 ? duration : 0;
        this.coverUrl = coverUrl != null ? coverUrl : "";
        this.streamUrl = streamUrl != null ? streamUrl : "";
        this.backupUrl = backupUrl != null ? backupUrl : "";
        this.proxyUrl = proxyUrl != null ? proxyUrl : "";
        this.quality = quality != null ? quality : "标准音质";
        this.codecs = codecs != null ? codecs : "mp4a.40.2";
        this.bandwidth = bandwidth;
        this.source = source != null ? source : SOURCE_BILI;
    }

    /** Copy constructor with updated stream information */
    public BiliTrack withStream(long cid, String streamUrl, String backupUrl,
                                String proxyUrl, String quality, String codecs, int bandwidth) {
        return new BiliTrack(this.bvid, this.aid, cid > 0 ? cid : this.cid, this.sid,
                this.title, this.artist, this.duration, this.coverUrl,
                streamUrl, backupUrl, proxyUrl, quality, codecs, bandwidth, this.source);
    }

    /** Copy constructor with updated proxy URL */
    public BiliTrack withProxyUrl(String proxyUrl) {
        return new BiliTrack(this.bvid, this.aid, this.cid, this.sid,
                this.title, this.artist, this.duration, this.coverUrl,
                this.streamUrl, this.backupUrl, proxyUrl != null ? proxyUrl : "",
                this.quality, this.codecs, this.bandwidth, this.source);
    }

    /** Copy constructor with updated source */
    public BiliTrack withSource(String source) {
        return new BiliTrack(this.bvid, this.aid, this.cid, this.sid,
                this.title, this.artist, this.duration, this.coverUrl,
                this.streamUrl, this.backupUrl, this.proxyUrl,
                this.quality, this.codecs, this.bandwidth, source);
    }

    /**
     * Checks if this track strictly requires local loopback proxying
     * for anti-hotlinking headers (such as Bilibili CDN with Referer requirement).
     * Direct links (Navidrome, NetEase, QQ Music, local file) pass through directly.
     */
    public boolean needsProxy() {
        if (SOURCE_BILI.equals(source)) {
            return true;
        }
        if (streamUrl != null && !streamUrl.isEmpty()) {
            String lower = streamUrl.toLowerCase(Locale.ROOT);
            if (lower.contains("bilivideo.com") || lower.contains("hdslb.com")) {
                return true;
            }
        }
        return false;
    }

    /** Strips HTML markup like `<em class="keyword">...</em>` returned by search engines */
    public static String cleanHtml(String text) {
        if (text == null) return "";
        String stripped = HTML_TAG_PATTERN.matcher(text).replaceAll("");
        return stripped.replace("&amp;", "&")
                       .replace("&lt;", "<")
                       .replace("&gt;", ">")
                       .replace("&quot;", "\"")
                       .replace("&#39;", "'")
                       .trim();
    }

    /** Parses "mm:ss" or "hh:mm:ss" or integer seconds to seconds */
    public static long parseDuration(String str) {
        if (str == null || str.trim().isEmpty()) return 0;
        String trimmed = str.trim();
        String[] parts = trimmed.split(":");
        try {
            if (parts.length == 1) {
                return Long.parseLong(trimmed);
            } else if (parts.length == 2) {
                long m = Long.parseLong(parts[0]);
                long s = Long.parseLong(parts[1]);
                return m * 60 + s;
            } else if (parts.length == 3) {
                long h = Long.parseLong(parts[0]);
                long m = Long.parseLong(parts[1]);
                long s = Long.parseLong(parts[2]);
                return h * 3600 + m * 60 + s;
            }
        } catch (NumberFormatException ignored) { }
        return 0;
    }

    /** Formats duration into mm:ss or hh:mm:ss */
    public static String formatDuration(long seconds) {
        if (seconds < 0) seconds = 0;
        long h = seconds / 3600;
        long m = (seconds % 3600) / 60;
        long s = seconds % 60;
        if (h > 0) {
            return String.format(Locale.ROOT, "%02d:%02d:%02d", h, m, s);
        } else {
            return String.format(Locale.ROOT, "%02d:%02d", m, s);
        }
    }

    /** Anti-hotlinking headers required by Bilibili CDN */
    public static Map<String, String> getAntiHotlinkingHeaders() {
        Map<String, String> headers = new HashMap<String, String>();
        headers.put("User-Agent", BiliMusicContract.USER_AGENT);
        headers.put("Referer", BiliMusicContract.REFERER);
        headers.put("Accept", BiliMusicContract.ACCEPT);
        return Collections.unmodifiableMap(headers);
    }

    /** Serialize to JSONObject */
    public JSONObject toJson() {
        JSONObject obj = new JSONObject();
        try {
            obj.put("bvid", bvid);
            obj.put("aid", aid);
            obj.put("cid", cid);
            obj.put("sid", sid);
            obj.put("title", title);
            obj.put("artist", artist);
            obj.put("duration", duration);
            obj.put("duration_str", formatDuration(duration));
            obj.put("cover_url", coverUrl);
            obj.put("stream_url", streamUrl);
            obj.put("backup_url", backupUrl);
            obj.put("proxy_url", proxyUrl);
            obj.put("quality", quality);
            obj.put("codecs", codecs);
            obj.put("bandwidth", bandwidth);
            obj.put("source", source);
        } catch (JSONException ignored) { }
        return obj;
    }

    /** Deserialize from JSONObject */
    public static BiliTrack fromJson(JSONObject json) {
        if (json == null) return null;
        return new BiliTrack(
                json.optString("bvid", ""),
                json.optLong("aid", 0),
                json.optLong("cid", 0),
                json.optLong("sid", 0),
                json.optString("title", ""),
                json.optString("artist", "未知歌手"),
                json.optLong("duration", 0),
                json.optString("cover_url", ""),
                json.optString("stream_url", ""),
                json.optString("backup_url", ""),
                json.optString("proxy_url", ""),
                json.optString("quality", "标准音质"),
                json.optString("codecs", "mp4a.40.2"),
                json.optInt("bandwidth", 0),
                json.optString("source", SOURCE_BILI)
        );
    }

    @Override
    public String toString() {
        return "BiliTrack{" +
                "source='" + source + '\'' +
                ", title='" + title + '\'' +
                ", artist='" + artist + '\'' +
                ", duration=" + duration + "s" +
                ", streamUrl='" + (streamUrl.isEmpty() ? "<none>" : "<present>") + '\'' +
                ", proxyUrl='" + (proxyUrl.isEmpty() ? "<none>" : "<present>") + '\'' +
                '}';
    }
}
