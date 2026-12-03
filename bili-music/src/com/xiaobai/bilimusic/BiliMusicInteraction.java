package com.xiaobai.bilimusic;

import com.xiaobai.module.LocalProtocol;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Facial expression and head motion interaction manager for music and story lifecycles.
 *
 * Adheres to robot safety constraints:
 * - Start playback: 104 (Happy) or 137 (Playful) expression, with the bounded gentle_sway motion cue.
 * - Playing: Maintains facial expression, drives audio visualizer/sound wave.
 * - Stop / Completion: Restores 102 (Standby) or 101 (Blink), triggers turn_center (Level 2 calibration center).
 * - Errors: Emits 120 (Puzzled), safely returns head to center.
 *
 * Fully compatible with Android 4.4 (API 19) and Java 7.
 */
public final class BiliMusicInteraction {
    public static final int STATE_IDLE = 0;
    public static final int STATE_SEARCHING = 1;
    public static final int STATE_PREPARING = 2;
    public static final int STATE_PLAYING = 3;
    public static final int STATE_PAUSED = 4;
    public static final int STATE_RESUMED = 5;
    public static final int STATE_COMPLETED = 6;
    public static final int STATE_STOPPED = 7;
    public static final int STATE_ERROR = 8;

    /**
     * Immutable interaction scene payload emitted on state transitions.
     */
    public static final class InteractionScene {
        public final long generation;
        public final int state;
        public final int face;
        public final String motionCue;
        public final String turnAction;
        public final boolean visualizerActive;
        public final String message;

        public InteractionScene(long generation, int state, int face,
                                String motionCue, String turnAction,
                                boolean visualizerActive, String message) {
            if (!LocalProtocol.face(face)) {
                throw new IllegalArgumentException("Invalid expression code: " + face);
            }
            this.generation = generation;
            this.state = state;
            this.face = face;
            this.motionCue = motionCue != null ? motionCue : BiliMusicContract.MOTION_HOLD;
            this.turnAction = turnAction;
            this.visualizerActive = visualizerActive;
            this.message = message != null ? message : "";
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("generation", generation);
                obj.put("state", state);
                obj.put("face", face);
                obj.put("motion_cue", motionCue);
                if (turnAction != null) {
                    obj.put("turn_action", turnAction);
                }
                obj.put("visualizer_active", visualizerActive);
                obj.put("message", message);
            } catch (JSONException ignored) { }
            return obj;
        }

