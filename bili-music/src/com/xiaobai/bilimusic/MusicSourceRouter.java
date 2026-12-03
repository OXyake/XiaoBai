package com.xiaobai.bilimusic;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Priority waterfall routing engine for multi-source music integration.
 * Order of execution:
 *   1. Local / Cache (Local files & memory cache)
 *   2. BiliMusic (Bilibili unauthenticated Web search + DASH audio stream extraction)
 *   3. Navidrome (Private OpenSubsonic library)
 *   4. NetEase (NetEase Cloud Music public API)
 *   5. QQ Music (QQ Music public API)
 *
 * Smooth degradation: if any source fails or yields zero matches, the router cascades
 * gracefully to the next source without user disruption or harsh errors.
 * Fully compatible with Android 4.4 (API 19) and Java 7.
 */
public final class MusicSourceRouter {
    private static final String TAG = "MusicSourceRouter";


    private final MusicConfig config;
    private final BiliStreamProxy streamProxy;
    private final List<IMusicSource> sources = new ArrayList<IMusicSource>();

    public MusicSourceRouter(MusicConfig config, BiliMusicExtractor extractor, BiliStreamProxy streamProxy) {
        this.config = config != null ? config : new MusicConfig();
        this.streamProxy = streamProxy;

        BiliMusicClient client = extractor != null ? extractor.getClient() : new BiliMusicClient();

        // Register default 5 sources in strict waterfall priority order
        // Navi first: the private library is the user's preferred, LAN-local source.
        // Remaining providers keep the original waterfall as fallbacks.
        sources.add(new NavidromeMusicSource(this.config, client));
        sources.add(new LocalMusicSource(this.config));
        sources.add(new BiliMusicSource(extractor != null ? extractor : new BiliMusicExtractor(client), this.config));
        sources.add(new NetEaseMusicSource(this.config, client));
        sources.add(new QQMusicSource(this.config, client));
    }

    public MusicSourceRouter(MusicConfig config, BiliStreamProxy streamProxy, List<IMusicSource> customSources) {
        this.config = config != null ? config : new MusicConfig();
        this.streamProxy = streamProxy;
        if (customSources != null) {
            sources.addAll(customSources);
        }
    }

    public List<IMusicSource> getSources() {
        return Collections.unmodifiableList(sources);
    }

    public MusicConfig getConfig() {
        return config;
    }

    public BiliStreamProxy getStreamProxy() {
        return streamProxy;
    }

    /**
     * Executes waterfall search and resolves audio stream for the top track.
     * Tries: Local -> BiliMusic -> Navidrome -> NetEase -> QQ Music.
     */
    public List<BiliTrack> searchAndResolve(String keyword, int limit) {
        if (keyword == null || keyword.trim().isEmpty()) {
            return Collections.emptyList();
        }
        int clampedLimit = Math.max(1, Math.min(limit, 20));
        String trimmed = keyword.trim();
        // V1 Binder keeps its signature: recognized source prefixes are routing metadata,
        // not part of the search term. Unprefixed keywords keep the existing waterfall.
        boolean onlineOnly = false;
        int colon = keyword.indexOf(':');
        if (colon > 0) {
            String selector = normalizeSourceId(keyword.substring(0, colon));
            if ("online".equals(selector)) {
                onlineOnly = true;
                trimmed = keyword.substring(colon + 1).trim();
                if (trimmed.isEmpty()) return Collections.emptyList();
            } else if (!selector.isEmpty()) {
                // Leave the payload intact: opaque bookmark IDs must not be trimmed.
                return searchSource(selector, keyword.substring(colon + 1), clampedLimit);
            }
        }

        // Plain-text entry points (panel) skip the router's phrasing layer: treat a
        // generic music request as random instead of searching it as a title.
        if (visible(trimmed).matches("(?:播放|放|来|听|我想听|我要听)?(?:一首|首|点)?(?:音乐|歌曲|歌|随机歌曲|随机音乐)")) {
            return randomSource(BiliTrack.SOURCE_NAVIDROME, clampedLimit);
        }

        for (int i = 0; i < sources.size(); i++) {
            IMusicSource source = sources.get(i);
            if (onlineOnly && BiliTrack.SOURCE_LOCAL.equals(source.getSourceId())) continue;
            List<BiliTrack> results = searchReady(source, trimmed, clampedLimit);
            if (!results.isEmpty()) return results;
        }

        return Collections.emptyList();
    }

