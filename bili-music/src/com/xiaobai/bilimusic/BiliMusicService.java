package com.xiaobai.bilimusic;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import android.os.RemoteException;
import com.xiaobai.module.IMusicEvents;
import com.xiaobai.module.IMusicModule;
import org.json.JSONObject;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Android Service for unified multi-source music resolution and local proxy streaming.
 * Coordinates priority waterfall: Local -> BiliMusic -> Navidrome -> NetEase -> QQ Music.
 * Handles facial expressions and head motion cues during music playback lifecycle.
 * Fully compatible with Android 4.4 (API 19) and Java 7.
 */
public final class BiliMusicService extends Service {
    private static final String TAG = "BiliMusicService";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(
            2, 4, 30L, TimeUnit.SECONDS, new ArrayBlockingQueue<Runnable>(16)
    );

    private MusicConfig config;
    private BiliMusicExtractor extractor;
    private BiliStreamProxy streamProxy;
    private BiliMusicInteraction interaction;
    private MusicSourceRouter router;
    private boolean isDestroyed;

    private final IBinder binder = new LocalBinder(this);
    private final Map<String, Future<?>> activeQueries = new ConcurrentHashMap<String, Future<?>>();

    public static final class LocalBinder extends IMusicModule.Stub {
        private final BiliMusicService service;
        public LocalBinder(BiliMusicService service) {
            this.service = service;
        }
        public BiliMusicService getService() {
            return service;
        }
        @Override
        public int protocolVersion() {
            return BiliMusicContract.VERSION;
        }
        @Override
        public boolean query(String requestId, String keyword, int limit, IMusicEvents events) {
            return service.submitQuery(requestId, keyword, limit, events);
        }
        @Override
        public void cancel(String requestId) {
            service.cancelQuery(requestId);
        }
    }

    private static final class InteractionBridge implements BiliMusicInteraction.Listener {
        private final BiliMusicService service;
        InteractionBridge(BiliMusicService service) {
            this.service = service;
        }
        @Override
        public void onInteraction(BiliMusicInteraction.InteractionScene scene) {
            service.dispatchInteractionBroadcast(scene);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Log.i(TAG, "Creating BiliMusicService with multi-source waterfall routing...");

        config = MusicConfig.loadDefault();
        extractor = new BiliMusicExtractor();
        interaction = new BiliMusicInteraction();

        // Start local streaming proxy on 127.0.0.1
        streamProxy = new BiliStreamProxy();
        try {
            streamProxy.start();
            Log.i(TAG, "BiliStreamProxy started on port: " + streamProxy.getPort());
        } catch (IOException e) {
            Log.e(TAG, "Failed to start BiliStreamProxy: " + e.getMessage());
        }

        // Initialize priority waterfall router
        router = new MusicSourceRouter(config, extractor, streamProxy);

        // Listen for interaction events and emit broadcasts to robot face/motion bus
        interaction.addListener(new InteractionBridge(this));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && BiliMusicContract.ACTION.equals(intent.getAction())) {
            handleIntentCommand(intent);
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        if (intent != null && BiliMusicContract.ACTION.equals(intent.getAction())) {
            return binder;
        }
        return null;
    }

    @Override
    public void onDestroy() {
        isDestroyed = true;
        Log.i(TAG, "Destroying BiliMusicService...");
        executor.shutdownNow();
        if (streamProxy != null) {
            streamProxy.stop();
            streamProxy = null;
        }
        super.onDestroy();
    }

    public MusicConfig getConfig() {
        return config;
    }

    public MusicSourceRouter getRouter() {
        return router;
    }

    public BiliMusicExtractor getExtractor() {
        return extractor;
    }

    public BiliStreamProxy getStreamProxy() {
        return streamProxy;
    }

    public BiliMusicInteraction getInteraction() {
        return interaction;
    }

    public boolean submitQuery(final String requestId, final String keyword, final int limit, final IMusicEvents events) {
        if (isDestroyed || requestId == null || keyword == null || events == null) return false;
        final long generation = System.currentTimeMillis();
        interaction.onSearchStart(generation, keyword);
        try {
            Future<?> future = executor.submit(new QueryTask(this, requestId, keyword, limit, events, generation));
            activeQueries.put(requestId, future);
            return true;
        } catch (RejectedExecutionException e) {
            return false;
        }
    }

