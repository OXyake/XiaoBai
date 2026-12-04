package com.xiaobai.player;

import android.content.Intent;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import com.xiaobai.module.LocalModuleService;
import com.xiaobai.module.LocalProtocol;

/** A single signed Binder session owns every output and its controls. */
public final class LocalAudioService extends LocalModuleService
        implements LocalPlaybackEngine.Events, LocalSpeech.Callback {
    private LocalPlaybackEngine engine;
    private LocalSpeech speech;
    private Bundle active, control, speechReq;
    private long lastOutputGeneration;
    private volatile String lastSnapshot = "{}";
    private int level = 6;
    private boolean destroyed;
    private final Runnable statusTick = new StatusTick(this);
    private static final class StatusTick implements Runnable {
        final LocalAudioService owner;
        StatusTick(LocalAudioService owner) { this.owner = owner; }
        @Override public void run() {
            if (owner.destroyed) return;
            if (owner.engine != null) owner.engine.saveProgress();
            owner.recordState(); owner.main.postDelayed(this, 500L);
        }
    }

    @Override public void onCreate() {
        super.onCreate(); engine = newEngine(); speech = new LocalSpeech(this, main);
        main.post(statusTick);
    }
    private LocalPlaybackEngine newEngine() {
        return new LocalPlaybackEngine(this, new File(getFilesDir(), "acceptance-mute"));
    }
    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // Legacy action calls cannot bypass the signed session or inject wall-clock generations.
        return START_NOT_STICKY;
    }
    @Override protected String serviceAction() { return LocalProtocol.AUDIO_SERVICE; }
    @Override protected int moduleCapabilities() {
        return LocalProtocol.CAP_PLAY | LocalProtocol.CAP_SPEAK | LocalProtocol.CAP_DUCK
                | LocalProtocol.CAP_STREAM | LocalProtocol.CAP_VOLUME | LocalProtocol.CAP_NAVI_BOOKMARK;
    }
    @Override protected boolean validate(Bundle request, ParcelFileDescriptor audio) {
        int op = request.getInt("op", 0);
        if (request.get("url") != null && op != LocalProtocol.PLAY_STREAM) return false;
        switch (op) {
            case LocalProtocol.PLAY:
                long bytes = request.getLong("bytes", 0);
                return audio != null && bytes > 0 && bytes <= LocalProtocol.MAX_AUDIO_BYTES
                        && audio.getStatSize() == bytes;
            case LocalProtocol.PLAY_STREAM:
                return audio == null && !request.getBoolean("speech")
                        && request.get("text") == null && request.get("bytes") == null
                        && LocalPlaybackEngine.streamCommand(request.getString("url"),
                            request.getString("resume_key"), request.getBoolean("resume"));
            case LocalProtocol.SPEAK:
                String text = request.getString("text");
                return audio == null && text != null && !text.trim().isEmpty() && text.length() <= 512;
            case LocalProtocol.STOP: case LocalProtocol.PAUSE:
            case LocalProtocol.RESUME: case LocalProtocol.DUCK:
                return audio == null;
            case LocalProtocol.VOLUME:
                long promptBytes = request.getLong("bytes", 0);
                return Math.abs(request.getInt("delta", 0)) >= 1
                        && Math.abs(request.getInt("delta", 0)) <= 2
                        && (audio == null ? promptBytes == 0 : promptBytes > 0
                            && promptBytes <= 1024 * 1024 && audio.getStatSize() == promptBytes);
            default: return false;
        }
    }
    private static Bundle metadata(Bundle request) {
        Bundle copy = new Bundle(request);
        copy.remove("url"); copy.remove("text");
        return copy;
    }
    @Override protected void execute(Bundle request, ParcelFileDescriptor audio) {
        long token = request.getLong("generation");
        int op = request.getInt("op");
        // A new sentence or a stop ends any ducked sentence: never let a stale marker
        // swallow the song's own terminal event.
        if (op == LocalProtocol.SPEAK || op == LocalProtocol.STOP) speechReq = null;
        if (op == LocalProtocol.PLAY || op == LocalProtocol.SPEAK || op == LocalProtocol.PLAY_STREAM) {
            if (token <= lastOutputGeneration || token < engine.generation()) {
                publish(request, LocalProtocol.REJECTED, "output_generation_reused"); return;
            }
            // A reply over a running song ducks it and speaks on the second player; the
            // song keeps its token, position and progress, so nothing has to be restarted.
            boolean overMusic = op == LocalProtocol.SPEAK && engine.playingMusic();
            if (!overMusic) { active = null; control = null; speech.cancel(); engine.stop(token); }
            else { speech.cancel(); speechReq = metadata(request); }
            lastOutputGeneration = token;
            if (op == LocalProtocol.PLAY) {
                active = metadata(request);
                engine.bookmark(request.getString("resume_key"), request.getBoolean("resume"));
                engine.play(audio.getFileDescriptor(), request.getLong("bytes"), request.getBoolean("speech"), token);
            }
            else if (op == LocalProtocol.PLAY_STREAM) {
                active = metadata(request);
                engine.playUrl(request.getString("url"), token, request.getString("resume_key"), request.getBoolean("resume"));
            }
            else if (overMusic) {
                engine.duck(true, engine.generation());
                speech.render(request.getString("text"), token, this);
            }
            else {
                active = metadata(request);
                engine.bookmark(null, false);
                speech.render(request.getString("text"), token, this);
            }
        } else if (op == LocalProtocol.STOP) {
            active = null; control = null; speech.cancel(); engine.stop(token);
            publish(request, LocalProtocol.STOPPED, "");
        } else if (op == LocalProtocol.VOLUME) {
            int requestedLevel = Math.max(0, Math.min(10, level + request.getInt("delta")));
            if (!engine.level(requestedLevel)) {
                publish(request, LocalProtocol.FAILED, "digital_gain_failed"); recordState(); return;
            }
            boolean changed = requestedLevel != level;
            level = requestedLevel;
            // Optional cached prompt is owned here, never routed as a replacement PLAY/SPEAK.
            if (changed && audio != null) engine.acknowledge(audio.getFileDescriptor(), request.getLong("bytes"));
            publish(request, LocalProtocol.COMPLETED, "digital_gain_applied");
        } else if (active != null && active.getLong("generation") == token || engine.hasPlayer()) {
            // After a ducked reply the core's generation is newer than the song's; controls
            // still address the audible output, and the event carries the control request.
            long target = active != null && active.getLong("generation") == token ? token : engine.generation();
            if (op == LocalProtocol.PAUSE || op == LocalProtocol.RESUME) {
                control = metadata(request);
                if (op == LocalProtocol.PAUSE) engine.pause(target); else engine.resume(target);
            } else if (op == LocalProtocol.DUCK) engine.duck(request.getBoolean("duck"), target);
        } else publish(request, LocalProtocol.REJECTED, "no_active_output");
        recordState();
    }
    @Override public void event(long token, int state, String reason) {
        recordState();
        // The ducked song keeps `active`; the sentence reports through speechReq.
        if (speechReq != null && speechReq.getLong("generation") == token) {
            Bundle spoken = speechReq;
            boolean terminal = state == LocalProtocol.COMPLETED || state == LocalProtocol.FAILED;
            if (terminal) {
                // Tell the core whether the ducked song survived the sentence: if it ended
                // meanwhile, the core must not take the media ownership back.
                spoken = new Bundle(spoken);
                spoken.putBoolean("media_alive", engine.mediaAlive());
                speechReq = null; speech.cancel();
            }
            publish(spoken, state, reason);
            return;
        }
        if (active == null || active.getLong("generation") != token) return;
        Bundle request = active;
        if (request.getLong("generation") != lastOutputGeneration) {
            // After a ducked reply the core's newest token owns the session; report the
            // song's events under it so pause, stop and completion still match.
            request = new Bundle(request);
            request.putLong("generation", lastOutputGeneration);
        }
        if ((state == LocalProtocol.PAUSED || state == LocalProtocol.RESUMED) && control != null) {
            request = control; control = null;
        }
        boolean terminal = state == LocalProtocol.COMPLETED || state == LocalProtocol.FAILED;
        if (terminal) {
            active = null; control = null;
            // A song ending under a sentence is reported by the sentence's own completion
            // (media_alive=false); publishing both would close the core's token twice.
            if (speechReq != null) {
                // The sentence outlives the song only while its voice player is actually
                // running. If it never started (still synthesizing or already cancelled),
                // report it now; otherwise its completion never arrives and the core waits
                // forever instead of advancing.
                if (engine.hasVoice()) return;
                Bundle spoken = new Bundle(speechReq);
                spoken.putBoolean("media_alive", false);
                speechReq = null;
                speech.cancel();
                publish(spoken, LocalProtocol.COMPLETED, "speech_aborted_by_media_end");
                return;
            }
            speech.cancel();
        }
        // Allowlist numeric fields; neither URL nor synthesized text enters diagnostics.
        Log.i("LocalAudioEvents", "generation=" + request.getLong("generation") + " state=" + state
                + " op=" + request.getInt("op") + " sequence=" + request.getLong("sequence"));
        publish(request, state, reason);
    }
    @Override public void ready(File wav, long token) {
        boolean overMusic = speechReq != null && speechReq.getLong("generation") == token;
        Bundle owner = overMusic ? speechReq : active;
        if (owner == null || owner.getLong("generation") != token
                || owner.getInt("op") != LocalProtocol.SPEAK) { wav.delete(); return; }
        ParcelFileDescriptor fd = null;
        try {
            fd = ParcelFileDescriptor.open(wav, ParcelFileDescriptor.MODE_READ_ONLY);
            if (overMusic) engine.speakOver(fd.getFileDescriptor(), wav.length(), token);
            else engine.play(fd.getFileDescriptor(), wav.length(), true, token);
        } catch (IOException | RuntimeException e) { failed(token); }
        finally { if (fd != null) try { fd.close(); } catch (IOException ignored) { } }
    }
    @Override public void failed(long token) { event(token, LocalProtocol.FAILED, "local_tts_failed"); }
    private void recordState() {
        if (engine == null) return;
        lastSnapshot = engine.snapshot();
        File temp = new File(getFilesDir(), "playback-state.tmp");
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write((lastSnapshot + "\n").getBytes("UTF-8"));
            }
            if (!temp.renameTo(new File(getFilesDir(), "playback-state.json"))) temp.delete();
        } catch (IOException ignored) { temp.delete(); }
    }
    @Override protected void dump(FileDescriptor fd, PrintWriter writer, String[] args) {
        writer.println(lastSnapshot);
    }
    @Override protected void resetOutput() {
        active = null; control = null; speechReq = null; lastOutputGeneration = 0;
        if (speech != null) speech.cancel();
        if (engine != null) { engine.close(); engine = newEngine(); }
        recordState();
    }
    @Override public void onDestroy() { destroyed = true; super.onDestroy(); }
}
