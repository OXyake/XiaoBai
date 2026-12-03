package com.xiaobai.bilimusic;

import java.io.IOException;
import java.util.List;

/** Optional server-side random selection; never emulate it with a title search. */
public interface RandomMusicSource {
    List<BiliTrack> random(int limit) throws IOException;
}
