package com.xiaobai.bilimusic;

import java.util.List;

/**
 * Common interface for all music sources (Local, BiliMusic, Navidrome, NetEase, QQ Music).
 * Strictly compatible with Android 4.4 (API 19) and Java 7.
 */
public interface IMusicSource {
    /** Returns unique string identifier for this source (e.g. "local", "bilibili", "navidrome", "netease", "qqmusic") */
    String getSourceId();

    /** Returns human-readable source name (e.g. "本地曲库", "哔哩哔哩音乐", "Navidrome私有库", "网易云音乐", "QQ音乐") */
    String getSourceName();

    /** Indicates whether this source is active, enabled, and ready to accept queries */
    boolean isAvailable();

    /** Searches for candidate tracks matching the keyword */
    List<BiliTrack> search(String keyword, int limit) throws Exception;

    /** Resolves playable audio stream URL for a candidate track */
    BiliTrack resolve(BiliTrack track) throws Exception;
}