    private static final class QueryTask implements Runnable {
        private final BiliMusicService service;
        private final String requestId;
        private final String keyword;
        private final int limit;
        private final IMusicEvents events;
        private final long generation;

        QueryTask(BiliMusicService service, String requestId, String keyword, int limit,
                  IMusicEvents events, long generation) {
            this.service = service;
            this.requestId = requestId;
            this.keyword = keyword;
            this.limit = limit;
            this.events = events;
            this.generation = generation;
        }

        @Override
        public void run() {
            try {
                List<BiliTrack> results = service.router.searchAndResolve(keyword, limit > 0 ? limit : 5);
                if (results == null || results.isEmpty()) {
                    service.interaction.onError(generation, BiliMusicContract.STATUS_NOT_FOUND, "未找到歌曲");
                    JSONObject err = new JSONObject();
                    err.put("version", BiliMusicContract.VERSION);
                    err.put("ok", false);
                    err.put("status", BiliMusicContract.STATUS_NOT_FOUND);
                    // The query can contain an invalid bookmark or pasted credentials.
                    err.put("message", "未找到歌曲");
                    try { events.onResult(requestId, err.toString()); } catch (RemoteException ignored) {}
                    return;
                }
                BiliTrack top = results.get(0);
                String playUrl = (top.proxyUrl != null && !top.proxyUrl.isEmpty()) ? top.proxyUrl : top.streamUrl;
                if (playUrl == null || playUrl.isEmpty()) {
                    service.interaction.onError(generation, BiliMusicContract.STATUS_PARSE_ERROR, "无法解析音频流");
                    JSONObject err = new JSONObject();
                    err.put("version", BiliMusicContract.VERSION);
                    err.put("ok", false);
                    err.put("status", BiliMusicContract.STATUS_PARSE_ERROR);
                    err.put("message", "无法解析音频流");
                    try { events.onResult(requestId, err.toString()); } catch (RemoteException ignored) {}
                    return;
                }
                service.interaction.onPlaybackStart(generation, top);
                JSONObject ok = new JSONObject();
                ok.put("version", BiliMusicContract.VERSION);
                ok.put("ok", true);
                ok.put("status", BiliMusicContract.STATUS_SUCCESS);
                JSONObject trackJson = top.toJson();
                trackJson.put("playable_url", playUrl);
                ok.put("track", trackJson);
                try { events.onResult(requestId, ok.toString()); } catch (RemoteException ignored) {}
            } catch (Exception e) {
                service.interaction.onError(generation, BiliMusicContract.STATUS_NETWORK_ERROR, e.getMessage());
                try {
                    JSONObject err = new JSONObject();
                    err.put("version", BiliMusicContract.VERSION);
                    err.put("ok", false);
                    err.put("status", BiliMusicContract.STATUS_NETWORK_ERROR);
                    err.put("message", e.getMessage() != null ? e.getMessage() : "点歌网络异常");
                    events.onResult(requestId, err.toString());
                } catch (Exception ignored) {}
            } finally {
                service.activeQueries.remove(requestId);
            }
        }
    }

    public void cancelQuery(String requestId) {
        if (requestId == null) return;
        Future<?> f = activeQueries.remove(requestId);
        if (f != null) {
            f.cancel(true);
        }
    }

    public interface Callback {
        void onSuccess(BiliTrack track);
        void onError(int code, String message);
    }

    /**
     * Executes async search and resolves the top result's audio stream using priority waterfall.
     */
    public void searchAsync(String keyword, int limit, long generation, Callback callback) {
        searchAsync(null, keyword, limit, generation, callback);
    }

    public void searchAsync(String sourceId, String keyword, int limit, long generation, Callback callback) {
        if (isDestroyed) {
            if (callback != null) callback.onError(BiliMusicContract.STATUS_NOT_FOUND, "Service destroyed");
            return;
        }
        interaction.onSearchStart(generation, keyword);
        executor.execute(new SearchTask(this, sourceId, keyword, limit, generation, callback));
    }

    private static final class SearchTask implements Runnable {
        private final BiliMusicService service;
        private final String keyword;
        private final int limit;
        private final long generation;
        private final Callback callback;

        private final String sourceId;

        SearchTask(BiliMusicService service, String sourceId, String keyword, int limit, long generation, Callback callback) {
            this.service = service;
            this.sourceId = sourceId;
            this.keyword = keyword;
            this.limit = limit;
            this.generation = generation;
            this.callback = callback;
        }

