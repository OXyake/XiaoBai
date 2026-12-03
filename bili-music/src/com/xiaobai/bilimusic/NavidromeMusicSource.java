package com.xiaobai.bilimusic;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Priority 3: Navidrome private music library using OpenSubsonic / Subsonic 1.16.1 API.
 * Uses dynamic credentials (user: yake, token: md5(password + salt)).
 * Strictly zero hardcoded passwords.
 * Fully compatible with Android 4.4 (API 19) and Java 7.
 */
public final class NavidromeMusicSource implements IMusicSource, ExactTitleSource, RandomMusicSource {
    public static final String SUBSONIC_VERSION = "1.16.1";
    public static final String CLIENT_NAME = "xiaobai";

    private final MusicConfig config;
    private final BiliMusicClient client;
    private final Random random = new Random();

    public NavidromeMusicSource(MusicConfig config) {
        this(config, new BiliMusicClient());
    }

    public NavidromeMusicSource(MusicConfig config, BiliMusicClient client) {
        this.config = config != null ? config : new MusicConfig();
        this.client = client != null ? client : new BiliMusicClient();
    }

    @Override
    public String getSourceId() {
        return BiliTrack.SOURCE_NAVIDROME;
    }

    @Override
    public String getSourceName() {
        return "Navidrome私有库";
    }

    @Override
    public boolean isAvailable() {
        return config != null && config.isNavidromeReady();
    }

    public MusicConfig getConfig() {
        return config;
    }

    public BiliMusicClient getClient() {
        return client;
    }

    /**
     * Generates a random alphanumeric salt.
     */
    public String generateSalt() {
        String chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
        char[] buf = new char[8];
        synchronized (random) {
            for (int i = 0; i < buf.length; i++) {
                buf[i] = chars.charAt(random.nextInt(chars.length()));
            }
        }
        return new String(buf);
    }

