package com.xiaobai.core;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.SystemClock;
import android.util.Log;

/** Drains the physical mic; no raw-audio storage or network transport. */
public final class MicCapture implements Runnable {
    public interface Listener {
        boolean suppressMic();
        boolean mediaPlaying();
        void segment(short[] samples);
        void duck(boolean value);
        void micStatus(boolean ready);
    }
    /** Real capture supplies immutable metadata; Listener is kept for host/injection adapters. */
    public interface EpochListener extends Listener {
        long captureEpoch();
        void segment(short[] samples, long epoch, long endedAt);
        void duck(boolean value, long epoch);
    }
    /** Optional cue, once per false-to-true VAD transition; never per frame. */
    public interface AttentionListener extends Listener {
        void attentionOnset(long epoch, long at);
    }
    /**
     * 流式识别用：说话期间把采集到的每一帧实时交出（不落盘、不经网络）。
     * 独立接口 + instanceof 判定，老实现者无需改动。
     */
    public interface ChunkListener extends Listener {
        void chunk(short[] frame, int count, long epoch);
    }

    /** Continuous PCM tap: every accepted frame, speech or silence. Wake word needs silence too. */
    public interface FrameListener extends Listener {
        /** @param suppressed true while our own output is playing, so the callee can keep
         *  feeding the wake detector but must not let self-echo into VAD or pre-roll. */
        void frame(short[] buffer, int count, boolean suppressed);
    }
    private long captureEpoch() { return listener instanceof EpochListener ? ((EpochListener)listener).captureEpoch() : 0; }
    private void duck(boolean value, long epoch) {
        if (listener instanceof EpochListener) ((EpochListener)listener).duck(value, epoch);
        else listener.duck(value);
    }
    private final Listener listener;
    private volatile boolean running;
    private volatile AudioRecord recorder;
    private Thread thread;
    /** Published for the wake detector so it can tell whether VAD already has this speech. */
    public volatile boolean speaking;
    private long generation;
    private final MicFrameStats frameStats = new MicFrameStats(SystemClock.elapsedRealtime());

    private void logFrameStats(long now) {
        // Diagnostics never feed capture policy; a logging failure stays observational.
        try {
            String diagnostic = frameStats.poll(now);
            if (diagnostic != null) Log.i("XiaobaiCore", diagnostic);
        } catch (RuntimeException ignored) { }
    }

    private long stereoLoggedAt;
    /** Inter-channel level and best correlation lag; tells us whether DOA is possible. */
    private void logStereo(short[] interleaved, int frames, long now) {
        if (now - stereoLoggedAt < 1000L || frames < 96) return;
        stereoLoggedAt = now;
        long energyL = 0, energyR = 0;
        for (int i = 0; i < frames; i++) {
            long l = interleaved[i * 2], r = interleaved[i * 2 + 1];
            energyL += l * l; energyR += r * r;
        }
        int limit = Math.min(24, frames / 4);
        int bestLag = 0; double best = -2.0;
        for (int lag = -limit; lag <= limit; lag++) {
            double dot = 0, dl = 0, dr = 0;
            for (int i = limit; i < frames - limit; i++) {
                double a = interleaved[i * 2], b = interleaved[(i + lag) * 2 + 1];
                dot += a * b; dl += a * a; dr += b * b;
            }
            double corr = dot / Math.sqrt(dl * dr + 1.0);
            if (corr > best) { best = corr; bestLag = lag; }
        }
        Log.i("XiaobaiCore", "STEREO rmsL=" + (int)Math.sqrt(energyL / frames)
                + " rmsR=" + (int)Math.sqrt(energyR / frames)
                + " lag=" + bestLag + " corr=" + (int)(best * 100));
    }

