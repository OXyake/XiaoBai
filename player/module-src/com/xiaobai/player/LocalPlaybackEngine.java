package com.xiaobai.player;

import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import com.xiaobai.module.LocalProtocol;

/** One main-Looper player for local descriptors, speech and signed stream commands. */
public final class LocalPlaybackEngine {
    public interface Events { void event(long generation, int state, String reason); }
    private final Events events;
    private final File muteMarker;
    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaPlayer player;
    private long generation;
    private boolean speech, preparing, paused, closed, ducked, muted;
    private float gain;
    private int state = LocalProtocol.STOPPED;
    private int position, duration, pendingControl;
    private int level = 6;
    private int lastTrustedPosition;
    private long lastSampleClock;
    private boolean networkSource;
    private int pauseAnchor;
    private long pauseStartClock;
    /** Bookmark identity for the current output; null means "do not remember". */
    private String progressKey;
    private int startMs;
    private long lastSaveClock;
    // Independent from local-file bookmarks and from public now-playing estimates.
    private String naviKey;
    private int naviTarget, lastNaviSave;
    private boolean seekingNavi;
    static final long REANCHOR_HOLD_MS = 10000L;
    private Runnable deadline;
    private MediaPlayer acknowledgement;
    private Runnable acknowledgementDeadline;
    /** Second player: a reply speaks over the song instead of replacing it. */
    private MediaPlayer voice;

    /**
     * Now-playing snapshot for the music screen. Written to /data/local/tmp so the
     * separate musicshow process can show title/progress without an IPC protocol.
     * Numbers and the asset key only - never a source URL or spoken text.
     */
    private final Runnable publishState = new Runnable() {
        @Override public void run() {
            if (closed || player == null || speech) { clearNow(); return; }
            sample();
            boolean playing;
            try { playing = !preparing && player.isPlaying(); } catch (RuntimeException e) { playing = false; }
            long clock = SystemClock.elapsedRealtime();
            if (playing && naviKey == null && duration > 0 && position <= 0) {
                // 在线流（Bilibili 回环代理）getCurrentPosition() 恒为 0：用播放墙钟给一个
                // 单调推进的估计值，且不超过已知时长。只影响屏幕进度，不参与断点续播。
                if (nowStart == 0L) nowStart = clock;
                position = (int) Math.min(duration, clock - nowStart);
            } else if (!playing) {
                nowStart = 0L;
            }
            writeNow(playing);
            main.postDelayed(this, 1000L);
        }
    };
    /**
     * Shared path. /data/local/tmp itself is 0771 (apps cannot write), so the boot script
     * creates /data/local/tmp/xiaobai-now as 0777; both audio and musicshow write/read here.
     */
    private long nowStart;
    private static final String NOW_FILE = "/data/local/tmp/xiaobai-now/now.json";
    private void writeNow(boolean playing) {
        File f = new File(NOW_FILE);
        File dir = f.getParentFile();
        if (dir != null) dir.mkdirs();
        String key = progressKey == null ? "" : progressKey.replace("\\", "\\\\").replace("\"", "\\\"");
        String json = "{\"key\":\"" + key + "\",\"position_ms\":" + position
                + ",\"duration_ms\":" + duration + ",\"playing\":" + playing + "}";
        java.io.FileOutputStream out = null;
        try {
            out = new java.io.FileOutputStream(f);
            out.write(json.getBytes("UTF-8"));
            out.close(); out = null;
            f.setReadable(true, false);  // 0644：musicshow 以自己 uid 只读
        } catch (Exception ignored) { }
        finally { if (out != null) try { out.close(); } catch (Exception ignored) { } }
    }
    private void clearNow() {
        try { new File("/data/local/tmp/xiaobai-now.json").delete(); } catch (RuntimeException ignored) { }
    }

