package com.xiaobai.core;

import android.util.Log;

/** Single owner thread; asynchronous effects return their output generation. */
public final class CoreController {
    public interface Port {
        void cancelOutput();
        /** keepMedia: a spoken reply ducks the running song instead of stopping it. */
        void cancelOutput(boolean keepMedia);
        void play(String relative, boolean media, long token);
        void synthesize(String text, long token);
        void pause();
        void resume();
        void volume(int delta, long revision);
        /** Absolute level 1..15; the service converts it into bounded delta steps. */
        void volumeSet(int target, long revision);
        void show(int face, String status);
        void motion(int face, String cue, String status);
    }
    public interface WeatherPort extends Port {
        void queryWeather(String text, long token);
    }
    public interface MusicPort extends Port {
        void queryMusic(String text, long token);
    }
    public interface StewardPort extends Port { String stewardCommand(String text, long wallMs); }
    /** Optional sleep timer; older ports simply do not support it. */
    public interface SleepPort extends Port { void sleepTimer(int minutes, long revision); }
    /** Local-file continuation that honours a saved playback bookmark. */
    public interface ResumePort extends Port { void playResume(String relative, long token); }
    /** 云端对话：未知问题交给它；不可用时退回本地敷衍句。 */
    public interface ChatPort extends Port { void askChat(String text, long token); }
    private final LocalRouter router;
    private final CoreState state;
    /** Kind of the last dispatched decision; see isSelfEcho(). */
    private String spokenKind;
    private static final long ECHO_TAIL_MS = 1600L;
    /** Our own decoded tail lands this soon after the speaker stops (measured 220-350 ms). */
    private static final long ECHO_HARD_MS = 900L;
    private final Port port;
    private ChatPort chat;
    private long chatPending;
    private long revision;
    /** 唤醒窗口内的追问计数：窗口活着就能连续多轮对话，窗口过期清零。 */
    private int chatTurns;
    /** 一次唤醒最多两句闲聊：唤醒那句 + 一句追问，之后必须重新喊名字。 */
    private static final int CHAT_TURNS_MAX = 2;

    // 头部按钮连击识别：与旧播放器 TouchReceiver 的 2.5 秒窗口保持一致。
    private static final long TAP_WINDOW_MS = 2500L;
    private long lastTapAt;
    private int tapCount;

    private String lastMediaKind = "music";
    /** Fallback decision queued behind the current online query, null when none. */
    private Decision mediaFallback;
    private long mediaFallbackToken;
    private int selectedFace = 104;
    private long weatherPending;
    private long musicPending;
    // Owned by the output generation, not the last query or a sticky global mode.
    private long naviMusicToken;
    private String naviTrackId = "";
    private String resumableNavi = "";
    private long restoreGeneration;
    synchronized void rememberNavi(String id) {
        resumableNavi = id != null && id.matches("[A-Za-z0-9_-]{1,64}") ? id : "";
    }
    synchronized boolean restoringNavi(long token) {
        return token > 0 && token == restoreGeneration && state.current(token);
    }
    private final java.util.ArrayDeque<String> speechQueue = new java.util.ArrayDeque<String>();

    public CoreController(LocalRouter router, CoreState state, Port port) {
        this.router = router; this.state = state; this.port = port;
    }
    /** 云端对话可选接入；不设置则完全保持旧的本地行为。 */
    public synchronized void setChat(ChatPort c) { this.chat = c; }
    public synchronized long revision() { return revision; }

