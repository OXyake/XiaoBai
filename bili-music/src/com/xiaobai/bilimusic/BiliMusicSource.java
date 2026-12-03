package com.xiaobai.bilimusic;

import java.io.IOException;
import java.util.Collections;
import java.util.List;

/**
 * Priority 2: BiliMusic unauthenticated search and DASH audio extraction.
 * Resolves Bilibili audio tracks and pairs with BiliStreamProxy for anti-hotlinking.
 * Fully compatible with Android 4.4 (API 19) and Java 7.
 */
public final class BiliMusicSource implements IMusicSource {
    private final BiliMusicExtractor extractor;
    private final MusicConfig config;

    public BiliMusicSource(BiliMusicExtractor extractor, MusicConfig config) {
        if (extractor == null) throw new IllegalArgumentException("Extractor must not be null");
        this.extractor = extractor;
        this.config = config != null ? config : new MusicConfig();
    }

    @Override
    public String getSourceId() {
        return BiliTrack.SOURCE_BILI;
    }

    @Override
    public String getSourceName() {
        return "哔哩哔哩音乐";
    }

    @Override
    public boolean isAvailable() {
        return config.isBiliEnabled();
    }

    public BiliMusicExtractor getExtractor() {
        return extractor;
    }

    @Override
    public List<BiliTrack> search(String keyword, int limit) throws IOException {
        if (!isAvailable() || keyword == null || keyword.trim().isEmpty()) {
            return Collections.emptyList();
        }
        return extractor.search(keyword, limit);
    }

    @Override
    public BiliTrack resolve(BiliTrack track) throws IOException {
        if (track == null) return null;
        return extractor.resolveTrack(track);
    }
}
