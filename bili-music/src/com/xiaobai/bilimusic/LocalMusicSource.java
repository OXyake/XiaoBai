package com.xiaobai.bilimusic;

import java.io.File;
import java.io.FileFilter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Priority 1: Local storage / offline cache music source.
 * Scans offline audio directories (/sdcard/Music, /sdcard/xiaobai/music_cache)
 * and maintains an LRU memory cache for instant playback without network delays.
 * Avoids anonymous subclasses to prevent D8 compilation issues on API 19.
 * Fully compatible with Android 4.4 (API 19) and Java 7.
 */
public final class LocalMusicSource implements IMusicSource {
    private static final String[] SUPPORTED_EXTENSIONS = new String[]{
            ".mp3", ".m4a", ".flac", ".wav", ".aac", ".ogg"
    };

    private final MusicConfig config;
    private final Map<String, List<BiliTrack>> memoryCache;

    public LocalMusicSource(MusicConfig config) {
        this.config = config != null ? config : new MusicConfig();
        this.memoryCache = new LinkedHashMap<String, List<BiliTrack>>(16, 0.75f, true);
    }

    @Override
    public String getSourceId() {
        return BiliTrack.SOURCE_LOCAL;
    }

    @Override
    public String getSourceName() {
        return "本地/缓存音乐";
    }

    @Override
    public boolean isAvailable() {
        return config.isLocalEnabled();
    }

    /**
     * Stores a resolved track list in the local memory cache.
     * Manually enforces maximum cache size without anonymous classes.
     */
    public synchronized void putCache(String keyword, List<BiliTrack> tracks) {
        if (keyword == null || tracks == null || tracks.isEmpty()) return;
        memoryCache.put(keyword.trim().toLowerCase(Locale.ROOT), new ArrayList<BiliTrack>(tracks));
        while (memoryCache.size() > 50) {
            String firstKey = memoryCache.keySet().iterator().next();
            memoryCache.remove(firstKey);
        }
    }

    /**
     * Queries local memory cache for instant match.
     */
    public synchronized List<BiliTrack> getCached(String keyword) {
        if (keyword == null) return null;
        return memoryCache.get(keyword.trim().toLowerCase(Locale.ROOT));
    }

    @Override
    public List<BiliTrack> search(String keyword, int limit) {
        if (!isAvailable() || keyword == null || keyword.trim().isEmpty()) {
            return Collections.emptyList();
        }
        int clampedLimit = Math.max(1, Math.min(limit, 20));
        String normalizedQuery = keyword.trim().toLowerCase(Locale.ROOT);

        // 1. Check in-memory track cache
        List<BiliTrack> cached = getCached(normalizedQuery);
        if (cached != null && !cached.isEmpty()) {
            return new ArrayList<BiliTrack>(cached);
        }

        // 2. Scan local directories (deduplicating configured paths)
        List<BiliTrack> found = new ArrayList<BiliTrack>();
        String[] dirPaths = new String[]{
                config.getLocalMusicDir(),
                config.getLocalCacheDir()
        };

        Set<String> scannedDirs = new HashSet<String>();
        for (int i = 0; i < dirPaths.length; i++) {
            String dirPath = dirPaths[i];
            if (dirPath == null || !scannedDirs.add(dirPath)) continue;
            File dir = new File(dirPath);
            if (!dir.isDirectory() || !dir.canRead()) continue;

            scanDirectory(dir, normalizedQuery, found, clampedLimit);
            if (found.size() >= clampedLimit) {
                break;
            }
        }

        if (!found.isEmpty()) {
            putCache(normalizedQuery, found);
        }
        return found;
    }

    private void scanDirectory(File dir, String query, List<BiliTrack> results, int limit) {
        File[] files = dir.listFiles(new AudioFileFilter());
        if (files == null) return;

        for (int i = 0; i < files.length && results.size() < limit; i++) {
            File f = files[i];
            if (f.isDirectory()) {
                scanDirectory(f, query, results, limit);
            } else {
                String name = f.getName();
                String nameLower = name.toLowerCase(Locale.ROOT);
                if (nameLower.contains(query)) {
                    BiliTrack track = parseFileTrack(f);
                    if (track != null) {
                        results.add(track);
                    }
                }
            }
        }
    }

    private static BiliTrack parseFileTrack(File file) {
        String fullName = file.getName();
        int dot = fullName.lastIndexOf('.');
        String baseName = dot > 0 ? fullName.substring(0, dot) : fullName;

        String artist = "本地音乐";
        String title = baseName;

        // Try parsing "Artist - Title" or "Title - Artist"
        int hyphen = baseName.indexOf(" - ");
        if (hyphen > 0) {
            artist = baseName.substring(0, hyphen).trim();
            title = baseName.substring(hyphen + 3).trim();
        }

        String streamUrl = "file://" + file.getAbsolutePath();
        String suffix = dot > 0 ? fullName.substring(dot + 1).toLowerCase(Locale.ROOT) : "mp3";

        return new BiliTrack(
                "", 0, 0, 0,
                title, artist, 0, "",
                streamUrl, "", streamUrl,
                "本地原音", suffix, 0,
                BiliTrack.SOURCE_LOCAL
        );
    }

    @Override
    public BiliTrack resolve(BiliTrack track) {
        return track;
    }

    private static final class AudioFileFilter implements FileFilter {
        @Override
        public boolean accept(File pathname) {
            if (pathname.isDirectory()) return true;
            String lower = pathname.getName().toLowerCase(Locale.ROOT);
            for (int i = 0; i < SUPPORTED_EXTENSIONS.length; i++) {
                if (lower.endsWith(SUPPORTED_EXTENSIONS[i])) {
                    return true;
                }
            }
            return false;
        }
    }
}