    public synchronized void accept(String text, long capturedRevision, long now, long wallMs, int battery) {
        if (capturedRevision != revision) return;
        chatPending = 0;
        if (!state.active(now)) chatTurns = 0;
        Decision decision;
        try {
            decision = router.route(text, state.active(now) || weatherPending != 0 || musicPending != 0, state.media(), wallMs, battery);
        } catch (RuntimeException bad) {
            // A malformed decision used to take the whole service down in a restart loop
            // (Decision validates its own fields).  Answer instead of dying.
            Log.i("XiaobaiCore", "ROUTE_FAIL " + bad.getClass().getSimpleName() + " " + bad.getMessage());
            decision = new Decision("reply", "小哥刚才没听明白，再说一遍好吗？", "", 104, state.active(now));
        }
        Log.i("XiaobaiCore", "ROUTE kind=" + decision.kind + " wake=" + decision.wake
                + " in=" + (text == null ? "" : text)
                + " out=" + (decision.text == null ? "" : decision.text));
        if ("ignore".equals(decision.kind)) return;
        if (isSelfEcho(decision, now)) return;
        // The spotter already woke us; the same audio comes back from ASR as
        // "小白小白".  Saying "在呢" again would talk over the command that follows.
        if ("wake".equals(decision.kind) && state.active(now)) return;
        if (LocalRouter.isUnknownReply(decision)) {
            // Pending queries alone do not create a wake session. Multi-turn chat
            // lives inside the wake's own 18s window: follow-ups are accepted while
            // it is alive, but no reply ever extends the deadline.
            if (decision.wake) chatTurns = 0;
            if (!(state.active(now) || decision.wake) || chatTurns >= CHAT_TURNS_MAX) return;
            chatTurns++;
            if (startChat(text, now)) {
                // 唤醒词 + 问题一口气说出：这次对话由唤醒词发起，窗口从此刻开 18 秒。
                if (decision.wake) {
                    state.acceptWake(now);
                    state.awake(state.generation(), now);
                }
                return;
            }
        }
        dispatch(decision, now, wallMs);
    }

    /**
     * The local ASR finishes decoding a segment that started while TTS was playing
     * about 350 ms AFTER the speaker stops (observed: out_standby 09:21:23.302, ROUTE
     * 09:21:23.652, in="音量已调大了" for the reply "好，声音大一点。").  echoUntil only
     * covers 250 ms and only the capture path, so the echo still reaches routing and
     * re-executes the very intent we just confirmed. Text similarity is useless here
     * (different words), so drop by intent: same kind, right after our own reply.
     */
    private boolean isSelfEcho(Decision decision, long now) {
        if (spokenKind == null) return false;
        long ended = state.speechEndedAt();
        if (ended <= 0L) return false;
        // `now` arrives as wall-clock ms while speechEndedAt() is elapsedRealtime: mixing
        // the two made dt a ~1.2e9 ms value, so the guard silently never fired.
        long dt = android.os.SystemClock.elapsedRealtime() - ended;
        if (dt < 0L || dt > ECHO_TAIL_MS) return false;
        boolean same = spokenKind.equals(decision.kind);
        // Same intent right after our own confirmation is always the echo, and can be
        // worse than a stray reply: "音量大一点" -> "音量已调大了" used to run the
        // volume again and walk the speaker to 15.  Weather is the exception: it is
        // read-only and users re-ask it immediately ("明天是什么天气" -> "那后天呢"),
        // so a repeat inside the tail window is a real question, not our echo.
        if (same && !"weather_query".equals(decision.kind)) {
            Log.i("XiaobaiCore", "ROUTE_ECHO kind=" + decision.kind + " dt=" + dt); return true;
        }
        // Anything else inside the hard window is still our own tail (the segment was
        // captured while TTS played); it only costs a bogus "没听懂" reply.  Barge-in
        // and wake must always pass so the user can cut the robot off mid-sentence.
        if (dt <= ECHO_HARD_MS && !"stop".equals(decision.kind) && !"wake".equals(decision.kind)) {
            Log.i("XiaobaiCore", "ROUTE_ECHO kind=" + decision.kind + " dt=" + dt + " tail");
            return true;
        }
        return false;
    }

