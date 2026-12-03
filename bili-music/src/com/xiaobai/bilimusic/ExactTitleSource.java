package com.xiaobai.bilimusic;

import java.util.List;

/**
 * Optional exact-title request hook for sources that can select one named song.
 * Declared separately from IMusicSource to keep legacy provider classes unchanged.
 */
public interface ExactTitleSource {
    List<BiliTrack> searchExact(String keyword, int limit) throws Exception;
}