    /**
     * Queries a specific source directly by source ID. @random is an explicit
     * capability request; Navi also accepts the complete aliases random / 随机.
     */
    public List<BiliTrack> searchSource(String sourceId, String keyword, int limit) {
        if (sourceId == null || keyword == null || keyword.trim().isEmpty()) {
            return Collections.emptyList();
        }
        String selected = normalizeSourceId(sourceId);
        String k = keyword.trim();
        if (BiliTrack.SOURCE_NAVIDROME.equals(selected) && k.startsWith("@random/")) {
            String exclude = k.substring(8);
            if (!exclude.matches("[A-Za-z0-9_-]{1,64}")) return Collections.emptyList();
            return randomSource(selected, limit, exclude);
        }
        if (BiliMusicContract.RANDOM_KEYWORD.equalsIgnoreCase(keyword.trim())
                || (BiliTrack.SOURCE_NAVIDROME.equals(selected) && isRandomKeyword(keyword))) {
            return randomSource(selected, limit);
        }
        int clampedLimit = Math.max(1, Math.min(limit, 20));
        if (selected.isEmpty() || "online".equals(selected)) return Collections.emptyList();
        for (int i = 0; i < sources.size(); i++) {
            IMusicSource source = sources.get(i);
            if (selected.equals(source.getSourceId())) {
                // A resume bookmark names a recording, never a title or waterfall query.
                if (BiliTrack.SOURCE_NAVIDROME.equals(selected) && (k.equals("@id") || k.startsWith("@id/"))) {
                    if (!keyword.startsWith("@id/") || !(source instanceof NavidromeMusicSource)) return Collections.emptyList();
                    try {
                        BiliTrack song = ((NavidromeMusicSource) source).getSongById(keyword.substring(4));
                        return song == null ? Collections.<BiliTrack>emptyList()
                                : prepareTracks(Collections.singletonList(song));
                    } catch (Exception ignored) {
                        // Transport exceptions can contain the authenticated URL.
                        return Collections.emptyList();
                    }
                }
                // Explicit source selection never silently falls back to another provider.
                return searchReady(source, keyword.trim(), clampedLimit, true);
            }
        }
        return Collections.emptyList();
    }

    /** Explicit random request: never visit the cache or fall back to another source. */
    public List<BiliTrack> randomSource(String sourceId, int limit) {
        return randomSource(sourceId, limit, "");
    }
    private List<BiliTrack> randomSource(String sourceId, int limit, String exclude) {
        String selected = normalizeSourceId(sourceId);
        if (selected.isEmpty() || "online".equals(selected)) return Collections.emptyList();
        int clampedLimit = Math.max(1, Math.min(limit, 20));
        for (int i = 0; i < sources.size(); i++) {
            IMusicSource source = sources.get(i);
            if (!selected.equals(source.getSourceId())) continue;
            try {
                if (!source.isAvailable() || !(source instanceof RandomMusicSource)) {
                    return Collections.emptyList();
                }
                List<BiliTrack> results = ((RandomMusicSource) source).random(exclude.isEmpty() ? clampedLimit : 20);
                if (!exclude.isEmpty() && results != null) {
                    List<BiliTrack> original = results;
                    List<BiliTrack> filtered = new ArrayList<BiliTrack>();
                    java.util.HashSet<String> seen = new java.util.HashSet<String>();
                    for (BiliTrack track : results) {
                        if (track == null) continue;
                        String id = streamId(track.streamUrl);
                        if (id.isEmpty() || exclude.equals(id) || !seen.add(id)) continue;
                        filtered.add(track);
                    }
                    // A one-track library must keep playing rather than fall silent.
                    results = filtered.isEmpty() ? original : filtered;
                }
                if (results == null || results.isEmpty() || results.get(0) == null) {
                    return Collections.emptyList();
                }
                BiliTrack ready = source.resolve(results.get(0));
                if (ready == null || ready.streamUrl.trim().isEmpty()) return Collections.emptyList();
                List<BiliTrack> copy = new ArrayList<BiliTrack>(
                        results.subList(0, Math.min(clampedLimit, results.size())));
                copy.set(0, ready);
                return prepareTracks(copy);
            } catch (Exception e) {
                // Do not log an exception/URL containing private-library credentials.
                System.err.println("[" + TAG + "] Random source failed: " + source.getSourceId());
                return Collections.emptyList();
            }
        }
        return Collections.emptyList();
    }