    /**
     * Second half of the command pipeline, shared by voice/text and LLM tool calls.
     * Tool results used to jump straight to startDecision(), so steward/volume/stop
     * decisions were spoken as text but never executed. Every entry point must land
     * here so the safety gates and side effects stay identical.
     */
    private void dispatch(Decision decision, long now, long wallMs) {
        spokenKind = decision.kind;
        dispatchBody(decision, now, wallMs);
    }

    private void dispatchBody(Decision decision, long now, long wallMs) {
        if ("stop".equals(decision.kind)) { stop(now); return; }
        if (decision.wake) state.acceptWake(now);
        if ("pause".equals(decision.kind) || "resume".equals(decision.kind)) {
            boolean pause = "pause".equals(decision.kind);
            if (state.setPaused(state.generation(), pause, now)) {
                revision++;
                if (pause) port.pause(); else port.resume();
                if (decision.wake) state.awake(state.generation(), now);
                port.show(selectedFace, decision.text);
            } else if (!pause && !state.hasOutput() && router.naviOnlyMusic()
                    && (decision.wake || state.active(now)) && !resumableNavi.isEmpty()) {
                startDecision(new Decision("music_query", "navidrome:@id/" + resumableNavi,
                        "", 104, decision.wake), now, true);
            }
            return;
        }
        if ("mute".equals(decision.kind) || "unmute".equals(decision.kind)) {
            // Mute is the floor the hardware already enforces (level 3); unmute goes back
            // to the comfortable default instead of the 15 the old "volume 3" path left.
            boolean silencing = "mute".equals(decision.kind);
            revision++;
            port.volumeSet(silencing ? 3 : 7, revision);
            if (decision.wake) state.awake(state.generation(), now);
            decision = new Decision("reply", silencing ? "好，小哥安静啦。" : "好，小哥又有声音啦。",
                    "", 102, decision.wake);
        }
        if ("volume_set".equals(decision.kind)) {
            int target = 8;
            try { target = Integer.parseInt(decision.text); } catch (NumberFormatException ignored) { }
            revision++;
            port.volumeSet(target, revision);
            if (decision.wake) state.awake(state.generation(), now);
            // The router's text for this kind is the numeric target, so the owner has to
            // speak the sentence; otherwise the robot just says "6".
            decision = new Decision("reply", "好，音量调到" + target + "了。", "", 102, decision.wake);
        }
        if ("volume_up".equals(decision.kind) || "volume_down".equals(decision.kind)) {
            revision++;
            port.volume("volume_up".equals(decision.kind) ? 1 : -1, revision);
            if (decision.wake) state.awake(state.generation(), now);
            return;
        }
        if ("steward".equals(decision.kind)) {
            String reply = port instanceof StewardPort
                    ? ((StewardPort)port).stewardCommand(decision.text, wallMs) : "管家模块尚未就绪。";
            boolean bedtime = decision.text.matches("(?:请)?(?:晚安|我要睡觉了)[呀啊吧哦了]*");
            decision = new Decision(bedtime ? "sleep" : "reply", reply, "", 104, decision.wake);
        }
        if ("sleep_timer".equals(decision.kind)) {
            int minutes = 0;
            try { minutes = Integer.parseInt(decision.text); } catch (NumberFormatException ignored) { }
            if (minutes < 1 || !(port instanceof SleepPort)) {
                decision = new Decision("reply", "小哥现在还不能定时停止播放。", "", 104, decision.wake);
            } else {
                ((SleepPort)port).sleepTimer(minutes, revision);
                decision = new Decision("reply", "好的，" + minutes + "分钟后停止播放。", "", 104, decision.wake);
            }
        }
        boolean woke = decision.wake;
        if ("next".equals(decision.kind) || "previous".equals(decision.kind)) {
            decision = router.naviOnlyMusic() && "music".equals(lastMediaKind)
                    ? router.randomMusic(woke, naviTrackId)
                    : router.adjacent(lastMediaKind, "previous".equals(decision.kind) ? -1 : 1, woke);
        }
        startDecision(decision, now);
    }

