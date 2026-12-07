package com.xiaobai.core;

/** Monotonic-clock, synchronized state shared by the UI, mic and decoder. */
public final class CoreState {
    private long generation;
    /**
     * A module keeps the last token it accepted across our own restarts, so a counter
     * that starts at 0 after every install looks "older" than its gate and the first
     * commands of the session are rejected (observed right after boot:
     * 本地播放器接口状态：command_rejected).  Seeding from the boot clock keeps the
     * counter monotonic across restarts without mixing in wall-clock time.
     */
    public CoreState() { generation = android.os.SystemClock.elapsedRealtime() / 1000L; }
    private long awakeUntil;
    private long cloudSession;
    private long cloudUntil;
    private long dictateUntil;
    /** Only an accepted wake grants cloud ASR; output/followup cannot renew it. */
    public synchronized void acceptWake(long now) { cloudSession++; cloudUntil = now + 18000L; }
    public synchronized long cloudSession(long now) { return now < cloudUntil ? cloudSession : 0L; }
    /**
     * One bounded cloud window per sustained utterance. Without this the first
     * command can never be understood when local ASR misses the wake word,
     * because only a recognized wake used to unlock cloud.
     */
    public synchronized void dictate(long now) {
        if (now < dictateUntil) return;
        cloudSession++;
        dictateUntil = now + DICTATION_MS;
        cloudUntil = Math.max(cloudUntil, dictateUntil);
    }
    public synchronized boolean dictating(long now) { return now < dictateUntil; }
    private long echoUntil;
    /** Wall clock when the last spoken reply finished; used to drop its own echo. */
    private long speechEndedAt;
    private boolean media;
    private boolean speech;
    private boolean paused;
    private boolean failed;
    private boolean outputActive;
    private long outputSince;
    private boolean started;

    public synchronized long generation() { return generation; }
    public synchronized boolean current(long token) { return token == generation; }
    public synchronized boolean active(long now) { return now < awakeUntil; }
    public synchronized boolean media() { return media; }
    public synchronized boolean paused() { return paused; }
    public synchronized boolean failed() { return failed; }
    /** No single reply outlasts this, so a lost "finished" event cannot pin the device awake. */
    static final long OUTPUT_STALE_MS = 60000L;
    public synchronized boolean hasOutput() {
        if (outputActive && android.os.SystemClock.elapsedRealtime() - outputSince > OUTPUT_STALE_MS) {
            outputActive = false;
        }
        return outputActive;
    }

    static final long DICTATION_MS = 12000L;
    /** How long a finished reply keeps the mic open for a bare follow-up sentence. */
    static final long FOLLOWUP_MS = 9000L;

    public synchronized long begin(long now, boolean awake) {
        generation++;
        outputActive = true;
        outputSince = now;
        started = false;
        media = false;
        speech = false;
        paused = false;
        failed = false;
        awakeUntil = awake ? now + 18000L : 0L;
        if (!awake) { cloudUntil = 0L; dictateUntil = 0L; }
        echoUntil = Math.max(echoUntil, now + 250L);
        return generation;
    }

    public synchronized boolean awake(long token, long now) {
        if (token != generation) return false;
        awakeUntil = now + 18000L;
        return true;
    }

    /** Fallback owns output normally but cannot renew the listening window. */
    public synchronized long beginFallback(long now) {
        long deadline = awakeUntil;
        long cloudDeadline = cloudUntil;
        long token = begin(now, false);
        awakeUntil = deadline;
        cloudUntil = cloudDeadline;
        return token;
    }

    /**
     * Clear only the output flags that gate sleep, without touching generation or the
     * token a caller has just begun: cancelOutput() runs right after begin() in every
     * decision, so dropping outputActive here would orphan the fresh token.
     */
    public synchronized void dropOutputFlags() { media = false; paused = false; }

    public synchronized long stop(long now) {
        generation++;
        outputActive = false;
        started = false;
        awakeUntil = 0L; cloudUntil = 0L; dictateUntil = 0L;
        if (speech) speechEndedAt = now;
        media = false;
        speech = false;
        paused = false;
        failed = false;
        echoUntil = now + 250L;
        return generation;
    }

    /** A ducked sentence ended while the song kept playing: take media ownership back. */
    public synchronized boolean continueMedia(long token, long now) {
        if (token != generation) return false;
        outputActive = true; started = true; media = true; speech = false;
        paused = false; failed = false; outputSince = now;
        return true;
    }

    public synchronized boolean prepared(long token, boolean isMedia, long now) {
        if (token != generation || !outputActive || started) return false;
        started = true;
        media = isMedia;
        if (isMedia) cloudUntil = 0L;
        speech = !isMedia;
        paused = false;
        echoUntil = now;
        return true;
    }

    public synchronized boolean setPaused(long token, boolean value, long now) {
        if (token != generation || (!media && !speech)) return false;
        paused = value;
        if (value) echoUntil = now + 250L;
        return true;
    }

    public synchronized boolean complete(long token, boolean success, long now) {
        if (token != generation || !outputActive) return false;
        outputActive = false;
        boolean wasMedia = media;
        boolean wasSpeech = speech;
        media = false;
        speech = false;
        paused = false;
        failed = !success;
        if (wasSpeech) speechEndedAt = now;
        if (wasMedia || !success) {
            awakeUntil = 0L; cloudUntil = 0L; dictateUntil = 0L;
        } else {
            // A spoken reply must not close the conversation: the wake belongs to the
            // chat, not to the sentence that just finished. Without this, "几点了" then
            // "那明天呢" needs the wake word repeated for every turn.
            awakeUntil = Math.max(awakeUntil, now + FOLLOWUP_MS);
        }
        echoUntil = now + 250L;
        return true;
    }

    public synchronized boolean discardMic(long now) {
        return (speech && !paused) || now < echoUntil;
    }

    /** Wall clock when the last spoken reply ended (0 if none yet). */
    public synchronized long speechEndedAt() { return speechEndedAt; }
}