    /** Bounded local feedback, independent of the media generation and event stream. */
    public void acknowledge(FileDescriptor source, long bytes) {
        ownerThread();
        if (closed || source == null || bytes < 1 || bytes > 1024 * 1024) return;
        releaseAcknowledgement();
        try {
            final MediaPlayer prompt = new MediaPlayer();
            acknowledgement = prompt;
            // MusicShow polls isMusicActive(); short feedback must not count as music.
            prompt.setAudioStreamType(AudioManager.STREAM_NOTIFICATION);
            AcknowledgementEvents listener = new AcknowledgementEvents(this, prompt);
            prompt.setOnPreparedListener(listener);
            prompt.setOnCompletionListener(listener);
            prompt.setOnErrorListener(listener);
            acknowledgementDeadline = listener;
            main.postDelayed(acknowledgementDeadline, 5000L);
            prompt.setDataSource(source, 0, bytes); prompt.prepareAsync();
        } catch (Exception ignored) { releaseAcknowledgement(); }
    }
    private static final class AcknowledgementEvents implements MediaPlayer.OnPreparedListener,
            MediaPlayer.OnCompletionListener, MediaPlayer.OnErrorListener, Runnable {
        final LocalPlaybackEngine owner; final MediaPlayer prompt;
        boolean started;
        AcknowledgementEvents(LocalPlaybackEngine owner, MediaPlayer prompt) {
            this.owner = owner; this.prompt = prompt;
        }
        @Override public void onPrepared(MediaPlayer value) {
            if (owner.closed || value != prompt || value != owner.acknowledgement || started) return;
            started = true;
            try {
                float volume = owner.muted || owner.muteMarker != null && owner.muteMarker.exists()
                        ? 0f : .1f + .09f * owner.level;
                value.setVolume(volume, volume); value.start();
            } catch (RuntimeException ignored) { run(); }
        }
        @Override public void onCompletion(MediaPlayer value) { if (value == prompt) run(); }
        @Override public boolean onError(MediaPlayer value, int what, int extra) {
            if (value == prompt) run(); return true;
        }
        @Override public void run() {
            if (prompt == owner.acknowledgement) owner.releaseAcknowledgement();
        }
    }
    private void releaseAcknowledgement() {
        if (acknowledgementDeadline != null) main.removeCallbacks(acknowledgementDeadline);
        acknowledgementDeadline = null;
        MediaPlayer previous = acknowledgement; acknowledgement = null;
        if (previous != null) {
            try { previous.reset(); } catch (RuntimeException ignored) { }
            try { previous.release(); } catch (RuntimeException ignored) { }
        }
    }