    /**
     * 自动连播：一首本地音乐自然播完，接着放下一首（等价于主人说「下一首」）。
     * 只由 CoreService 在 COMPLETED 且 op==PLAY 且是 music/ 资源时调用。
     */
    void autoAdvance() {
        Decision next = router.adjacent(lastMediaKind == null ? "music" : lastMediaKind, 1, false);
        android.util.Log.i("XiaobaiCore", "AUTO_ADVANCE kind=" + lastMediaKind
                + " next=" + (next == null ? "null" : next.kind));
        if (next == null) return;
        startDecision(next, android.os.SystemClock.elapsedRealtime());
    }

    private void startDecision(Decision decision, long now) {
        startDecision(decision, now, false);
    }

    private void startDecision(Decision decision, long now, boolean resumeNavi) {
        revision++;
        // Only an explicit wake word opens a listening window.  Extending it on every
        // reply let ambient speech (TV, family talk) chain forever: each answer renewed
        // the window, so the robot kept chatting with nobody.  A follow-up gets one hop
        // because the wake's own window is still alive; after that it must be woken again.
        boolean awake = decision.wake;
        // begin() clears the media flag, so remember the running song before it.
        boolean songPlaying = state.media() && !state.paused();
        long token = LocalRouter.isUnknownReply(decision)
                ? state.beginFallback(now) : state.begin(now, awake);
        restoreGeneration = resumeNavi ? token : 0L;
        weatherPending = 0;
        musicPending = 0;
        mediaFallback = null;
        // Eligible for shuffle-continuation: Navi-first waterfall or explicit Navi.
        // A deliberately pinned foreign source is not continued as Navi music.
        naviMusicToken = router.naviOnlyMusic() && "music_query".equals(decision.kind)
                && !decision.text.matches("(?:bilibili|netease|qqmusic|local|online):.*") ? token : 0;
        speechQueue.clear();
        int baseFace = decision.face == 0 ? 104 : decision.face;
        // Conversational replies get a mood; utility answers (time/weather/battery) keep
        // the neutral face so the screen does not cheer at a temperature reading.
        boolean chatty = "reply".equals(decision.kind) || "wake".equals(decision.kind)
                || LocalRouter.isUnknownReply(decision);
        selectedFace = chatty ? Emotion.faceFor(decision.text, baseFace) : baseFace;
        // A reply spoken over a song must not send STOP: the audio module ducks the song and
        // speaks on its second player, then the song comes back up where it was.
        boolean keepMedia = songPlaying && !"music_query".equals(decision.kind)
                && !"story_query".equals(decision.kind);
        android.util.Log.i("XiaobaiCore", "DUCK_DECIDE keep=" + keepMedia + " song=" + songPlaying + " kind=" + decision.kind);
        port.cancelOutput(keepMedia);
        port.show(selectedFace, "weather_query".equals(decision.kind) ? "天气查询中，可说停止或新指令"
                : "story_query".equals(decision.kind) ? "正在查找儿童故事，可说停止或新指令"
                : "music_query".equals(decision.kind) ? "正在点歌“" + decision.text + "”，可说停止或新指令"
                : decision.text);
        if ("weather_query".equals(decision.kind)) {
            weatherPending = token;
            if (port instanceof WeatherPort) ((WeatherPort)port).queryWeather(decision.text, token);
            else weatherResult(token, "天气模块尚未准备好，请稍后再试。", 104);
        } else if ("music_query".equals(decision.kind) || "story_query".equals(decision.kind)) {
            lastMediaKind = "story_query".equals(decision.kind) ? "story" : "music";
            mediaFallback = router.takeMediaFallback();
            mediaFallbackToken = token;
            musicPending = token;
            if (port instanceof MusicPort) ((MusicPort)port).queryMusic(decision.text, token);
            else musicResult(token, false, "点歌模块尚未准备好，请稍后再试。", 104);
        } else if (!decision.localFile.isEmpty()) {
            boolean media = "music".equals(decision.kind) || "story".equals(decision.kind)
                    || "story_resume".equals(decision.kind);
            if (media) lastMediaKind = "story_resume".equals(decision.kind) ? "story" : decision.kind;
            if ("story_resume".equals(decision.kind) && port instanceof ResumePort)
                ((ResumePort)port).playResume(decision.localFile, token);
            else port.play(decision.localFile, media, token);
        } else if (!decision.text.isEmpty()) {
            String cue = "motion_left".equals(decision.kind) ? "turn_left"
                    : "motion_right".equals(decision.kind) ? "turn_right"
                    : "motion_center".equals(decision.kind) ? "turn_center" : null;
            if (cue != null) port.motion(selectedFace, cue, decision.text);
            port.synthesize(decision.text, token);
        }
    }