        @Override
        public String toString() {
            return "Scene{gen=" + generation + ", state=" + state + ", face=" + face +
                    ", motion='" + motionCue + '\'' + ", turn='" + turnAction + '\'' +
                    ", visualizer=" + visualizerActive + '}';
        }
    }

    public interface Listener {
        void onInteraction(InteractionScene scene);
    }

    private final List<Listener> listeners = new ArrayList<Listener>();
    private long currentGeneration = 0;
    private int currentState = STATE_IDLE;
    private int selectedFace = BiliMusicContract.FACE_STANDBY;
    private InteractionScene lastScene;

    public synchronized void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public synchronized void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public synchronized InteractionScene getLastScene() {
        return lastScene;
    }

    public synchronized int getCurrentState() {
        return currentState;
    }

    public synchronized long getCurrentGeneration() {
        return currentGeneration;
    }

    /**
     * Triggered when searching for music.
     */
    public synchronized InteractionScene onSearchStart(long generation, String keyword) {
        advanceGeneration(generation);
        currentState = STATE_SEARCHING;
        selectedFace = BiliMusicContract.FACE_THINK; // 141 (思考/正在搜索)
        InteractionScene scene = new InteractionScene(
                currentGeneration,
                STATE_SEARCHING,
                selectedFace,
                BiliMusicContract.MOTION_HOLD,
                null,
                false,
                "正在搜索: " + (keyword != null ? keyword : "")
        );
        dispatch(scene);
        return scene;
    }

    /**
     * Triggered when music starts playing.
     * Selects face 104 (Happy) or 137 (Playful) and the bounded gentle_sway motion cue.
     */
    public synchronized InteractionScene onPlaybackStart(long generation, BiliTrack track) {
        advanceGeneration(generation);
        currentState = STATE_PLAYING;
        selectedFace = selectPlaybackFace(track);
        String motion = selectPlaybackMotion(track);
        InteractionScene scene = new InteractionScene(
                currentGeneration,
                STATE_PLAYING,
                selectedFace,
                motion,
                null,
                true,
                track != null ? track.title : "开始播放"
        );
        dispatch(scene);
        return scene;
    }

    /**
     * Triggered during active playback to maintain expression and sound wave.
     */
    public synchronized InteractionScene onPlayingTick(long generation, long positionSec) {
        if (generation != currentGeneration || currentState != STATE_PLAYING) {
            return null;
        }
        InteractionScene scene = new InteractionScene(
                currentGeneration,
                STATE_PLAYING,
                selectedFace,
                BiliMusicContract.MOTION_GENTLE_SWAY,
                null,
                true,
                "播放中 " + BiliTrack.formatDuration(positionSec)
        );
        dispatch(scene);
        return scene;
    }

    /**
     * Triggered when playback is paused.
     */
    public synchronized InteractionScene onPause(long generation) {
        if (generation != currentGeneration) return null;
        currentState = STATE_PAUSED;
        InteractionScene scene = new InteractionScene(
                currentGeneration,
                STATE_PAUSED,
                BiliMusicContract.FACE_STANDBY, // 102 待机
                BiliMusicContract.MOTION_HOLD,
                null,
                false,
                "暂停播放"
        );
        dispatch(scene);
        return scene;
    }

    /**
     * Triggered when playback is resumed.
     */
    public synchronized InteractionScene onResume(long generation) {
        if (generation != currentGeneration) return null;
        currentState = STATE_RESUMED;
        InteractionScene scene = new InteractionScene(
                currentGeneration,
                STATE_RESUMED,
                selectedFace, // Restore 104 or 137
                BiliMusicContract.MOTION_GENTLE_SWAY,
                null,
                true,
                "恢复播放"
        );
        dispatch(scene);
        currentState = STATE_PLAYING;
        return scene;
    }

    /**
     * Triggered when playback finishes normally.
     * Restores face (101 Blink / 102 Standby) and safely recenters head (turn_center).
     */
    public synchronized InteractionScene onPlaybackCompleted(long generation) {
        if (generation != currentGeneration) return null;
        currentState = STATE_COMPLETED;
        InteractionScene scene = new InteractionScene(
                currentGeneration,
                STATE_COMPLETED,
                BiliMusicContract.FACE_BLINK, // 101 眨眼
                BiliMusicContract.MOTION_TURN_CENTER,
                BiliMusicContract.MOTION_TURN_CENTER, // Safe return to center
                false,
                "播放完成"
        );
        dispatch(scene);
        selectedFace = BiliMusicContract.FACE_STANDBY;
        currentState = STATE_IDLE;
        return scene;
    }

    /**
     * Triggered when playback is explicitly stopped or cancelled.
     * Restores face 102 (Standby) and safely recenters head (turn_center).
     */
    public synchronized InteractionScene onPlaybackStopped(long generation) {
        advanceGeneration(generation);
        currentState = STATE_STOPPED;
        InteractionScene scene = new InteractionScene(
                currentGeneration,
                STATE_STOPPED,
                BiliMusicContract.FACE_STANDBY, // 102 待机
                BiliMusicContract.MOTION_TURN_CENTER,
                BiliMusicContract.MOTION_TURN_CENTER, // Safe return to center
                false,
                "停止播放"
        );
        dispatch(scene);
        selectedFace = BiliMusicContract.FACE_STANDBY;
        currentState = STATE_IDLE;
        return scene;
    }

    /**
     * Triggered on error (e.g. search failure, network error, stream invalid).
     * Emits 120 (Puzzled), turns head safely to center, then returns to standby.
     */
    public synchronized InteractionScene onError(long generation, int errorCode, String reason) {
        advanceGeneration(generation);
        currentState = STATE_ERROR;
        InteractionScene scene = new InteractionScene(
                currentGeneration,
                STATE_ERROR,
                BiliMusicContract.FACE_PUZZLED, // 120 困惑
                BiliMusicContract.MOTION_TURN_CENTER,
                BiliMusicContract.MOTION_TURN_CENTER,
                false,
                "播放异常: " + (reason != null ? reason : ("code=" + errorCode))
        );
        dispatch(scene);
        selectedFace = BiliMusicContract.FACE_STANDBY;
        currentState = STATE_IDLE;
        return scene;
    }

    /**
     * Selects appropriate facial expression for the track.
     * Rules:
     * - Energetic/rock/dance/humorous -> 137 (Playful / SQUINT)
     * - Happy/classic/pop/default -> 104 (Happy / SMILE_START)
     */
    public static int selectPlaybackFace(BiliTrack track) {
        if (track == null || track.title == null) {
            return BiliMusicContract.FACE_HAPPY;
        }
        String title = track.title.toLowerCase(Locale.ROOT);
        if (title.contains("搞笑") || title.contains("鬼畜") || title.contains("神曲")
                || title.contains("调皮") || title.contains("摇滚") || title.contains("说唱")
                || title.contains("欢快") || title.contains("跳舞") || title.contains("可爱")) {
            return BiliMusicContract.FACE_PLAYFUL; // 137
        }
        return BiliMusicContract.FACE_HAPPY; // 104
    }

    /**
     * Selects initial motion cue. Every cue must stay inside the hardware
     * gate whitelist; dance/rhythm titles get the bounded sway plus the
     * playful face (2026-11-11: turn_interactive was rejected by the gate
     * and would have suppressed face display).
     */
    public static String selectPlaybackMotion(BiliTrack track) {
        return BiliMusicContract.MOTION_GENTLE_SWAY;
    }

    private void advanceGeneration(long generation) {
        if (generation >= currentGeneration) {
            currentGeneration = generation;
        } else {
            currentGeneration++;
        }
    }

    private void dispatch(InteractionScene scene) {
        lastScene = scene;
        for (Listener l : listeners) {
            try {
                l.onInteraction(scene);
            } catch (Throwable ignored) { }
        }
    }
}