    public MicCapture(Listener listener) { this.listener = listener; }
    public synchronized void start() {
        if (running) return;
        running = true; generation++;
        launch();
    }
    public synchronized void stop() {
        running = false; generation++;
        AudioRecord current = recorder;
        if (current != null) try { current.stop(); } catch (RuntimeException ignored) { }
        if (thread != null) thread.interrupt();
    }
    private void launch() {
        if (thread != null) return;
        thread = new Thread(this, "CoreMicrophone"); thread.start();
    }
    private synchronized boolean current(long token) { return running && token == generation; }
    @Override public void run() {
        final long token;
        synchronized (this) {
            if (Thread.currentThread() != thread) return;
            token = generation;
        }
        try {
            while (current(token)) {
                session(token);
                if (current(token)) SystemClock.sleep(250);
            }
        } finally {
            synchronized (this) {
                thread = null;
                // A restart waits for the old recorder's release, not a UI-thread join.
                if (running) launch();
            }
        }
    }
    private void session(long token) {
        AudioRecord current = null;
        long vadEpoch = captureEpoch();
        try {
            int size = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            if (size <= 0) throw new IllegalStateException("Microphone format rejected");
            // Marker-file A/B: VOICE_COMMUNICATION asks the codec for its echo-cancelled
            // capture path, which is the only way to hear a wake word over loud media.
            // Not all KitKat HALs implement it, so it stays opt-in until measured.
            int source = MediaRecorder.AudioSource.MIC;
            if (new java.io.File("/data/local/tmp/mic_aec").exists())
                source = MediaRecorder.AudioSource.VOICE_COMMUNICATION;
            boolean stereo = new java.io.File("/data/local/tmp/mic_stereo").exists();
            int channelConfig = stereo ? AudioFormat.CHANNEL_IN_STEREO : AudioFormat.CHANNEL_IN_MONO;
            current = new AudioRecord(source, 16000,
                    channelConfig, AudioFormat.ENCODING_PCM_16BIT, Math.max(8192, size * 4));
            Log.i("XiaobaiCore", "MIC_SOURCE source=" + source + " stereo=" + stereo);
            synchronized (this) {
                if (!current(token)) return;
                recorder = current;
                if (current.getState() != AudioRecord.STATE_INITIALIZED)
                    throw new IllegalStateException("Microphone initialization failed");
                current.startRecording();
            }
            listener.micStatus(true);
            PcmVad vad = new PcmVad(); short[] frame = new short[512]; int errors = 0; int talkStreak = 0;
            // DOA probe: the codec advertises 2 capture channels. When the marker exists we
            // read interleaved stereo, keep the left channel for the normal pipeline, and
            // log inter-channel level/lag so we can tell whether the two mics are really
            // separate. Without separate channels directional turning is impossible.
            boolean stereoRead = new java.io.File("/data/local/tmp/mic_stereo").exists();
            short[] stereoRaw = stereoRead ? new short[1024] : frame;
            while (current(token)) {
                // Stamp before blocking read, never relabel pre-cancel PCM at enqueue.
                long readEpoch = captureEpoch();
                if (readEpoch != vadEpoch) { duck(false, vadEpoch); vad.reset(); vadEpoch = readEpoch; }
                int n = current.read(stereoRaw, 0, stereoRaw.length);
                if (stereoRead && n > 1) {
                    int frames = n / 2;
                    for (int i = 0; i < frames; i++) frame[i] = stereoRaw[i * 2];
                    logStereo(stereoRaw, frames, SystemClock.elapsedRealtime());
                    n = frames;
                } else if (stereoRead) {
                    n = 0;
                }
                long endedAt = SystemClock.elapsedRealtime();
                if (!current(token)) break;
                frameStats.read(frame, n);
                if (captureEpoch() != readEpoch) {
                    frameStats.epochDropped();
                    java.util.Arrays.fill(frame, (short)0); duck(false, vadEpoch); vad.reset();
                    vadEpoch = captureEpoch(); logFrameStats(endedAt); continue;
                }
                if (n <= 0) {
                    logFrameStats(endedAt);
                    if (++errors >= 10) throw new IllegalStateException("Microphone read failed");
                    SystemClock.sleep(20); continue;
                }
                errors = 0;
                // Tap before the suppression gate: barge-in needs the wake word heard
                // while we are speaking, which is exactly when the gate is closed.
                boolean suppressed = listener.suppressMic();
                if (listener instanceof FrameListener)
                    ((FrameListener)listener).frame(frame, n, suppressed);
                if (suppressed) {
                    speaking = false;
                    frameStats.suppressed();
                    duck(false, vadEpoch); vad.reset(); logFrameStats(endedAt); continue;
                }
                boolean prior = vad.talking();
                short[] speech = vad.accept(frame, n, listener.mediaPlaying());
                talkStreak = vad.talking() ? talkStreak + 1 : 0;
                speaking = vad.talking();
                if (!prior && vad.talking() && listener instanceof AttentionListener)
                    ((AttentionListener)listener).attentionOnset(vadEpoch, endedAt);
                // 边说边传：说话期间的每一帧实时交给流式识别（先于静音收尾）。
                if (vad.talking() && listener instanceof ChunkListener)
                    ((ChunkListener)listener).chunk(frame, n, vadEpoch);
                // Require ~6 frames (~190ms) of sustained speech before ducking so a
                // single blip (or one word of self-echo) does not pump the volume.
                if (talkStreak == 6 && listener.mediaPlaying()) duck(true, vadEpoch);
                if (speech != null) {
                    if (listener instanceof EpochListener)
                        ((EpochListener)listener).segment(speech, vadEpoch, endedAt);
                    else listener.segment(speech);
                }
                // Transfer VAD ownership only after the decoder has taken the segment.
                if (prior && !vad.talking()) duck(false, vadEpoch);
                logFrameStats(endedAt);
            }
        } catch (RuntimeException e) { if (current(token)) listener.micStatus(false); }
        finally {
            recorder = null;
            if (current != null) {
                try { current.stop(); } catch (RuntimeException ignored) { }
                try { current.release(); } catch (RuntimeException ignored) { }
            }
            duck(false, vadEpoch);
        }
    }
}