    /** Proactive output shares the exact same owner/generation as dialogue and media. */
    public synchronized boolean announce(String text, long now, boolean alarm) {
        if (!alarm && physicalBusy(now)) return false;
        revision++;
        weatherPending = 0; musicPending = 0; naviMusicToken = 0; speechQueue.clear();
        long token = state.begin(now, false);
        selectedFace = 104;
        port.cancelOutput(); port.show(104, alarm ? "闹钟响铃中" : "整点关怀");
        port.synthesize(text, token);
        return true;
    }

    /** 未知问题：先亮“想想”脸，云端 1~2 秒回话；失败则本地敷衍，绝不留白。 */
    private boolean startChat(String text, long now) {
        if (chat == null) return false;
        revision++;
        long token = state.beginFallback(now);
        chatPending = token;
        weatherPending = 0;
        musicPending = 0;
        naviMusicToken = 0;
        speechQueue.clear();
        selectedFace = 104;
        port.cancelOutput();
        port.show(104, "让小哥想想…");
        chat.askChat(text, token);
        return true;
    }

    /** 云端回话（主线程回调）。token 不匹配 = 用户已说别的或喊停，直接丢弃。 */
    public synchronized void chatResult(long token, String text, int latencyMs) {
        if (token == 0 || token != chatPending) return;
        chatPending = 0;
        String say = text == null ? "" : text.trim();
        if (say.length() == 0) say = "小哥还没学会这个，等我学会了再告诉你呀。";
        revision++;
        selectedFace = Emotion.faceFor(say, 104);
        port.show(selectedFace, say);
        port.synthesize(say, token);
    }

    /** LLM 工具调用落地：把工具编译出的 Decision 交给既有执行链；无映射则兜底敷衍。 */
    public synchronized void toolResult(long token, Decision d, long now) {
        if (token == 0 || token != chatPending) return;
        chatPending = 0;
        if (d == null || "ignore".equals(d.kind)) {
            chatResult(token, null, 0);
            return;
        }
        // 收掉聊天占位的输出令牌（success=false 顺带关掉旧窗口），随后按新决策执行。
        state.complete(token, false, now);
        dispatch(d, now, System.currentTimeMillis());
    }

    public synchronized void stop(long now) {
        revision++;
        chatTurns = 0;
        chatPending = 0;
        weatherPending = 0;
        musicPending = 0;
        naviMusicToken = 0;
        speechQueue.clear();
        state.stop(now);
        port.cancelOutput();
        port.show(102, "已停止，等待唤醒（小白小白 / 公子小哥）");
    }

    public synchronized boolean physicalBusy(long now) { return state.hasOutput() || state.active(now) || weatherPending != 0 || musicPending != 0; }

    /** 头部按钮：2.5 秒内连按两下 = 挠痒痒应答；返回 true 表示本次按键已被双击逻辑消费。 */
    public synchronized boolean tap(long now) {
        if (now - lastTapAt <= TAP_WINDOW_MS) tapCount++; else tapCount = 1;
        lastTapAt = now;
        if (tapCount < 2) return false;
        tapCount = 0;
        stop(now);
        port.show(104, "按键唤醒，等待本地指令");
        startDecision(router.touchDouble(), now);
        return true;
    }