    public LocalPlaybackEngine(Events events) { this(events, null); }
    public LocalPlaybackEngine(Events events, File muteMarker) {
        this.events = events; this.muteMarker = muteMarker;
    }
    private static void ownerThread() {
        if (Looper.myLooper() != Looper.getMainLooper())
            throw new IllegalStateException("Player owner must be the main Looper");
    }
    public long generation() { return generation; }
    /**
     * True while the main player holds media (a song, a stream or a story), including the
     * preparing and paused states: a reply must duck that output, never silently replace it.
     * A local song needs seconds to prepare, and a reply that arrives meanwhile used to
     * stop it right as it started.
     */
    public boolean playingMusic() {
        MediaPlayer current = player;
        Log.i("LocalAudioDuck", "probe closed=" + closed + " player=" + (current != null) + " speech=" + speech + " prep=" + preparing);
        return !closed && current != null && !speech;
    }
    public boolean hasPlayer() { return player != null; }
    public boolean hasVoice() { return voice != null; }
    /**
     * True when a ducked song can still be handed back after the sentence ends.
     * A song parked on its last second is finished even if its completion callback
     * has not run yet: the callback is queued behind the voice releasing the audio
     * path, so hasPlayer() alone reports a dead song as alive and the core tries to
     * resume it instead of advancing.
     */
    public boolean mediaAlive() {
        if (player == null) return false;
        boolean prep = preparing, pz = paused;
        int p = -1, d = -1;
        try { p = player.getCurrentPosition(); d = player.getDuration(); }
        catch (RuntimeException e) { return true; }
        boolean alive = prep || pz || (d > 0 && p < d - 1200);
        Log.i("LocalAudioEvents", "media_alive=" + alive + " prep=" + prep + " paused=" + pz
                + " pos=" + p + " dur=" + d);
        return alive;
    }
    private float levelGain() { return muted ? 0f : .1f + .09f * level; }
    /**
     * Speak on the second player while the song keeps running at half gain. The music
     * token and its progress stay untouched, so the song simply comes back up when the
     * sentence ends; the speech reports through its own generation.
     */
    public void speakOver(FileDescriptor source, long bytes, long token) {
        ownerThread();
        releaseVoice();
        if (source == null || bytes < 1 || bytes > LocalProtocol.MAX_AUDIO_BYTES) {
            events.event(token, LocalProtocol.FAILED, "speech_invalid"); return;
        }
        final MediaPlayer created = new MediaPlayer();
        voice = created;
        try {
            created.setAudioStreamType(AudioManager.STREAM_NOTIFICATION);
            created.setDataSource(source, 0, bytes);
            created.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override public void onCompletion(MediaPlayer value) { if (value == voice) endVoice(token, true); }
            });
            created.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override public boolean onError(MediaPlayer value, int what, int extra) {
                    if (value == voice) endVoice(token, false);
                    return true;
                }
            });
            created.prepare();
            ducked = true;
            // The ducked sentence is a real output on its own token: the core needs STARTED
            // before COMPLETED, or its timeline discards the completion and keeps waiting.
            events.event(token, LocalProtocol.STARTED, "speech_over_music");
            // The song may still be preparing; its own onPrepared applies the ducked gain.
            if (!preparing) { try { applyGain(); } catch (RuntimeException ignored) { } }
            float speechGain = levelGain();
            created.setVolume(speechGain, speechGain);
            created.start();
        } catch (Exception e) { endVoice(token, false); }
    }
    private void endVoice(final long token, final boolean ok) {
        releaseVoice();
        ducked = false;
        try { if (player != null && !speech && !preparing) applyGain(); } catch (RuntimeException ignored) { }
        // A song that reaches its end while ducked completes only AFTER the voice releases
        // the audio path. Reporting the sentence's completion in the same tick sampled
        // hasPlayer() while the dead-but-not-yet-released song was still non-null, so the
        // core tried to resume a finished song and ended in a failed face instead of
        // advancing. Let the song's completion callback land first, then report.
        main.postDelayed(new Runnable() {
            @Override public void run() {
                if (closed) return;
                events.event(token, ok ? LocalProtocol.COMPLETED : LocalProtocol.FAILED,
                        ok ? "speech_over_music" : "speech_failed");
            }
        }, 250L);
    }
    private void releaseVoice() {
        MediaPlayer current = voice; voice = null;
        if (current == null) return;
        try { current.reset(); } catch (RuntimeException ignored) { }
        try { current.release(); } catch (RuntimeException ignored) { }
    }
    public static boolean streamUrl(String url) {
        // No filesystem/content schemes, control characters, authority credentials or fragments.
        return url != null && url.length() <= 4096
                && url.matches("(?i)https?://[^/@\\s?#]+(?:[/?][^\\s#]*)?")
                && !url.matches("(?s).*\\p{Cntrl}.*");
    }
    static boolean streamCommand(String url, String key, boolean resume) {
        if (!streamUrl(url)) return false;
        if (key == null) return !resume;
        if (!key.matches("navi-[A-Za-z0-9_-]{1,64}")) return false;
        // The signed provider uses literal ASCII parameter names and IDs. Do not
        // accept encoded/duplicate names that the server could decode differently.
        int query = url.indexOf('?');
        int path = url.indexOf('/', url.indexOf("://") + 3);
        if (path < 0 || query < path || !url.substring(path, query).endsWith("/rest/stream.view")) return false;
        String params = url.substring(query + 1);
        if (params.indexOf(';') >= 0) return false;
        boolean matched = false;
        for (String field : params.split("&", -1)) {
            int eq = field.indexOf('=');
            if (eq < 1 || !field.substring(0, eq).matches("[A-Za-z0-9_]+")) return false;
            if (field.startsWith("id=")) {
                if (matched || !field.substring(3).equals(key.substring(5))) return false;
                matched = true;
            }
        }
        return matched;
    }
    private void begin(long token, boolean isSpeech) {
        if (closed || token < 1 || token < generation || (token == generation && player != null))
            throw new IllegalArgumentException("Invalid playback generation");
        release(); generation = token; speech = isSpeech; preparing = true;
        position = 0; duration = 0; lastTrustedPosition = 0; lastSampleClock = 0; networkSource = false; pauseAnchor = 0; pauseStartClock = 0; state = LocalProtocol.ACCEPTED;
        if (!isSpeech) { nowStart = 0L; main.removeCallbacks(publishState); main.post(publishState); }
    }
    private MediaPlayer create(long token, long timeout) {
        MediaPlayer created = new MediaPlayer(); player = created;
        // Speech must not look like music: MusicShow polls AudioManager.isMusicActive(),
        // so a TTS reply or wake cue on STREAM_MUSIC opened the vinyl page for every
        // spoken sentence. Notification is the same stream the legacy prompt path uses.
        created.setAudioStreamType(speech ? AudioManager.STREAM_NOTIFICATION : AudioManager.STREAM_MUSIC);
        PlayerEvents listener = new PlayerEvents(this, created, token);
        created.setOnPreparedListener(listener);
        created.setOnCompletionListener(listener);
        created.setOnErrorListener(listener);
        deadline = new PrepareTimeout(this, created, token);
        main.postDelayed(deadline, timeout);
        return created;
    }
    public void playUrl(String url, long token) {
        playUrl(url, token, null, false);
    }
    void playUrl(String url, long token, String key, boolean resume) {
        ownerThread();
        if (!streamCommand(url, key, resume)) throw new IllegalArgumentException("Invalid stream command");
        begin(token, false); bookmark(null, false); networkSource = true;
        naviKey = key;
        if (key != null) {
            if (resume) {
                naviTarget = readNaviMark();
                if (naviTarget <= 0) { failure(token, "navi_mark_missing"); return; }
            } else if (!clearNaviMark()) { failure(token, "navi_mark_io"); return; }
        }
        try {
            MediaPlayer created = create(token, 15000L);
            created.setDataSource(url); created.prepareAsync();
        } catch (Exception e) { failure(token, "prepare_failed"); }
    }
    public void play(FileDescriptor source, long bytes, boolean isSpeech, long token) {
        ownerThread();
        if (bytes < 1 || bytes > LocalProtocol.MAX_AUDIO_BYTES || source == null)
            throw new IllegalArgumentException("Invalid local playback command");
        begin(token, isSpeech);
        try {
            MediaPlayer created = create(token, 8000L);
            created.setDataSource(source, 0, bytes); created.prepareAsync();
        } catch (Exception e) { failure(token, "prepare_failed"); }
    }
    private void emit(int value, String reason) {
        state = value; events.event(generation, value, reason);
    }
    public void pause(long token) {
        ownerThread();
        if (closed || token != generation || player == null) return;
        if (preparing) { paused = true; pendingControl = LocalProtocol.PAUSED; return; }
        try {
            if (!paused) { sample(); player.pause(); pauseStartClock = SystemClock.elapsedRealtime(); }
            pauseAnchor = position;
            saveNaviMark();
            paused = true; emit(LocalProtocol.PAUSED, "");
        } catch (RuntimeException e) { failure(token, "pause_failed"); }
    }
    public void resume(long token) {
        ownerThread();
        if (closed || token != generation || player == null) return;
        if (preparing) { paused = false; pendingControl = LocalProtocol.RESUMED; return; }
        try {
            applyGain();
            if (paused) {
                long held = SystemClock.elapsedRealtime() - pauseStartClock;
                // Live-transcoded Navi MP3 may have duration=0 and no usable seek map.
                // Seeking it stalls/refetches the stream; resume its buffered connection.
                if (networkSource && duration > 0 && pauseAnchor > 0 && held > REANCHOR_HOLD_MS) {
                    // The proxy's 15s idle timeout has torn the stream: re-anchor with
                    // a Range request the proxy forwards. Short pauses keep the live
                    // connection and only start() again. No value is fabricated - the
                    // stream genuinely resumes at pauseAnchor.
                    player.seekTo(pauseAnchor);
                }
                player.start();
            }
            paused = false; emit(LocalProtocol.RESUMED, "");
        } catch (RuntimeException e) { failure(token, "resume_failed"); }
    }
    private void applyGain() {
        // Once muted, retain zero for this output even if the marker is removed mid-test.
        muted = muted || muteMarker != null && muteMarker.exists();
        float normal = .1f + .09f * level;
        gain = muted ? 0f : (!speech && ducked ? normal * .5f : normal);
        player.setVolume(gain, gain);
    }
    /** User loudness level, 0..10. Kept separate from transient speech ducking. */
    public boolean level(int value) {
        ownerThread();
        if (closed) return false;
        int previous = level;
        level = Math.max(0, Math.min(10, value));
        if (player != null && !preparing) {
            try { applyGain(); } catch (RuntimeException e) { level = previous; return false; }
        }
        return true;
    }
    public void duck(boolean value, long token) {
        ownerThread();
        if (closed || token != generation || player == null || speech) return;
        ducked = value;
        if (!preparing) try { applyGain(); }
        catch (RuntimeException e) { failure(token, "duck_failed"); }
    }
    public void stop(long token) {
        ownerThread();
        if (closed || token < generation) return;
        if (!paused) saveNaviMark();
        sample(); generation = token;
        release(); emit(LocalProtocol.STOPPED, "");
    }
    public void close() {
        ownerThread(); if (closed) return;
        if (!paused) saveNaviMark();
        closed = true; generation++; release();
    }

    // A single private, atomic checkpoint. Compare the full ID, not its Java hash.
    private File naviFile() {
        return muteMarker == null ? null : new File(muteMarker.getParentFile(), "navi-progress-v1");
    }
    private boolean clearNaviMark() {
        File f = naviFile();
        return f != null && (!f.exists() || f.delete());
    }
    private int readNaviMark() {
        File f = naviFile();
        if (f == null || !f.isFile() || f.length() > 80) return 0;
        try (DataInputStream in = new DataInputStream(new FileInputStream(f))) {
            if (!naviKey.equals(in.readUTF())) return 0;
            int ms = in.readInt();
            return in.read() == -1 && ms > 0 ? ms : 0;
        } catch (IOException e) { return 0; }
    }
    private void saveNaviMark() {
        if (naviKey == null || player == null || preparing) return;
        File f = naviFile();
        if (f == null) return;
        File temp = new File(f.getParentFile(), "navi-progress-v1.tmp");
        try {
            int ms = player.getCurrentPosition(), end = player.getDuration();
            if (ms <= 0 || ms >= end) { clearNaviMark(); lastNaviSave = 0; return; }
            if (ms == lastNaviSave) return;
            try (FileOutputStream raw = new FileOutputStream(temp); DataOutputStream out = new DataOutputStream(raw)) {
                out.writeUTF(naviKey); out.writeInt(ms); out.flush(); raw.getFD().sync();
            }
            if (!temp.renameTo(f)) throw new IOException("checkpoint rename");
            lastNaviSave = ms;
        } catch (IOException | RuntimeException ignored) { clearNaviMark(); lastNaviSave = 0; }
        finally { if (temp.exists()) temp.delete(); }
    }

    // ---- local-file playback bookmarks ----
    /** Prepare the bookmark for the next output; resume loads the saved position. */
    public void bookmark(String key, boolean resume) {
        ownerThread();
        progressKey = key == null || key.isEmpty() ? null : key;
        startMs = progressKey != null && resume ? loadProgress() : 0;
    }
    private File progressFile() {
        File dir = muteMarker != null ? muteMarker.getParentFile() : null;
        if (dir == null || progressKey == null) return null;
        return new File(dir, "progress-" + Integer.toHexString(progressKey.hashCode()) + ".txt");
    }
    private int loadProgress() {
        File f = progressFile();
        if (f == null || !f.isFile()) return 0;
        try {
            byte[] raw = new byte[16];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            try { int n = in.read(raw); if (n <= 0) return 0;
                int v = Integer.parseInt(new String(raw, 0, n, "UTF-8").trim());
                return v > 0 ? v : 0;
            } finally { in.close(); }
        } catch (Exception e) { return 0; }
    }
    private void clearProgress() {
        File f = progressFile();
        if (f != null) f.delete();
    }
    /** Persist the current position; a finished book clears itself. */
    public void saveProgress() {
        ownerThread();
        if (naviKey != null) {
            long now = SystemClock.elapsedRealtime();
            if (!preparing && !paused && now - lastSaveClock >= 2000L) {
                lastSaveClock = now; saveNaviMark();
            }
            return;
        }
        // Never bookmark speech: a stale key from the previous story would be
        // rewritten with the TTS position.
        if (progressKey == null || player == null || preparing || speech) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastSaveClock < 2000L) return;
        lastSaveClock = now;
        sample();
        try {
            if (duration > 0 && position >= duration - 3000) { clearProgress(); return; }
            if (position <= 1000) return;
            File f = progressFile();
            if (f == null) return;
            java.io.FileOutputStream out = new java.io.FileOutputStream(f);
            try { out.write(Integer.toString(position).getBytes("UTF-8")); } finally { out.close(); }
        } catch (Exception ignored) { }
    }
    private void release() { release(true); }
    private void release(boolean stopVoice) {
        main.removeCallbacks(publishState); clearNow();
        releaseAcknowledgement();
        if (stopVoice) releaseVoice();
        // The sentence over a song must outlive the song: its own COMPLETED(media_alive=false)
        // is what tells the core to advance. If the song tears the voice down here, that event
        // never arrives and auto-next never runs.
        if (deadline != null) main.removeCallbacks(deadline);
        deadline = null;
        naviKey = null; naviTarget = 0; lastNaviSave = 0; seekingNavi = false;
        MediaPlayer current = player; player = null;
        if (current != null) {
            try { current.reset(); } catch (RuntimeException ignored) { }
            try { current.release(); } catch (RuntimeException ignored) { }
        }
        preparing = false; paused = false; speech = false; ducked = false; muted = false; gain = 0f; pendingControl = 0;
    }
    private void failure(long token, String reason) {
        if (closed || token != generation) return;
        sample(); release(); emit(LocalProtocol.FAILED, reason);
    }
    private boolean current(MediaPlayer value, long token) {
        return !closed && value == player && token == generation;
    }
    private void sample() {
        if (player == null || preparing) return;
        try {
            int p = player.getCurrentPosition();
            int d = player.getDuration();
            if (naviKey != null && d > 0) {
                duration = d; position = (p >= 0 && p <= d) ? p : 0;
                return;
            }
            if (d > 0) duration = d;
            long now = SystemClock.elapsedRealtime();
            boolean plausible = p >= 0
                    && (duration <= 0 || p <= duration + 1000)
                    && p >= lastTrustedPosition - 2000
                    && (lastSampleClock == 0 || p <= lastTrustedPosition + (int) ((now - lastSampleClock) / 1000) + 5000);
            if (plausible) {
                position = p;
                lastTrustedPosition = p;
                lastSampleClock = now;
            } else if (!paused && lastTrustedPosition > 0) {
                // Some online streams (e.g. Bilibili via the loopback proxy) report
                // implausible positions after pause/resume. Keep an honest
                // time-bounded estimate instead of either value, and never exceed
                // the known duration.
                long elapsed = Math.max(0L, now - lastSampleClock);
                int estimate = lastTrustedPosition + (int) Math.min(elapsed, 2000L);
                position = duration > 0 ? Math.min(duration, estimate) : estimate;
                lastSampleClock = now;
            }
        }
        catch (RuntimeException ignored) { }
    }
    /** Allowlisted numeric diagnostics only. Never include source URLs or speech text. */
    public String snapshot() {
        ownerThread(); sample();
        boolean playing = false;
        if (player != null && !preparing) try { applyGain(); playing = player.isPlaying(); }
        catch (RuntimeException ignored) { }
        return "{\"elapsed_ms\":" + SystemClock.elapsedRealtime() + ",\"generation\":" + generation
                + ",\"state\":" + state + ",\"position_ms\":" + position + ",\"duration_ms\":" + duration
                + ",\"playing\":" + playing + ",\"preparing\":" + preparing + ",\"paused\":" + paused
                + ",\"has_player\":" + (player != null) + ",\"muted\":" + muted + ",\"gain\":" + gain + "}";
    }
    private static final class PrepareTimeout implements Runnable {
        final LocalPlaybackEngine owner; final MediaPlayer player; final long generation;
        PrepareTimeout(LocalPlaybackEngine owner, MediaPlayer player, long generation) {
            this.owner = owner; this.player = player; this.generation = generation;
        }
        @Override public void run() {
            if (owner.preparing && owner.current(player, generation)) owner.failure(generation, "prepare_timeout");
        }
    }
    private static final class PlayerEvents implements MediaPlayer.OnPreparedListener,
            MediaPlayer.OnCompletionListener, MediaPlayer.OnErrorListener, MediaPlayer.OnSeekCompleteListener {
        final LocalPlaybackEngine owner; final MediaPlayer player; final long generation;
        PlayerEvents(LocalPlaybackEngine owner, MediaPlayer player, long generation) {
            this.owner = owner; this.player = player; this.generation = generation;
        }
        @Override public void onPrepared(MediaPlayer value) {
            if (value != player || !owner.current(value, generation) || !owner.preparing || owner.seekingNavi) return;
            if (owner.naviTarget > 0) {
                try {
                    if (owner.naviTarget >= value.getDuration()) { owner.failure(generation, "navi_mark_invalid"); return; }
                    owner.seekingNavi = true;
                    value.setOnSeekCompleteListener(this);
                    value.seekTo(owner.naviTarget);
                } catch (RuntimeException e) { owner.failure(generation, "navi_seek_failed"); }
                return; // The prepare deadline also bounds the seek. No start on timeout.
            }
            start(value);
        }
        @Override public void onSeekComplete(MediaPlayer value) {
            if (value != player || !owner.current(value, generation) || !owner.seekingNavi) return;
            try {
                int actual = value.getCurrentPosition();
                if (actual != owner.naviTarget || actual >= value.getDuration()) {
                    owner.failure(generation, "navi_seek_mismatch"); return;
                }
                owner.lastTrustedPosition = owner.position = actual;
                owner.seekingNavi = false; owner.naviTarget = 0;
                start(value);
            } catch (RuntimeException e) { owner.failure(generation, "navi_seek_failed"); }
        }
        private void start(MediaPlayer value) {
            if (owner.deadline != null) owner.main.removeCallbacks(owner.deadline);
            owner.deadline = null;
            try {
                owner.applyGain();
                // Bookmarked resume: seek before start so the first frame is correct.
                if (owner.startMs > 0) {
                    try { value.seekTo(owner.startMs); } catch (RuntimeException ignored) { }
                    owner.startMs = 0;
                }
                value.start(); owner.preparing = false;
                owner.emit(LocalProtocol.STARTED, "");
                if (owner.current(value, generation) && owner.paused) {
                    value.pause(); owner.pauseStartClock = SystemClock.elapsedRealtime(); owner.emit(LocalProtocol.PAUSED, "");
                } else if (owner.current(value, generation) && owner.pendingControl == LocalProtocol.RESUMED) {
                    owner.emit(LocalProtocol.RESUMED, "");
                }
                owner.pendingControl = 0;
            } catch (RuntimeException e) { owner.failure(generation, "start_failed"); }
        }
        @Override public void onCompletion(MediaPlayer value) {
            if (value != player || !owner.current(value, generation)) return;
            if (owner.naviTarget > 0) { owner.failure(generation, "navi_seek_failed"); return; }
            if (owner.naviKey != null) owner.clearNaviMark();
            owner.sample(); owner.clearProgress(); owner.release(false);
            owner.emit(LocalProtocol.COMPLETED, "");
        }
        @Override public boolean onError(MediaPlayer value, int what, int extra) {
            if (value == player && owner.current(value, generation)) owner.failure(generation, "player_error");
            return true;
        }
    }
}