    private static String streamId(String url) {
        try {
            String query = new java.net.URI(url).getRawQuery();
            if (query == null) return "";
            for (String pair : query.split("&")) {
                String[] parts = pair.split("=", 2);
                if (parts.length == 2 && "id".equals(parts[0]))
                    return java.net.URLDecoder.decode(parts[1], "UTF-8");
            }
        } catch (Exception ignored) { }
        return "";
    }

    /** Strips common spoken lead-ins/politeness so generic phrases normalize. */
    private static String visible(String text) {
        return text.replaceFirst("^(?:请你|请|麻烦你|小白)\\s*", "")
                .replaceFirst("[呀啊吧啦哦呢吗了]*$", "").trim();
    }

    private static boolean isRandomKeyword(String keyword) {
        String k = keyword.trim();
        return BiliMusicContract.RANDOM_KEYWORD.equalsIgnoreCase(k)
                || "random".equalsIgnoreCase(k) || "随机".equals(k);
    }

    public static String normalizeSourceId(String sourceId) {
        if (sourceId == null) return "";
        String s = sourceId.trim().toLowerCase(Locale.ROOT);
        if (s.equals("navi") || s.equals("navidrome")) return BiliTrack.SOURCE_NAVIDROME;
        if (s.equals("bili") || s.equals("bilibili") || s.equals("b站") || s.equals("哔哩哔哩")) return BiliTrack.SOURCE_BILI;
        if (s.equals("netease") || s.equals("网易") || s.equals("网易云") || s.equals("网易云音乐")) return BiliTrack.SOURCE_NETEASE;
        if (s.equals("qqmusic") || s.equals("qq音乐")) return BiliTrack.SOURCE_QQ;
        if (s.equals("local") || s.equals("本地") || s.equals("离线")) return BiliTrack.SOURCE_LOCAL;
        return s.equals("online") ? "online" : "";
    }

    private List<BiliTrack> searchReady(IMusicSource source, String keyword, int limit) {
        return searchReady(source, keyword, limit, false);
    }

    private List<BiliTrack> searchReady(IMusicSource source, String keyword, int limit, boolean exact) {
        try {
            if (!source.isAvailable()) return Collections.emptyList();
            if (exact && source instanceof ExactTitleSource) {
                List<BiliTrack> results = ((ExactTitleSource)source).searchExact(keyword, limit);
                if (results == null || results.isEmpty() || results.get(0) == null) return Collections.emptyList();
                BiliTrack ready = source.resolve(results.get(0));
                if (ready == null || ready.streamUrl.trim().isEmpty()) return Collections.emptyList();
                return prepareTracks(Collections.singletonList(ready));
            }
            List<BiliTrack> results = source.search(keyword, limit);
            if (results == null || results.isEmpty() || results.get(0) == null) return Collections.emptyList();
            BiliTrack ready = source.resolve(results.get(0));
            if (ready == null || ready.streamUrl.trim().isEmpty()) return Collections.emptyList();
            // Sources may return immutable lists; never modify provider/cache-owned results.
            List<BiliTrack> copy = new ArrayList<BiliTrack>(results.subList(0, Math.min(limit, results.size())));
            copy.set(0, ready);
            return prepareTracks(copy);
        } catch (Exception e) {
            // URLs/exceptions may carry private-library credentials. Log only source ID.
            System.err.println("[" + TAG + "] Source failed: " + source.getSourceId());
            return Collections.emptyList();
        }
    }

    /**
     * Prepares stream URLs: only Bilibili streams are routed through local proxy (BiliStreamProxy),
     * while other direct streams (Navidrome, NetEase, QQ Music, Local file) are directly streamed.
     */
    public List<BiliTrack> prepareTracks(List<BiliTrack> tracks) {
        if (tracks == null) return Collections.emptyList();
        List<BiliTrack> prepared = new ArrayList<BiliTrack>(tracks.size());
        for (int i = 0; i < tracks.size(); i++) {
            BiliTrack track = tracks.get(i);
            if (track == null) continue;

            String proxyUrl;
            if (track.needsProxy() && streamProxy != null && streamProxy.isRunning()) {
                proxyUrl = streamProxy.getProxyUrl(track.streamUrl);
            } else {
                proxyUrl = track.streamUrl;
            }
            prepared.add(track.withProxyUrl(proxyUrl));
        }
        return prepared;
    }
}