    /** A physical wake cancels old work and gives one cached acknowledgement. */
    public synchronized void physicalWake(long now) {
        stop(now);
        port.show(104, "按键唤醒，等待本地指令");
        // Same local cached prompt as a recognized wake, never dynamic TTS.
        accept("公子小哥", revision, now, 0, -1);
    }

    public synchronized boolean prepared(long token, boolean media, long now) {
        return state.prepared(token, media, now);
    }

    public synchronized boolean waitingForWeather(long token) {
        return token != 0 && weatherPending == token && state.current(token);
    }

    public synchronized boolean waitingForMusic(long token) {
        return token != 0 && musicPending == token && state.current(token);
    }

    public synchronized void naviTrack(long token, String id) {
        if (waitingForNaviMusic(token) && id != null && id.matches("[A-Za-z0-9_-]{1,64}"))
            naviTrackId = id;
    }

    public synchronized boolean waitingForNaviMusic(long token) {
        return naviMusicToken == token && waitingForMusic(token);
    }

    public synchronized void musicResult(long token, boolean success, String message, int face) {
        if (!waitingForMusic(token)) return;
        musicPending = 0;
        selectedFace = face;
        port.show(face, message);
        if (!success) {
            naviMusicToken = 0;
            // A failed pinned query (online story, B站儿歌) falls back to the decision
            // queued behind it, so the robot still plays something instead of apologising.
            Decision fallback = token == mediaFallbackToken ? mediaFallback : null;
            mediaFallback = null;
            if (fallback != null) { startDecision(fallback, android.os.SystemClock.elapsedRealtime()); return; }
            port.synthesize(message, token);
        }
    }

    /** Each audio chunk gets its own generation so late terminal events stay inert. */
    public synchronized void weatherResult(long token, String speech, int face) {
        if (!waitingForWeather(token)) return;
        weatherPending = 0;
        selectedFace = face;
        port.show(face, "天气播报 " + speech);
        for (int start = 0; start < speech.length();) {
            int end = Math.min(start + 512, speech.length());
            if (end < speech.length()) {
                int sentence = speech.lastIndexOf('。', end - 1);
                if (sentence >= start) end = sentence + 1;
                else if (Character.isHighSurrogate(speech.charAt(end - 1))) end--;
            }
            speechQueue.add(speech.substring(start, end)); start = end;
        }
        if (!speechQueue.isEmpty()) port.synthesize(speechQueue.removeFirst(), token);
    }

    public synchronized void finished(long token, boolean success, long now) {
        if (!state.current(token)) return;
        if (!success) { failed(token, now); return; }
        boolean continueMusic = naviMusicToken == token && musicPending == 0
                && router.naviOnlyMusic() && state.media() && !state.paused();
        if (!state.complete(token, true, now)) return;
        naviMusicToken = 0;
        if (continueMusic) {
            startDecision(router.randomMusic(false, naviTrackId), now);
            return;
        }
        if (!speechQueue.isEmpty()) {
            revision++;
            long next = state.begin(now, state.active(now));
            port.synthesize(speechQueue.removeFirst(), next);
            return;
        }
        port.show(state.active(now) ? selectedFace : 102, "播放完成");
    }

    public synchronized void failed(long token, long now) {
        if (!state.current(token)) return;
        if (!state.complete(token, false, now)) return;
        weatherPending = 0;
        musicPending = 0;
        naviMusicToken = 0;
        speechQueue.clear();
        revision++;
        // An output error is terminal, not a new utterance. Repeated requests
        // and process restarts must not produce spoken failure reminders.
        port.cancelOutput();
        port.show(120, "本地声音暂未准备好（静默记录）");
    }
}