    /**
     * Computes MD5 hex digest string (lowercase).
     */
    public static String md5Hex(String input) {
        if (input == null) return "";
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(input.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (int i = 0; i < digest.length; i++) {
                int v = digest[i] & 0xFF;
                if (v < 16) sb.append('0');
                sb.append(Integer.toHexString(v));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * Constructs Subsonic query authentication parameters.
     * token = md5(password + salt)
     */
    public static String buildAuthParams(String user, String password, String salt) {
        String safeUser = user != null ? user.trim() : "";
        String safePassword = password != null ? password : "";
        String token = md5Hex(safePassword + salt);
        try {
            return "u=" + URLEncoder.encode(safeUser, "UTF-8") +
                    "&t=" + token +
                    "&s=" + salt +
                    "&v=" + SUBSONIC_VERSION +
                    "&c=" + CLIENT_NAME;
        } catch (UnsupportedEncodingException e) {
            return "u=" + safeUser + "&t=" + token + "&s=" + salt + "&v=" + SUBSONIC_VERSION + "&c=" + CLIENT_NAME;
        }
    }

    private static String normalizeBaseUrl(String url) {
        if (url == null) return "";
        String trimmed = url.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    @Override
    public List<BiliTrack> search(String keyword, int limit) throws IOException {
        if (!isAvailable() || keyword == null || keyword.trim().isEmpty()) {
            return Collections.emptyList();
        }
        int clampedLimit = Math.max(1, Math.min(limit, 20));
        String base = normalizeBaseUrl(config.getNavidromeBaseUrl());
        String user = config.getNavidromeUser();
        String password = config.getNavidromePassword();
        String salt = generateSalt();
        String auth = buildAuthParams(user, password, salt);

        String encodedKeyword = URLEncoder.encode(keyword.trim(), "UTF-8");
        String url = base + "/rest/search3.view?query=" + encodedKeyword + "&songCount=20&artistCount=0&albumCount=0&" + auth + "&f=json";

        String jsonResp = client.getRaw(url, null);
        List<BiliTrack> tracks = parseSearchResponse(jsonResp, base, user, password, 20);
        // Re-rank candidates by title match so the requested song wins over server
        // fuzzy matches (e.g. 「しとど晴天大迷惑」 must not beat 「晴天」).
        List<BiliTrack> ranked = rankCandidates(keyword.trim(), tracks);
        return new ArrayList<BiliTrack>(ranked.subList(0, Math.min(clampedLimit, ranked.size())));
    }

    /** Re-resolve a bookmark with this provider's credentials, not a saved stream URL. */
    BiliTrack getSongById(String id) throws IOException, JSONException {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,64}")) return null;
        MusicConfig current = config.forBookmark();
        if (!current.isNavidromeReady()) return null;
        String base = normalizeBaseUrl(current.getNavidromeBaseUrl());
        String user = current.getNavidromeUser();
        String password = current.getNavidromePassword();
        String auth = buildAuthParams(user, password, generateSalt());
        String url = base + "/rest/getSong.view?id=" + encodeId(id) + "&" + auth + "&f=json";
        JSONObject response = new JSONObject(client.getRaw(url, null)).getJSONObject("subsonic-response");
        if (!"ok".equals(response.optString("status"))) return null;
        JSONObject song = response.optJSONObject("song");
        if (song == null || !id.equals(song.opt("id"))) return null;
        return parseSongItem(song, base, user, password);
    }

    /** Server chooses the songs; do not rank them as if "random" were a title. */
    @Override
    public List<BiliTrack> random(int limit) throws IOException {
        if (!isAvailable()) return Collections.emptyList();
        int clampedLimit = Math.max(1, Math.min(limit, 20));
        String base = normalizeBaseUrl(config.getNavidromeBaseUrl());
        String user = config.getNavidromeUser();
        String password = config.getNavidromePassword();
        String auth = buildAuthParams(user, password, generateSalt());
        String url = base + "/rest/getRandomSongs.view?size=" + clampedLimit
                + "&" + auth + "&f=json";
        return parseRandomResponse(client.getRaw(url, null), base, user, password, clampedLimit);
    }

    /**
     * Explicit named-song request. Substitutions and fuzzy matches are rejected
     * so a different song is never played merely because it contains the title.
     */
    @Override
    public List<BiliTrack> searchExact(String keyword, int limit) throws IOException {
        List<BiliTrack> ranked = search(keyword, limit);
        if (ranked.isEmpty() || !TrackMatcher.isExactTitle(keyword.trim(), ranked.get(0).title)) {
            return Collections.emptyList();
        }
        return ranked;
    }

    /**
     * Re-ranks Navidrome search candidates by title match score against the
     * requested keyword. Strongest exact title match is always played first;
     * candidates with equal scores keep the server order (stable sort).
     */
    public static List<BiliTrack> rankCandidates(String keyword, List<BiliTrack> candidates) {
        return TrackMatcher.rankCandidates(keyword, candidates);
    }

    /**
     * Parses Subsonic 1.16.1 search3.view JSON response into BiliTrack objects.
     */
    public List<BiliTrack> parseSearchResponse(String jsonString, String baseUrl,
                                              String user, String password, int limit) {
        return parseSongsResponse(jsonString, "searchResult3", baseUrl, user, password, limit);
    }

    public List<BiliTrack> parseRandomResponse(String jsonString, String baseUrl,
                                              String user, String password, int limit) {
        return parseSongsResponse(jsonString, "randomSongs", baseUrl, user, password, limit);
    }

    private List<BiliTrack> parseSongsResponse(String jsonString, String resultKey, String baseUrl,
                                              String user, String password, int limit) {
        int clampedLimit = Math.max(1, Math.min(limit, 20));
        List<BiliTrack> tracks = new ArrayList<BiliTrack>();
        if (jsonString == null || jsonString.trim().isEmpty()) {
            return tracks;
        }
        try {
            JSONObject root = new JSONObject(jsonString);
            JSONObject response = root.optJSONObject("subsonic-response");
            if (response == null) {
                response = root;
            }
            if (!"ok".equalsIgnoreCase(response.optString("status", ""))) {
                return tracks;
            }

            JSONObject result = response.optJSONObject(resultKey);
            if (result == null) return tracks;

            JSONArray songList = result.optJSONArray("song");
            if (songList == null) {
                // In some Subsonic responses with 1 result, song may be an object
                JSONObject singleSong = result.optJSONObject("song");
                if (singleSong != null) {
                    BiliTrack track = parseSongItem(singleSong, baseUrl, user, password);
                    if (track != null) tracks.add(track);
                }
                return tracks;
            }

            for (int i = 0; i < songList.length() && tracks.size() < clampedLimit; i++) {
                JSONObject song = songList.optJSONObject(i);
                if (song != null) {
                    BiliTrack track = parseSongItem(song, baseUrl, user, password);
                    if (track != null) {
                        tracks.add(track);
                    }
                }
            }
        } catch (JSONException ignored) { }
        return tracks;
    }

    private BiliTrack parseSongItem(JSONObject song, String baseUrl, String user, String password) {
        if (song.isNull("id") || song.optBoolean("isDir", false)
                || song.optBoolean("isVideo", false)) return null;
        String id = song.optString("id", "");
        if (id.trim().isEmpty()) return null;

        String title = song.optString("title", "未知曲目");
        String artist = song.optString("artist", "未知歌手");
        long duration = song.optLong("duration", 0);
        String coverArt = song.isNull("coverArt") ? "" : song.optString("coverArt", "");

        String streamSalt = generateSalt();
        String streamAuth = buildAuthParams(user, password, streamSalt);
        String base = normalizeBaseUrl(baseUrl);
        String streamUrl = buildStreamUrl(base, id, streamAuth);
        String coverUrl = coverArt.isEmpty() ? "" : (base + "/rest/getCoverArt.view?id="
                + encodeId(coverArt) + "&" + streamAuth);

        return new BiliTrack(
                "", 0, 0, 0,
                title, artist, duration, coverUrl,
                streamUrl, "", streamUrl,
                "MP3 192kbps（Navi兼容流）", "mp3", 192000,
                BiliTrack.SOURCE_NAVIDROME
        );
    }

    /**
     * Robot-compatible stream for both search and random. The library original
     * is unchanged; Navidrome transcodes delivery to MP3 to avoid measured FLAC
     * underruns on this legacy device. This is not lossless delivery.
     */
    private static String buildStreamUrl(String base, String id, String auth) {
        // Encoding IDs prevents injection of alternate format/bitrate parameters.
        return base + "/rest/stream.view?id=" + encodeId(id) + "&" + auth
                + "&format=mp3&maxBitRate=192";
    }

    private static String encodeId(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException("UTF-8 unavailable", e);
        }
    }

    @Override
    public BiliTrack resolve(BiliTrack track) {
        if (track == null) return null;
        if (track.streamUrl != null && !track.streamUrl.isEmpty()) {
            return track;
        }
        return track;
    }
}