        @Override
        public void run() {
            try {
                // Waterfall cascade: Local -> Bilibili -> Navidrome -> NetEase -> QQ Music
                List<BiliTrack> results = sourceId == null
                        ? service.router.searchAndResolve(keyword, limit)
                        : service.router.searchSource(sourceId, keyword, limit);
                if (results == null || results.isEmpty()) {
                    service.mainHandler.post(new ErrorPoster(service, generation, callback,
                            BiliMusicContract.STATUS_NOT_FOUND, "未找到歌曲"));
                    return;
                }

                // Top track is already resolved and stream URL prepared
                BiliTrack readyTrack = results.get(0);
                if (readyTrack != null && readyTrack.streamUrl != null && !readyTrack.streamUrl.isEmpty()) {
                    service.mainHandler.post(new SuccessPoster(service, generation, callback, readyTrack));
                } else {
                    service.mainHandler.post(new ErrorPoster(service, generation, callback,
                            BiliMusicContract.STATUS_PARSE_ERROR, "无法解析音频流"));
                }
            } catch (Exception e) {
                service.mainHandler.post(new ErrorPoster(service, generation, callback,
                        BiliMusicContract.STATUS_NETWORK_ERROR, e.getMessage()));
            }
        }
    }

    private static final class SuccessPoster implements Runnable {
        private final BiliMusicService service;
        private final long generation;
        private final Callback callback;
        private final BiliTrack track;

        SuccessPoster(BiliMusicService service, long generation, Callback callback, BiliTrack track) {
            this.service = service;
            this.generation = generation;
            this.callback = callback;
            this.track = track;
        }

        @Override
        public void run() {
            service.interaction.onPlaybackStart(generation, track);
            if (callback != null) callback.onSuccess(track);
        }
    }

    private static final class ErrorPoster implements Runnable {
        private final BiliMusicService service;
        private final long generation;
        private final Callback callback;
        private final int code;
        private final String message;

        ErrorPoster(BiliMusicService service, long generation, Callback callback, int code, String message) {
            this.service = service;
            this.generation = generation;
            this.callback = callback;
            this.code = code;
            this.message = message;
        }

        @Override
        public void run() {
            service.interaction.onError(generation, code, message);
            if (callback != null) callback.onError(code, message);
        }
    }

    private void handleIntentCommand(Intent intent) {
        int op = intent.getIntExtra(BiliMusicContract.KEY_OP, 0);
        long generation = intent.getLongExtra(BiliMusicContract.KEY_GENERATION, 0);
        if (op == BiliMusicContract.OP_SEARCH) {
            String keyword = intent.getStringExtra(BiliMusicContract.KEY_KEYWORD);
            searchAsync(keyword, 5, generation, null);
        } else if (op == BiliMusicContract.OP_SEARCH_SOURCE) {
            String source = intent.getStringExtra(BiliMusicContract.KEY_SOURCE);
            searchAsync(source == null ? "" : source, intent.getStringExtra(BiliMusicContract.KEY_KEYWORD), 5, generation, null);
        } else if (op == BiliMusicContract.OP_INTERACTION) {
            int state = intent.getIntExtra("state", -1);
            if (state == BiliMusicInteraction.STATE_PAUSED) {
                interaction.onPause(generation);
            } else if (state == BiliMusicInteraction.STATE_RESUMED) {
                interaction.onResume(generation);
            } else if (state == BiliMusicInteraction.STATE_COMPLETED) {
                interaction.onPlaybackCompleted(generation);
            } else if (state == BiliMusicInteraction.STATE_STOPPED) {
                interaction.onPlaybackStopped(generation);
            }
        }
    }

    /**
     * Dispatches visual/motion broadcast cues to the robot system.
     * Note: Raw com.gowild.action.face_gif directly from background services triggers
     * legacy vendor ActivityManager task-killing of com.xiaobai.core.
     * Cues are recorded on the interaction state and consumed via LocalProtocol / AIDL.
     */
    private void dispatchInteractionBroadcast(BiliMusicInteraction.InteractionScene scene) {
        // Safe logging only; hardware module owns physical display & motion dispatch
        Log.d(TAG, "Interaction cue: face=" + scene.face + " motion=" + scene.motionCue);
    }
}
