package com.xiaobai.bilimusic;

import java.io.IOException;
import java.util.List;

/**
 * Unified music management facade.
 * Provides single entry point for multi-source search, priority waterfall resolution,
 * local proxy streaming, and dynamic configuration.
 * Fully compatible with Android 4.4 (API 19) and Java 7.
 */
public final class UnifiedMusicManager {
    private final MusicConfig config;
    private final BiliStreamProxy streamProxy;
    private final BiliMusicExtractor extractor;
    private final MusicSourceRouter router;

    public UnifiedMusicManager() {
        this(MusicConfig.loadDefault());
    }

    public UnifiedMusicManager(MusicConfig config) {
        this(config, new BiliStreamProxy(), new BiliMusicExtractor());
    }

    public UnifiedMusicManager(MusicConfig config, BiliStreamProxy streamProxy, BiliMusicExtractor extractor) {
        this.config = config != null ? config : new MusicConfig();
        this.streamProxy = streamProxy != null ? streamProxy : new BiliStreamProxy();
        this.extractor = extractor != null ? extractor : new BiliMusicExtractor();
        this.router = new MusicSourceRouter(this.config, this.extractor, this.streamProxy);
    }

    public UnifiedMusicManager(MusicSourceRouter router, MusicConfig config, BiliStreamProxy streamProxy) {
        this.router = router;
        this.config = config != null ? config : new MusicConfig();
        this.streamProxy = streamProxy;
        this.extractor = new BiliMusicExtractor();
    }

    public synchronized void start() throws IOException {
        if (streamProxy != null && !streamProxy.isRunning()) {
            streamProxy.start();
        }
    }

    public synchronized void stop() {
        if (streamProxy != null && streamProxy.isRunning()) {
            streamProxy.stop();
        }
    }

    public MusicSourceRouter getRouter() {
        return router;
    }

    public MusicConfig getConfig() {
        return config;
    }

    public BiliStreamProxy getStreamProxy() {
        return streamProxy;
    }

    public BiliMusicExtractor getExtractor() {
        return extractor;
    }

    /**
     * Unified search and resolve entry point with waterfall cascade.
     */
    public List<BiliTrack> searchAndResolve(String keyword, int limit) {
        return router.searchAndResolve(keyword, limit);
    }
}
