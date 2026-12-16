package com.xiaobai.core;

import android.app.Activity;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import com.xiaobai.module.InteractionTimeline;
import com.xiaobai.module.BiliMusicContract;
import com.xiaobai.module.InputGate;
import com.xiaobai.module.LocalProtocol;
import com.xiaobai.module.ModuleClient;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Local ASR and orchestration only; replaceable audio/hardware Binder modules. */
public final class CoreService extends Service implements CoreController.WeatherPort, CoreController.MusicPort, CoreController.StewardPort, CoreController.ResumePort, CoreController.ChatPort, CoreController.SleepPort, AndroidSteward.Host, MicCapture.EpochListener, MicCapture.AttentionListener, MicCapture.ChunkListener,
        MicCapture.FrameListener, KwsDetector.Listener {
    static final String TAG = "XiaobaiCore";
    public interface Observer { void status(String text); }
    public static final class LocalBinder extends Binder {
        private final CoreService owner;
        LocalBinder(CoreService owner) { this.owner = owner; }
        CoreService service() { return owner; }
    }
    private final LocalBinder binder = new LocalBinder(this);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    // Local decode costs ~1.6ms per audio ms on this CPU. Running it and the cloud
    // call sequentially stacks the cloud wait on top, pushing one utterance past 10s.
    // The cloud gets its own thread; whichever provider returns a non-empty result
    // first wins. Offline (no cloud) leaves the local fallback unchanged.
    private final ExecutorService cloudPool = Executors.newSingleThreadExecutor();
    // The local decode is a blocking native call (~1.6ms per audio ms). Running it on
    // its own thread is what lets a cloud answer that finishes first end the wait
    // immediately, instead of the cloud's result sitting queued behind the decode.
    private final ExecutorService decodePool = Executors.newSingleThreadExecutor();
    private final AtomicBoolean decoding = new AtomicBoolean();
    // One in flight (including its main-thread completion), one latest waiting
    // segment. PCM ownership transfers at segment(); replaced buffers are wiped.
    private DecodeTask pendingDecode;
    private DecodeTask inFlightDecode;
    static final long MAX_WAIT_MS = 12000L, MAX_RESULT_MS = 20000L;
    // Wait budgets, not claims about provider speed. Binder work may outlive a timeout.
    // 云端的实测返回是 2.4-4.5 秒：基线里两段有效识别分别在 4261/4475ms 才回来，
    // 旧的 4 秒上限把它们当成超时丢弃，随后又跑十几秒本地兜底。6 秒是上限不是延迟，
    // 云端一旦返回非空就立即结束等待；仍低于 MAX_WAIT_MS。
    // Measured stream finalisation is 2.1-2.5 s after the last frame (server drains the
    // audio we uploaded in real time); at 2000 ms every real turn timed out and fell back
    // to the 4.8 s local decoder. The one-shot cloud path answers in 3.2 s, so this still
    // wins by ~1 s while staying under the local fallback it replaces.
    private static final long STREAM_WAIT_MS = 3500L, CLOUD_WAIT_MS = 6000L;
    // 这台设备本地解码约每 1ms 音频耗 1.6ms CPU（注释与实测一致）。
    static final double DECODE_MS_PER_AUDIO_MS = 1.6;
    private final AtomicBoolean remoteAsrBusy = new AtomicBoolean();
    // 本地模型是离线兜底的命脉，加载失败要补加载，不能一次失败就永久失去兜底。
    private static final int MODEL_LOAD_ATTEMPTS = 3, MODEL_LOAD_RETRY_MS = 1500;
    private volatile long captureEpoch;
    // 流式识别状态：说话开始时建连，边说边传；epoch 保证不会串到上一句话。
    private volatile boolean streamOpen;
    private volatile long streamEpoch;
    private boolean vadDuck;
    private boolean vadLatch;
    private long vadDuckToken;
    private long duckHoldUntil;
    private long duckIgnoreUntil;
    private Runnable duckUpdate;
    private AttentionTask attentionTask;
    private KwsDetector kws;
    private static final int PRE_ROLL_SAMPLES = 32000;
    private static final int PRE_ROLL_MIN = 12800;
    private final short[] preRoll = new short[PRE_ROLL_SAMPLES];
    private int preRollPos;
    private long preRollFilled;
    private AttentionTimeout attentionTimeout;
    private AttentionRestore attentionRestore;
    private String attentionMode;
    private long decodeAccepted, pendingReplaced, decodeExpired, decodeStale, decodeCompleted, decodeDropped;
    private final AsrDiagnostics asrDiagnostics = new AsrDiagnostics(SystemClock.elapsedRealtime());
    private final CoreState state = new CoreState();
    /** Last real user interaction: wake, transcript, playback start, panel command. */
    /** Idle window used while the settings console is on screen. */
    static final long CONSOLE_IDLE_MS = 180000L;
    private volatile long lastActivityAt;
    /** Panel blanked; the wake word (or a panel/text command) is the way back. */
    private volatile boolean asleep;
    /** When enterSleep() set asleep, for the wake-up duration in POWER_WAKE. */
    private volatile long sleepStartedAt;
    /** Set on sleep, cleared only once the sleeping face actually reached the panel. */
    private volatile boolean sleepFacePending;
    /** Battery reminder policy: speak only under 20%, at most once every 4 hours. */
    private static final int LOW_BATTERY_PERCENT = 20;
    private static final long LOW_BATTERY_GAP_MS = 4 * 60 * 60 * 1000L;
    private long lowBatterySpokeAt;
    private boolean lowBatteryArmed = true;
    /** Idle scan: cheap, main-thread, and never blocks capture or Binder. */
    private final Runnable idleCheck = new Runnable() {
        @Override public void run() {
            if (destroyed) return;
            long now = SystemClock.elapsedRealtime();
            // A console left open is still "idle" once nobody touches it, but give it longer
            // so reading a settings page does not close it mid-look.
            long idle = consoleOwner != null ? Math.max(idleSleepMs(), CONSOLE_IDLE_MS) : idleSleepMs();
            boolean busy = PowerPolicy.busy(state.media(), state.paused(), state.hasOutput());
            if (now - lastActivityAt > 60000L)
                Log.i(TAG, "IDLE_DECISION idle_ms=" + (now - lastActivityAt) + " limit=" + idle
                        + " media=" + state.media() + " paused=" + state.paused()
                        + " out=" + state.hasOutput()
                        + " enabled=" + enabled + " console=" + (consoleOwner != null));
            if (asleep) sendSleepFace();
            else if (PowerPolicy.shouldSleep(now, lastActivityAt, enabled, asleep, busy, idle))
                enterSleep();
            mediaStaleCheck(now);
            batteryReminder(now);
            main.postDelayed(this, PowerPolicy.TICK_MS);
        }
    };
    private final LocalRouter router = new LocalRouter();
    private final InteractionTimeline timeline = new InteractionTimeline();
    private CoreController controller;
    private AssetStore content;
    private NativeAsr asr;
    private MicCapture mic;
    private PowerManager.WakeLock wakeLock;
    private ModuleClient audio;
    private ModuleClient hardware;
    private ModuleClient input;
    private int inputEpoch, inputRetries;
    private Runnable inputReconnect;
    private AndroidSteward steward;
    private WeatherClient weather;
    private JSONObject pendingWeather;
    private String weatherWhen = "";
    private String weatherFocus = "general";
    private long weatherToken;
    private MusicClient musicClient;
    private VoiceClient voiceClient;
    private long musicToken;
    private String pendingMusicKeyword;
    // ID only. Authentication and decoder position stay with their respective owners.
    private static final String LAST_NAVI_ID = "last_navi_id";
    private boolean audioNaviBookmark;
    private long preparedNaviToken;
    private String preparedNaviId = "";
    private void rememberNaviId(String id) {
        controller.rememberNavi(id);
        android.content.SharedPreferences p = getSharedPreferences("core", MODE_PRIVATE);
        if (!id.equals(p.getString(LAST_NAVI_ID, ""))) {
            android.content.SharedPreferences.Editor edit = p.edit();
            if (id.isEmpty()) edit.remove(LAST_NAVI_ID); else edit.putString(LAST_NAVI_ID, id);
            if (!edit.commit()) Log.w(TAG, "NAVI_BOOKMARK identity_write_failed");
        }
    }
    /** B站 hits for a story request must read like children's content, not ads. */
    private static final java.util.regex.Pattern CHILD_STORY_TITLE = java.util.regex.Pattern.compile(
            "故事|童话|睡前|绘本|儿童|宝宝|寓言|成语|亲子|启蒙|全集|合集|公主|王子|大灰狼|小红帽"
                    + "|三只|小猪|小兔|乌鸦|狐狸|恐龙|动画|绘本");
    /** 儿歌 B站全文搜索同样模糊：流行曲（《完美》之类）会抢答，必须读起来像童谣。 */
    private static final java.util.regex.Pattern CHILD_SONG_TITLE = java.util.regex.Pattern.compile(
            "儿歌|童谣|儿童|宝宝|亲子|启蒙|幼儿园|早教|律动| nursery|哄睡|摇篮"
                    + "|小燕子|两只老虎|小星星|小兔子|拔萝卜|数鸭子|小毛驴|上学歌|拍手歌|丢手绢|找朋友|春晓|咏鹅|蜗牛与黄鹂");
    private int connectionEpoch;
    private int volumeLevel = 6;
    private int reconnectAttempts;
    private Runnable reconnectTask;
    private volatile boolean destroyed;
    private volatile boolean ready;
    private volatile boolean enabled;
    private volatile boolean audioReady;
    private volatile boolean outputPending;
    private volatile boolean outputMedia;
    /** The current sentence was spoken over a still-running song. */
    private volatile boolean duckedMedia;
    /** Media token handed back after a ducked sentence, awaiting RESUMED/REJECTED. */
    private volatile long duckResumeToken;
    private volatile long outputToken;
    private long sceneToken;
    private String motionRetryCue;
    private int motionRetryFace, motionRetryCount;
    private final Runnable motionRetry = new Runnable() {
        @Override public void run() {
            if (destroyed || motionRetryCue == null) return;
            if (sendScene(state.generation(), motionRetryFace, motionRetryCue)) {
                Log.i(TAG, "MOTION_CUE retry_ok cue=" + motionRetryCue + " tries=" + motionRetryCount);
                motionRetryCue = null; motionRetryCount = 0; return;
            }
            if (++motionRetryCount > 10) {
                Log.i(TAG, "MOTION_CUE retry_gave_up cue=" + motionRetryCue);
                motionRetryCue = null; motionRetryCount = 0; return;
            }
            main.postDelayed(this, 250L);
        }
    };
    private long interactionMotionToken;
    private String interactionMotionCue;
    private int selectedFace = 102;
    private Runnable outputDeadline;
    private Observer observer;
    // Process-local display ownership; no Binder, cross-package permission or settings file.
    // Identity avoids a retiring console's onDestroy clearing its successor.
    private static volatile Object consoleOwner;
    private static volatile CoreService self;
    static synchronized void consoleVisible(Object owner, boolean visible) {
        if (visible) consoleOwner = owner;
        else if (consoleOwner == owner) consoleOwner = null;
        // Opening the settings page is an interaction: without this the console could be
        // opened while the service still believed it was asleep, leaving a bright page on
        // top of a muted robot that would never sleep again.
        CoreService s = self;
        if (s == null) return;
        if (visible) {
            s.wakeFromSleep("console");
        } else if (consoleOwner == null) {
            // A console that closes while the device is asleep hands the panel straight back
            // to the sleeping face; waiting for the next idle tick left it lit for 15s.
            final CoreService target = s;
            target.main.post(new Runnable() {
                @Override public void run() { target.sendSleepFace(); }
            });
        }
    }
    private String lastStatus = "准备离线资源和本地模块";
    private LlmBridge chatBridge;

    @Override public void onCreate() {
        super.onCreate();
        self = this;
        router.setWeatherModuleEnabled(true);
        router.setNaviOnlyMusic(true);
        controller = new CoreController(router, state, this);
        controller.rememberNavi(getSharedPreferences("core", MODE_PRIVATE).getString(LAST_NAVI_ID, ""));
        chatBridge = new LlmBridge(VoiceConfig.load(), main, new LlmBridge.Callback() {
            @Override public void onChat(long token, LlmBridge.Reply reply, int latencyMs) {
                if (reply == null || !reply.hasTool()) {
                    controller.chatResult(token, reply == null ? null : reply.text, latencyMs);
                    return;
                }
                Log.i(TAG, "CHAT_TOOL name=" + reply.tool);
                Decision d;
                try { d = canonicalDecision(reply.tool, reply.args, chatAskText); }
                catch (RuntimeException e) { d = null; }
                controller.toolResult(token, d, SystemClock.elapsedRealtime());
            }
        });
        controller.setChat(this);
        final String selfTest = VoiceConfig.load().selfTest();
        if (selfTest.length() > 0) {
            main.postDelayed(new Runnable() {
                @Override public void run() {
                    Log.i(TAG, "SELFTEST ask=" + selfTest);
                    wakeFromKeyword();
                    main.postDelayed(new Runnable() {
                        @Override public void run() {
                            controller.accept(selfTest, controller.revision(), SystemClock.elapsedRealtime(), System.currentTimeMillis(), battery());
                        }
                    }, 1600);
                }
            }, 6000);
        }
        mic = new MicCapture(this);
        kws = new KwsDetector(this, this);
        kws.start();
        // Start the idle clock with the service, not with the first wake: a robot that
        // boots and is never spoken to must still go dark instead of draining all night.
        lastActivityAt = SystemClock.elapsedRealtime();
        main.postDelayed(idleCheck, PowerPolicy.TICK_MS);
        steward = new AndroidSteward(this, main, this);
        voiceClient = new VoiceClient(this);
        router.setExtension(new MemoryStore(this, steward.engine()));
        enabled = getSharedPreferences("core", MODE_PRIVATE).getBoolean("enabled", false);
        PowerManager power = (PowerManager)getSystemService(POWER_SERVICE);
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "xiaobai:offline-core");
        startForeground(7, notification());
        connectModules();
        connectInput();
        worker.execute(new Initialize(this));
    }
    private void connectModules() {
        invalidateCapture();
        connectionEpoch++;
        if (audio != null) audio.close();
        if (hardware != null) hardware.close();
        audioReady = false;
        audio = new ModuleClient(this, main, new AudioEvents(this, connectionEpoch));
        hardware = new ModuleClient(this, main, new HardwareEvents(this));
        audio.connect(LocalProtocol.AUDIO_SERVICE);
        hardware.connect(LocalProtocol.HARDWARE_SERVICE);
    }
    private void connectInput() {
        if (destroyed) return;
        int epoch = ++inputEpoch;
        if (input != null) input.close();
        input = new ModuleClient(this, main, new InputEvents(this, epoch));
        input.connect(LocalProtocol.INPUT_SERVICE);
    }
    private void retryInput() {
        if (destroyed || inputReconnect != null || inputRetries >= 5) return;
        inputReconnect = new InputReconnect(this, inputEpoch);
        main.postDelayed(inputReconnect, Math.min(30000L, 1000L << inputRetries++));
    }
    private Notification notification() {
        PendingIntent launch = PendingIntent.getActivity(this, 0, new Intent(this, CoreActivity.class), PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this).setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("公子小哥 · 离线底座").setContentText("本地轻耦合模块；头部运动关闭")
                .setContentIntent(launch).setOngoing(true).build();
    }
    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent != null && LocalProtocol.CORE_COMMAND_ACTION.equals(intent.getAction())) {
            String text = intent.getStringExtra(LocalProtocol.EXTRA_TEXT);
            if (text != null && !text.trim().isEmpty()) {
                // Root-only diagnostic (the receiver is not exported): decode a 16 kHz
                // mono PCM16 WAV with both providers and log text + timing, so local
                // wake recognition can be measured without speaking into the device.
                if (text.startsWith("ASRPROBE:")) probe(text.substring(9).trim());
                else if (text.startsWith("KWSPROBE:")) {
                    final KwsDetector detector = kws;
                    final String path = text.substring(9).trim();
                    new Thread(new Runnable() { @Override public void run() {
                        Log.i(TAG, detector == null ? "KWSPROBE no_detector" : detector.probe(path));
                    } }, "kws-probe").start();
                }
                else if (text.startsWith("KWSFEED:")) {
                    // Self-test of the live path: inject frames into the same queue the mic
                    // feed uses, so wake -> session -> reply can be exercised with no human.
                    final KwsDetector detector = kws;
                    final String path = text.substring(8).trim();
                    new Thread(new Runnable() { @Override public void run() {
                        if (detector == null) { Log.i(TAG, "KWSFEED no_detector"); return; }
                        short[] pcm = KwsDetector.readWav16(new java.io.File(path));
                        if (pcm == null || pcm.length == 0) { Log.i(TAG, "KWSFEED bad_wav"); return; }
                        Log.i(TAG, "KWSFEED begin samples=" + pcm.length);
                        kwsFeedPaused = true;
                        try { Thread.sleep(300L); } catch (InterruptedException e) { kwsFeedPaused = false; return; }
                        for (int offset = 0; offset < pcm.length; offset += 512) {
                            int n = Math.min(512, pcm.length - offset);
                            short[] frame = new short[n];
                            System.arraycopy(pcm, offset, frame, 0, n);
                            detector.feed(frame, n);
                            try { Thread.sleep(20L); } catch (InterruptedException e) { kwsFeedPaused = false; return; }
                        }
                        try { Thread.sleep(1500L); } catch (InterruptedException ignored) { }
                        kwsFeedPaused = false;
                        Log.i(TAG, "KWSFEED done");
                    } }, "kws-feed").start();
                }
                else if (text.startsWith("MICFEED:")) {
                    // Self-test of the *streaming* path: push a WAV through chunk(), the same
                    // entry the microphone feeds, then close the turn with segment().
                    final String path = text.substring(8).trim();
                    new Thread(new Runnable() { @Override public void run() {
                        short[] pcm = KwsDetector.readWav16(new java.io.File(path));
                        if (pcm == null || pcm.length == 0) { Log.i(TAG, "MICFEED bad_wav"); return; }
                        long epoch = captureEpoch;
                        Log.i(TAG, "MICFEED begin samples=" + pcm.length + " stream=" + streamOpen);
                        for (int offset = 0; offset < pcm.length; offset += 512) {
                            int n = Math.min(512, pcm.length - offset);
                            short[] frame = new short[n];
                            System.arraycopy(pcm, offset, frame, 0, n);
                            chunk(frame, n, epoch);
                            // 512 samples = 32 ms of audio; the mic delivers them at real time.
                            // Uploading faster puts a backlog on the server, and finishStream()
                            // then waits for that backlog to drain (measured 3.7 s instead of 2.4 s).
                            try { Thread.sleep(32L); } catch (InterruptedException ignored) { }
                        }
                        Log.i(TAG, "MICFEED fed fed_at=" + streamFedAt + " open=" + streamOpen);
                        segment(pcm, epoch, SystemClock.elapsedRealtime());
                        Log.i(TAG, "MICFEED segment");
                    } }, "mic-feed").start();
                }
                else if (text.startsWith("SEGPROBE:")) {
                    // Self-test of the decode path: hand a WAV to the same segment() entry
                    // the VAD uses, so ASR_STAGES/ASR_HEARD/ROUTE can be checked headlessly.
                    final String path = text.substring(9).trim();
                    new Thread(new Runnable() { @Override public void run() {
                        short[] pcm = KwsDetector.readWav16(new java.io.File(path));
                        if (pcm == null || pcm.length == 0) { Log.i(TAG, "SEGPROBE bad_wav"); return; }
                        Log.i(TAG, "SEGPROBE begin samples=" + pcm.length);
                        segment(pcm);
                        Log.i(TAG, "SEGPROBE submitted");
                    } }, "seg-probe").start();
                }
                else if (text.startsWith("ASRSTREAM:")) {
                    String argument = text.substring(10).trim();
                    if (argument.equals("on") || argument.equals("off")) {
                        boolean on = argument.equals("on");
                        getSharedPreferences("core", MODE_PRIVATE).edit().putBoolean("asr_stream", on).commit();
                        Log.i(TAG, "ASR_STREAM switch=" + on);
                    } else streamProbe(argument, false);
                }
                else if (text.startsWith("ASRWARM:")) streamProbe(text.substring(8).trim(), true);
                else text(text);
            }
        }
        if (steward != null) steward.start(intent);
        return START_STICKY;
    }
    private void probe(final String path) {
        new Thread(new Runnable() { @Override public void run() {
            String localText = "?", cloudText = "-";
            long cloudMs = -1, localMs = -1;
            try {
                File file = new File(path);
                if (!file.isFile()) { Log.i(TAG, "ASR_PROBE missing " + path); return; }
                byte[] raw = new byte[(int) file.length()];
                java.io.FileInputStream in = new java.io.FileInputStream(file);
                try { int read = 0; while (read < raw.length) { int n = in.read(raw, read, raw.length - read); if (n <= 0) break; read += n; } }
                finally { in.close(); }
                int offset = 44;
                if (raw.length < offset + 320) { Log.i(TAG, "ASR_PROBE short " + raw.length); return; }
                short[] pcm = new short[(raw.length - offset) / 2];
                for (int i = 0; i < pcm.length; i++)
                    pcm[i] = (short) ((raw[offset + i * 2] & 0xff) | (raw[offset + i * 2 + 1] << 8));
                if (diagnosticCloudAllowed() && voiceClient != null && voiceClient.ready()) {
                    long t0 = SystemClock.elapsedRealtime();
                    try { cloudText = voiceClient.transcribe(pcm, pcm.length); } catch (Exception ignored) { cloudText = "err"; }
                    cloudMs = SystemClock.elapsedRealtime() - t0;
                }
                NativeAsr decoder = asr;
                if (decoder != null) {
                    long t0 = SystemClock.elapsedRealtime();
                    try { localText = decoder.decode(pcm, pcm.length); } catch (Exception e) { localText = "err:" + e.getClass().getSimpleName(); }
                    localMs = SystemClock.elapsedRealtime() - t0;
                } else { localText = "no-model"; }
            } catch (Exception e) { Log.i(TAG, "ASR_PROBE failed " + e); }
            Log.i(TAG, "ASR_PROBE file=" + new File(path).getName() + " cloud_ms=" + cloudMs
                    + " cloud=\"" + cloudText + "\" local_ms=" + localMs + " local=\"" + localText + "\"");
        } }, "asr-probe").start();
    }
    /**
     * 流式对照测量：按真实时间喂完整段音频（模拟说话），再取最终文本。
     * 关键指标 after_last_frame_ms —— 也就是“说完到出文字”的真实等待。
     */
    private void streamProbe(final String path, final boolean warm) {
        new Thread(new Runnable() { @Override public void run() {
            VoiceClient client = voiceClient;
            if (client == null || !client.ready()) { Log.i(TAG, "ASR_STREAM_PROBE no-client"); return; }
            short[] pcm = null;
            try {
                File file = new File(path);
                if (!file.isFile()) { Log.i(TAG, "ASR_STREAM_PROBE missing " + path); return; }
                byte[] raw = new byte[(int) file.length()];
                java.io.FileInputStream in = new java.io.FileInputStream(file);
                try { int read = 0; while (read < raw.length) { int n = in.read(raw, read, raw.length - read); if (n <= 0) break; read += n; } }
                finally { in.close(); }
                int offset = 44;
                if (raw.length < offset + 320) { Log.i(TAG, "ASR_STREAM_PROBE short"); return; }
                pcm = new short[(raw.length - offset) / 2];
                for (int i = 0; i < pcm.length; i++)
                    pcm[i] = (short) ((raw[offset + i * 2] & 0xff) | (raw[offset + i * 2 + 1] << 8));
            } catch (Exception e) { Log.i(TAG, "ASR_STREAM_PROBE read failed " + e); return; }
            if (!client.beginStream()) { Log.i(TAG, "ASR_STREAM_PROBE begin failed"); return; }
            // warm=true 模拟“应答音期间已建好连接”的现场情形。
            if (warm) SystemClock.sleep(1000);
            int chunk = 640; // 20ms，模拟采集分片
            for (int offset = 0; offset < pcm.length; offset += chunk) {
                int size = Math.min(chunk, pcm.length - offset);
                short[] part = new short[size];
                System.arraycopy(pcm, offset, part, 0, size);
                client.feedStream(part, size);
                SystemClock.sleep(20);
            }
            long lastFrameAt = SystemClock.elapsedRealtime();
            String text = client.finishStream();
            Log.i(TAG, "ASR_STREAM_PROBE audio_ms=" + (pcm.length * 1000 / 16000)
                    + " after_last_frame_ms=" + (SystemClock.elapsedRealtime() - lastFrameAt)
                    + " text=\"" + text + "\"");
        } }, "asr-stream-probe").start();
    }
    @Override public String stewardCommand(String text, long wallMs) {
        return steward == null ? "管家模块未就绪。" : steward.command(text, wallMs);
    }
    @Override public boolean stewardBusy() {
        return outputPending || controller.physicalBusy(SystemClock.elapsedRealtime()) || decoding.get()
                || vadDuck;
    }
    @Override public boolean stewardAvailable() { return !destroyed && audioReady; }
    @Override public void stewardSpeak(String text, boolean alarm) {
        controller.announce(text, SystemClock.elapsedRealtime(), alarm);
    }
    @Override public void stewardStop() { controller.stop(SystemClock.elapsedRealtime()); }
    @Override public void stewardStatus(String text) { status(text); }
    @Override public void stewardQuietChanged() { updateDuck(); }
    @Override public IBinder onBind(Intent intent) { return binder; }
    void observe(Observer value) { observer = value; if (observer != null) observer.status(lastStatus); }
    void clearObserver(Observer value) { if (observer == value) observer = null; }
    boolean ready() { return ready && audioReady; }
    boolean listening() { return enabled; }

    // G16: CoreService remains the only settings writer. These local Binder/UI
    // methods run on the main owner, independent of ASR/audio/module readiness.
    // They never route text, connect weather, change listening or cancel output.
    static final class WeatherSettings {
        final String city, timezone;
        final boolean coordinates, malformed;
        WeatherSettings(String city, String timezone, boolean coordinates, boolean malformed) {
            this.city = city; this.timezone = timezone;
            this.coordinates = coordinates; this.malformed = malformed;
        }
    }
    static final class WeatherSettingsResult {
        final WeatherSettings settings;
        final boolean accepted, persisted;
        final String message;
        WeatherSettingsResult(WeatherSettings settings, boolean accepted, boolean persisted, String message) {
            this.settings = settings; this.accepted = accepted;
            this.persisted = persisted; this.message = message;
        }
    }
    private void settingsOwner() {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("main_thread_required");
    }
    boolean networkWeatherEnabled() {
        settingsOwner();
        try { return getSharedPreferences("core", MODE_PRIVATE).getBoolean("weather_network_location", false); }
        catch (ClassCastException e) { return false; }
    }
    WeatherSettingsResult setNetworkWeather(boolean enabled) {
        settingsOwner();
        if (destroyed) return settingsRejected("服务已停止，请重新打开设置");
        return commitWeatherSettings(getSharedPreferences("core", MODE_PRIVATE).edit()
                .putBoolean("weather_network_location", enabled), enabled
                ? "已开启网络粗定位；后续查询优先网络地点，失败使用保存城市"
                : "已关闭网络定位；后续查询使用保存城市");
    }
    WeatherSettings weatherSettings() {
        settingsOwner();
        android.content.SharedPreferences prefs = getSharedPreferences("core", MODE_PRIVATE);
        String city = "", zone = "Asia/Shanghai";
        boolean malformed = false;
        try { city = prefs.getString("weather_city", ""); }
        catch (ClassCastException e) { malformed = true; }
        try { zone = prefs.getString("weather_timezone", "Asia/Shanghai"); }
        catch (ClassCastException e) { malformed = true; }
        if (city == null) { city = ""; malformed = true; }
        if (zone == null) { zone = "Asia/Shanghai"; malformed = true; }
        return new WeatherSettings(city, zone,
                prefs.contains("weather_latitude") || prefs.contains("weather_longitude"), malformed);
    }
    private WeatherSettingsResult settingsRejected(String message) {
        return new WeatherSettingsResult(weatherSettings(), false, false, message);
    }
    WeatherSettingsResult saveWeatherSettings(String city, String timezone) {
        settingsOwner();
        if (destroyed) return settingsRejected("服务已停止，请重新打开设置");
        city = city == null ? "" : city.trim();
        timezone = timezone == null ? "" : timezone.trim();
        // Match the weather provider's city shape; validate locally, no geocoding.
        if (city.length() < 1 || city.length() > 64 || !city.matches("[\\p{L}\\p{M} .'-]+")
                || !city.matches(".*\\p{L}.*"))
            return settingsRejected("请输入 1–64 字的城市名称（文字、空格、点、连字符或单引号）");
        try { com.xiaobai.module.WeatherDates.zone(timezone); }
        catch (IllegalArgumentException e) {
            return settingsRejected("请输入有效的天气时区，例如 Asia/Shanghai；区分大小写");
        }
        android.content.SharedPreferences.Editor edit = getSharedPreferences("core", MODE_PRIVATE).edit();
        edit.putString("weather_city", city).putString("weather_timezone", timezone);
        // A city-only edit must not inherit coordinates for an earlier location.
        edit.remove("weather_latitude").remove("weather_longitude");
        return commitWeatherSettings(edit, "已保存天气设置；仅后续天气查询使用");
    }
    WeatherSettingsResult clearWeatherSettings() {
        settingsOwner();
        if (destroyed) return settingsRejected("服务已停止，请重新打开设置");
        android.content.SharedPreferences.Editor edit = getSharedPreferences("core", MODE_PRIVATE).edit();
        edit.remove("weather_city").remove("weather_timezone")
                .remove("weather_latitude").remove("weather_longitude").remove("weather_network_location");
        return commitWeatherSettings(edit, "已清除天气地点并关闭网络定位；后续查询请明确城市");
    }
    private WeatherSettingsResult commitWeatherSettings(android.content.SharedPreferences.Editor edit, String success) {
        boolean persisted;
        try { persisted = edit.commit(); }
        catch (RuntimeException e) { persisted = false; }
        // Android updates memory before the disk result. Never claim rollback on
        // false: read back the actual in-process values and expose uncertainty.
        return new WeatherSettingsResult(weatherSettings(), true, persisted, persisted ? success
                : "持久化未确认；界面显示当前内存值，后续查询可能已使用；请重试并在重启后复核");
    }
    void setListening(boolean value) {
        if (destroyed) return;
        if (value && (!ready || !audioReady)) { status("离线资源或播放器尚未就绪，监听保持关闭"); return; }
        enabled = value;
        getSharedPreferences("core", MODE_PRIVATE).edit().putBoolean("enabled", value).apply();
        if (value) {
            if (!wakeLock.isHeld()) wakeLock.acquire();
            if (kws != null) kws.start();
            mic.start(); status("本地监听中，唤醒词：小白小白（也可喊公子小哥、报纸小哥）；播放由独立模块处理");
        } else {
            mic.stop(); if (kws != null) kws.stop(); controller.stop(SystemClock.elapsedRealtime());
            if (wakeLock.isHeld()) wakeLock.release();
            status("监听关闭，独立本地模块待使用");
        }
    }
    private void maybeListen() { if (enabled && ready && audioReady) setListening(true); }
    void text(String text) {
        if (!ready() || destroyed) { status("资源或播放器模块未就绪"); return; }
        wakeFromSleep("text");
        lastActivityAt = SystemClock.elapsedRealtime();
        controller.accept(text, controller.revision(), SystemClock.elapsedRealtime(), System.currentTimeMillis(), battery());
    }
    void physicalStop() { if (!destroyed && controller != null) controller.stop(SystemClock.elapsedRealtime()); }
    private void physicalInput(int kind) {
        if (destroyed || controller == null) return;
        if (kind == LocalProtocol.INPUT_STOP) { physicalStop(); return; }
        // A physical key is an interaction in its own right: clear the sleep state first.
        // The sleep gate lives in sendScene/sendAttention, so without this the key's own
        // acknowledgement ("在呢" / "别挠我痒痒") is silently dropped and the head seems dead.
        wakeFromSleep("press");
        lastActivityAt = SystemClock.elapsedRealtime();
        if (kind == LocalProtocol.INPUT_PRESS) {
            // 双击必须先判：否则第二下会落进“说话中按键=停止”分支被吃掉。
            if (controller.tap(SystemClock.elapsedRealtime())) return;
            if (controller.physicalBusy(SystemClock.elapsedRealtime())) { physicalStop(); return; }
        }
        if ((kind == LocalProtocol.INPUT_WAKE || kind == LocalProtocol.INPUT_PRESS)
                && enabled && ready() && audio != null && audio.ready())
            controller.physicalWake(SystemClock.elapsedRealtime());
        // A key never changes enabled preferences, starts capture or acquires a wake lock.
    }
    private int battery() {
        Intent current = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (current == null) return -1;
        int level = current.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = current.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        int status = current.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        boolean charging = current.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                || status == BatteryManager.BATTERY_STATUS_CHARGING
                || status == BatteryManager.BATTERY_STATUS_FULL;
        router.setCharging(charging);
        return level >= 0 && scale > 0 ? Math.min(100, (int)(level * 100L / scale)) : -1;
    }
    /**
     * Last-resort net for a lost module event: nothing here plays longer than 45 minutes,
     * so a song that has "played" that long without any event is a stuck flag, and a stuck
     * flag blocks sleep forever (observed: media=true for 70 minutes, panel held awake).
     */
    private static final long MEDIA_STALE_MS = 45 * 60 * 1000L;
    private long mediaSeenSince;
    private void mediaStaleCheck(long now) {
        if (!state.media() || state.paused()) { mediaSeenSince = 0L; return; }
        if (mediaSeenSince == 0L) { mediaSeenSince = now; return; }
        if (now - mediaSeenSince < MEDIA_STALE_MS) return;
        Log.i(TAG, "MEDIA_STALE media_ms=" + (now - mediaSeenSince) + " gen=" + state.generation());
        mediaSeenSince = 0L;
        cancelOutput();
        sendScene(Math.max(1L, state.generation()), 102, "hold");
    }

    /**
     * Owner policy: stay silent about battery unless it is actually running out.
     * No announcement at 100% or while charging; one reminder below 20%, repeated
     * only after the pack has been back above 25% and four hours have passed.
     */
    private void batteryReminder(long now) {
        int percent = battery();
        if (percent < 0) return;
        if (percent >= LOW_BATTERY_PERCENT + 5) lowBatteryArmed = true;
        if (!lowBatteryArmed || percent >= LOW_BATTERY_PERCENT) return;
        if (router.charging() || state.media() || state.hasOutput() || outputPending) return;
        if (lowBatterySpokeAt != 0 && now - lowBatterySpokeAt < LOW_BATTERY_GAP_MS) return;
        lowBatterySpokeAt = now;
        lowBatteryArmed = false;
        Log.i(TAG, "LOWBAT_ANNOUNCE percent=" + percent);
        controller.announce("电量不多了，还剩百分之" + percent + "，记得充电哦。", now, false);
    }
    private void status(String text) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post(new StatusTask(this, text)); return; }
        if (destroyed) return;
        lastStatus = text;
        if (observer != null) observer.status(text);
        Log.i(TAG, "STATE=" + text);
    }
    /** A muted STREAM_MUSIC looks exactly like a dead robot: always clear it after volume work. */
    private void ensureAudible() {
        try {
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            if (am != null) am.setStreamMute(android.media.AudioManager.STREAM_MUSIC, false);
        } catch (RuntimeException ignored) { }
    }
    /** Audible failure marker: a silent robot is indistinguishable from a crashed one. */
    private void failureTone() {
        try {
            final android.media.ToneGenerator tone = new android.media.ToneGenerator(
                    android.media.AudioManager.STREAM_MUSIC, 80);
            tone.startTone(android.media.ToneGenerator.TONE_PROP_BEEP2, 420);
            main.postDelayed(new Runnable() {
                @Override public void run() { try { tone.release(); } catch (RuntimeException ignored) { } }
            }, 900L);
        } catch (RuntimeException ignored) { }
    }
    @Override public void show(int face, String text) {
        // The controller reports a missing local voice through this exact face/text pair;
        // add a beep so the user hears that something went wrong instead of silence.
        if (face == 120 && text != null && text.startsWith("本地声音")) failureTone();
        selectedFace = face;
        status(text);
        // While a mood is young, do not repaint the neutral idle face over it.
        if (face == 102 && SystemClock.elapsedRealtime() < moodUntil) return;
        // Only the neutral reset used to be pushed, so every richer face was computed and
        // discarded: the screen stayed on the listening face. Push the chosen face too.
        boolean neutral = face == 102;
        if ((!outputPending || !neutral) && !destroyed) {
            if (!sendScene(state.generation(), face, "hold") && !neutral)
                main.postDelayed(new FaceRetry(this, face), 400L);
            if (!neutral) {
                moodUntil = SystemClock.elapsedRealtime() + 4000L;
                Log.i(TAG, "EMOTION face=" + face + " name=" + Emotion.name(face));
            }
        }
    }
    @Override public void motion(int face, String cue, String statusText) {
        selectedFace = face;
        status(statusText);
        if (cue != null && ("turn_left".equals(cue) || "turn_right".equals(cue))) {
            // Turn on the spoken command itself. Handing the cue to the audio timeline meant
            // it only moved if a STARTED event arrived while the pending slot was free; in
            // practice the cue was dropped and the head never turned.
            interactionMotionToken = 0;
            interactionMotionCue = null;
            boolean sent = sendScene(state.generation(), face, cue);
            Log.i(TAG, "MOTION_CUE cue=" + cue + " face=" + face + " sent=" + sent);
            if (!sent) {
                // The module service rebuilds itself now and then; the cue must not be lost
                // just because the binder was busy for a moment.
                motionRetryCue = cue; motionRetryFace = face; motionRetryCount = 0;
                main.removeCallbacks(motionRetry);
                main.postDelayed(motionRetry, 250L);
            }
        }
        // Side gestures are consumed once, on actual STARTED, by the timeline.
        if ("turn_center".equals(cue)) {
            boolean sent = sendScene(state.generation(), face, cue);
            Log.i(TAG, "MOTION_CUE cue=turn_center sent=" + sent);
            if (!sent) {
                // Boot centring must survive a module that is still binding.
                motionRetryCue = cue; motionRetryFace = face; motionRetryCount = 0;
                main.removeCallbacks(motionRetry);
                main.postDelayed(motionRetry, 250L);
            }
        }
    }
    private static Bundle request(int op, long token) {
        Bundle value = new Bundle(); value.putInt("op", op); value.putLong("generation", token); return value;
    }
    private void clearDeadline() {
        if (outputDeadline != null) main.removeCallbacks(outputDeadline);
        outputDeadline = null;
    }
    @Override public void cancelOutput() { cancelOutput(false); }
    @Override public void cancelOutput(boolean keepMedia) {
        // A reply over a song keeps the song: no STOP, no title clear, no idle face.
        // The audio module ducks it and reports the sentence on its own generation.
        duckedMedia = keepMedia;
        if (!destroyed && !keepMedia) NowPlaying.clear();
        if (steward != null) steward.cancelled();
        invalidateCapture();
        if (weatherToken != 0) status("天气取消 generation=" + weatherToken);
        pendingWeather = null; weatherToken = 0;
        if (weather != null) weather.cancel();
        if (musicToken != 0) status("点歌取消 generation=" + musicToken);
        pendingMusicKeyword = null; musicToken = 0;
        if (musicClient != null) musicClient.cancel();
        clearDeadline(); outputPending = false; outputMedia = false; outputToken = 0;
        // Stopping locally must also clear the shared media flag: a stop whose module
        // event never arrives used to leave state.media() true, which blocks sleep.
        // Never route this through controller.stop(): that calls cancelOutput() again
        // and the two re-entered each other until StackOverflowError (core died 3x and
        // the panel went black on every wake). Clear the flags in place instead.
        if (!keepMedia) state.dropOutputFlags();
        if (!keepMedia && !destroyed && audioReady) audio.send(request(LocalProtocol.STOP, state.generation()), null);
        interactionMotionCue = null; interactionMotionToken = 0;
        // Every hardware command must carry the same monotonic base (sceneToken, wall clock):
        // the module gate rejects any token older than the one it last accepted, so sending
        // STOP with the small state counter after a SCENE/ VOLUME was accepted is always
        // refused -> the client unbinds and rebinds, which cost ~1.8 s on every turn and
        // dropped the first face update of the next command.
        if (!keepMedia && !destroyed && hardware != null && hardware.ready())
            hardware.send(request(LocalProtocol.STOP, sceneToken()), null);
        if (!keepMedia) sendScene(state.generation(), 102, "hold");
    }
    private synchronized void expectOutput(long token, boolean media, long timeout) {
        clearAttention();
        // Includes the first weather response, whose controller revision is unchanged.
        if (!media) invalidateCapture();
        clearDeadline();
        // Never let our own voice become the pre-roll of the next wake hit.
        synchronized (preRoll) { preRollFilled = 0; }
        outputToken = token; outputPending = true; outputMedia = media;
        vadLatch = false;
        if (token > sceneToken) {
            timeline.select(token, LocalProtocol.face(selectedFace) ? selectedFace : 104, !media);
            sceneToken = token;
            if (!media && interactionMotionToken == token && interactionMotionCue != null)
                timeline.interactiveMotion(token, interactionMotionCue);
            if (interactionMotionToken != token) interactionMotionCue = null;
        }
        outputDeadline = new OutputTimeout(this, token); main.postDelayed(outputDeadline, timeout);
    }
    /** 未知问题 → 云端对话；模块不可用时立刻走本地敷衍，避免整句没声。 */
    @Override public void askChat(String text, long token) {
        if (destroyed) { controller.chatResult(token, null, 0); return; }
        chatAskText = text == null ? "" : text;
        if (chatBridge != null && chatBridge.enabled()) {
            Log.i(TAG, "CHAT_ASK len=" + text.length());
            chatBridge.ask(text, token);
        } else {
            Log.i(TAG, "CHAT_OFF local_fallback");
            controller.chatResult(token, null, 0);
        }
    }

    /** 本轮云端对话的原句：用来拒绝模型凭空编造的城市名。 */
    private volatile String chatAskText = "";

    /** 工具调用 → 规范中文话术 → 复用既有路由与执行链（安全门、兜底全复用）。包级可见便于测试。 */
    Decision canonicalDecision(String tool, String argsJson) {
        return canonicalDecision(tool, argsJson, null);
    }

    Decision canonicalDecision(String tool, String argsJson, String userText) {
        JSONObject a;
        try { a = new JSONObject(argsJson == null || argsJson.trim().isEmpty() ? "{}" : argsJson); }
        catch (Exception e) { return null; }
        String u = canonicalUtterance(tool, a, userText);
        if (u == null || u.length() == 0) return null;
        status("工具路由 tool=" + tool + " 话术=" + u);
        return router.route(u, true, false, System.currentTimeMillis(), battery());
    }

    static String canonicalUtterance(String tool, JSONObject a) {
        return canonicalUtterance(tool, a, null);
    }

    /** 模型常把唤醒词一起塞进标题（“播放小白小白小星星”），统一剥掉，别拿它去搜歌。 */
    static String scrubWake(String text) {
        if (text == null) return "";
        String value = text.replace("小白小白", "").replace("公子小哥", "");
        value = value.replaceFirst("^(?:喂|哎|诶|请)[，,、\\s]*", "");
        // 模型常把动词也塞进 query（“点播虫儿飞”），Navidrome 按标题精确匹配会查不到。
        value = value.replaceFirst("^(?:给我|帮我)?(?:播放|播播放|点播|点歌|来一首|我想听)(?:一首|首)?", "");
        return value.trim();
    }

    static String canonicalUtterance(String tool, JSONObject a, String userText) {
        if (tool == null || a == null) return null;
        if ("play_music".equals(tool)) {
            if (a.optBoolean("children", false)) return "播放儿歌";
            String q = scrubWake(a.optString("query", "").trim());
            return q.isEmpty() ? "播放音乐" : "播放" + q;
        }
        if ("tell_story".equals(tool)) {
            String name = scrubWake(a.optString("name", "").trim());
            return name.isEmpty() ? "讲个故事" : "讲" + name + "的故事";
        }
        if ("get_weather".equals(tool)) {
            String city = a.optString("city", "").trim();
            String when = a.optString("when", "今天").trim();
            if (when.isEmpty()) when = "今天";
            if (!(when.equals("今天") || when.equals("明天") || when.equals("后天")
                    || when.equals("大后天") || when.equals("未来七天"))) when = "今天";
            // 模型会把“本地/家里”当成城市名（实测出过 “小白的家”），只接受像地名的短词。
            if (city.length() > 8 || city.contains("的") || city.contains("家")
                    || city.contains("本地") || city.contains("这里") || city.contains("这儿")
                    || city.contains("当前")) city = "";
            // 只认用户亲口说过的城市：模型会编“云城区”“小白的家”这类地名。
            if (city.length() > 0) {
                String key = city.replace("市", "").replace("区", "").replace("县", "");
                if (userText == null || !userText.contains(key)) city = "";
                else city = key;
            }
            return city + when + "天气";
        }
        if ("set_alarm".equals(tool)) {
            int hour = a.optInt("hour", -1), minute = a.optInt("minute", 0);
            if (hour < -1 || hour > 23 || minute < 0 || minute > 59) return null;
            String date = a.optString("date", "明天").trim();
            // 相对时间被模型塞进 set_alarm（date=now/hour=0）时，按分钟解释为提醒。
            boolean relative = date.equals("now") || date.equals("现在") || date.equals("马上")
                    || date.equals("相对") || (hour <= 0 && minute > 0 && !date.equals("每天"));
            if (relative) {
                int minutes = hour > 0 ? hour * 60 + minute : minute;
                return minutes >= 1 && minutes <= 120 ? minutes + "分钟后提醒我" : null;
            }
            if (hour < 0) return null;
            if (!(date.equals("今天") || date.equals("明天") || date.equals("后天") || date.equals("每天"))) date = "明天";
            String min = minute == 30 ? "半" : minute == 15 ? "一刻" : minute == 45 ? "三刻" : minute > 0 ? minute + "分" : "";
            return date + hour + "点" + min + "的闹钟";
        }
        if ("remind_in".equals(tool)) {
            int minutes = a.optInt("minutes", 0);
            if (minutes < 1 || minutes > 120) return null;
            return minutes + "分钟后提醒我";
        }
        if ("list_alarms".equals(tool)) return "查询闹钟";
        if ("set_volume".equals(tool)) {
            String dir = a.optString("direction", "").trim();
            if ("up".equals(dir)) return "音量大一点";
            if ("down".equals(dir)) return "音量小一点";
            int level = a.optInt("level", -1);
            if (level < 1 || level > 15) return null;
            return "音量调到" + level;
        }
        if ("turn_head".equals(tool)) {
            String dir = a.optString("direction", "").trim().toLowerCase();
            if (dir.equals("left") || dir.equals("左") || dir.equals("左边") || dir.equals("向左")) return "向左看";
            if (dir.equals("right") || dir.equals("右") || dir.equals("右边") || dir.equals("向右")) return "向右看";
            if (dir.equals("center") || dir.equals("正前") || dir.equals("中间") || dir.equals("回正")) return "回正";
            return null;
        }
        if ("stop_media".equals(tool)) return "停止";
        return null;
    }
    @Override public void queryWeather(String text, long token) {
        if (destroyed || !controller.waitingForWeather(token)) return;
        weatherToken = token;
        try {
            String[] intent = LocalRouter.weatherIntent(text);
            if (intent == null) throw new IllegalArgumentException("invalid_intent");
            android.content.SharedPreferences prefs = getSharedPreferences("core", MODE_PRIVATE);
            boolean configured = intent[0].isEmpty();
            String city = configured ? prefs.getString("weather_city", "").trim() : intent[0];
            boolean network = configured && networkWeatherEnabled();
            if (city.isEmpty() && !network) {
                weatherFailure(token, "location_required", "请告诉我城市，例如上海明天天气。", 104); return;
            }
            // Explicit spoken city > opted-in network location > configured city.
            // No host location, bundled historical location, or raw IP in core preferences.
            String zone = configured ? prefs.getString("weather_timezone", "Asia/Shanghai") : "Asia/Shanghai";
            Double latitude = null, longitude = null;
            if (configured && !city.isEmpty() && (prefs.contains("weather_latitude") || prefs.contains("weather_longitude"))) {
                latitude = Double.valueOf(prefs.getString("weather_latitude", ""));
                longitude = Double.valueOf(prefs.getString("weather_longitude", ""));
                if (latitude.isNaN() || latitude.isInfinite() || longitude.isNaN() || longitude.isInfinite()
                        || latitude < -90 || latitude > 90 || longitude < -180 || longitude > 180)
                    throw new IllegalArgumentException("invalid_coordinates");
            }
            JSONObject fixed = city.isEmpty() ? null : WeatherClient.request(city, latitude, longitude, zone,
                    intent[1], System.currentTimeMillis(), false);
            pendingWeather = network
                    ? new JSONObject().put("version", 1).put("location_mode", "device_ip")
                        .put("when", intent[1].trim().isEmpty() ? "今天" : intent[1]).put("force_refresh", false)
                    : fixed;
            if (network && fixed != null) pendingWeather.put("fallback", fixed);
            if (network && com.xiaobai.module.WeatherContract.nextTwoHours(intent[1]))
                pendingWeather.put("forecast_type", com.xiaobai.module.WeatherContract.HOURLY)
                        .put("hours", com.xiaobai.module.WeatherContract.NEXT_HOURS);
            weatherWhen = intent[1] == null ? "" : intent[1].trim();
            weatherFocus = weatherFocus(text);
            status("天气查询 generation=" + token + " mode=" + (network ? "device_ip" : "city"));
            if (weather == null) weather = new WeatherClient(this, main, new WeatherEvents(this));
            if (weather.ready()) submitWeather();
            else weather.connect(); // Asynchronous bind; WeatherEvents sends the queued request.
        } catch (JSONException | IllegalArgumentException | ClassCastException e) {
            weatherFailure(token, "invalid_request", "请检查天气地点和日期；支持未来两小时逐小时预报，或未来十六天内连续一到七天的日预报。", 104);
        }
    }
    private void submitWeather() {
        if (destroyed || pendingWeather == null || !controller.waitingForWeather(weatherToken)) return;
        JSONObject request = pendingWeather; pendingWeather = null;
        weather.query(request, weatherToken);
    }
    private void weatherFailure(long token, String reason, String speech, int face) {
        if (destroyed || !controller.waitingForWeather(token)) return;
        pendingWeather = null; weatherToken = 0;
        status("天气失败 generation=" + token + " reason=" + reason);
        controller.weatherResult(token, speech, face);
    }
    private static final class WeatherEvents implements WeatherClient.Listener {
        final CoreService owner;
        WeatherEvents(CoreService owner) { this.owner = owner; }
        @Override public void connected() { owner.submitWeather(); }
        @Override public void unavailable(String reason) { failed(owner.weatherToken, reason); }
        @Override public void failed(long token, String reason) {
            owner.weatherFailure(token, reason, "天气查询暂未成功，请稍后再试。", 104);
        }
        @Override public void result(long token, JSONObject value) {
            if (owner.destroyed || !owner.controller.waitingForWeather(token)) return;
            if (!value.optBoolean("ok", false)) { failed(token, value.optString("error", "weather_error")); return; }
            try {
                String forecastKind = value.optString("kind", value.optString("forecast_type", ""));
                boolean hourly = com.xiaobai.module.WeatherContract.HOURLY.equals(forecastKind);
                String speech = value.optString("speech", "").trim();
                // The installed provider build prefixes its speech with the vendor name;
                // the robot should read the forecast, not advertise "和风天气".
                speech = speech.replaceFirst("^和风天气[，,、\\s]*", "");
                // The provider reports dates, not words. Without the spoken day a wrong
                // "tomorrow" still sounds like a correct answer, so name the day asked for.
                String when = owner.weatherWhen;
                String dayWord = when.startsWith("大后天") ? "大后天"
                        : when.startsWith("后天") ? "后天"
                        : when.startsWith("明天") ? "明天" : "";
                // Answer what was asked: 会不会下雨 / 冷不冷 / 多少度 / 未来几天概况,
                // not one fixed template for every phrasing.
                String focused = hourly ? null : focusedDailySpeech(value.getJSONArray("days"), when, owner.weatherFocus);
                if (focused != null) speech = focused;
                else if (!dayWord.isEmpty() && !speech.isEmpty() && !speech.startsWith(dayWord))
                    speech = dayWord + "，" + speech;
                if (speech.isEmpty() && hourly) {
                    speech = formatHourlySpeech(value);
                }
                String source = value.getString("source");
                boolean stale = value.getBoolean("stale");
                if (speech.isEmpty() || speech.length() > 4000
                        || !(source.equals("network") || source.equals("cache") || source.equals("stale_cache"))
                        || stale != source.equals("stale_cache")) throw new JSONException("invalid_speech_source");
                JSONArray days = value.getJSONArray(hourly ? "hours" : "days");
                StringBuilder dates = new StringBuilder();
                for (int i = 0; i < days.length(); i++) {
                    if (i > 0) dates.append(',');
                    JSONObject item = days.getJSONObject(i);
                    dates.append(hourly ? Long.toString(item.has("at_ms") ? item.getLong("at_ms") : item.getLong("time_ms"))
                            : item.getString("date"));
                }
                int face = value.optInt("face", 104);
                if (!LocalProtocol.face(face)) face = 104;
                owner.pendingWeather = null; owner.weatherToken = 0;
                owner.status("天气结果 source=" + source + (hourly ? " forecast_type=hourly times=" : " dates=") + dates + " stale=" + stale
                        + " generation=" + token + " speech=" + speech);
                owner.controller.weatherResult(token, speech, face);
            } catch (JSONException e) { failed(token, "invalid_result"); }
        }
    }
    /** What the user actually asked, so the answer matches the question. */
    static String weatherFocus(String text) {
        if (text == null) return "general";
        if (text.contains("伞")) return "umbrella";
        if (text.contains("雨") || text.contains("雪")) return "rain";
        if (text.contains("冷") || text.contains("热") || text.contains("凉")) return "feel";
        if (text.contains("度") || text.contains("温度") || text.contains("气温")) return "temp";
        return "general";
    }

    private static String dayLabel(String when) {
        if (when != null && when.startsWith("大后天")) return "大后天";
        if (when != null && when.startsWith("后天")) return "后天";
        if (when != null && when.startsWith("明天")) return "明天";
        return "今天";
    }

    private static boolean wet(String description) {
        return description != null && (description.contains("雨") || description.contains("雪"));
    }

    private static String dayNumber(String date) {
        if (date != null && date.length() >= 10) {
            String day = date.substring(8, 10);
            if (day.startsWith("0")) day = day.substring(1);
            return day + "号";
        }
        return "";
    }

    /**
     * Rebuilds the spoken answer from validated daily fields. Returns null when the
     * provider omits the fields this needs, so the provider wording remains the fallback.
     */
    static String focusedDailySpeech(JSONArray days, String when, String focus) throws JSONException {
        int count = days.length();
        if (count < 1) return null;
        String[] description = new String[count], night = new String[count], date = new String[count];
        int[] min = new int[count], max = new int[count];
        for (int i = 0; i < count; i++) {
            JSONObject item = days.getJSONObject(i);
            if (!item.has("description") || !item.has("night_description")
                    || !item.has("min_c") || !item.has("max_c") || !item.has("date")) return null;
            description[i] = item.getString("description");
            night[i] = item.getString("night_description");
            date[i] = item.getString("date");
            if (description[i].isEmpty() || night[i].isEmpty()) return null;
            min[i] = (int) Math.round(item.getDouble("min_c"));
            max[i] = (int) Math.round(item.getDouble("max_c"));
        }
        String day = dayLabel(when);
        StringBuilder sb = new StringBuilder();
        if (count == 1) {
            if ("rain".equals(focus) || "umbrella".equals(focus)) {
                boolean anyRain = wet(description[0]) || wet(night[0]);
                if (anyRain) {
                    sb.append(day).append("白天").append(description[0]).append("，夜间").append(night[0])
                      .append("，可能有雨，记得带伞");
                } else {
                    sb.append(day).append("不会下雨");
                }
                sb.append("，最低").append(min[0]).append("度，最高").append(max[0]).append("度。");
            } else if ("feel".equals(focus)) {
                if (max[0] <= 15) sb.append(day).append("有点冷");
                else if (max[0] >= 30) sb.append(day).append("有点热");
                else sb.append(day).append("不冷不热");
                sb.append("，最低").append(min[0]).append("度，最高").append(max[0])
                  .append("度，白天").append(description[0]).append("。");
            } else if ("temp".equals(focus)) {
                sb.append(day).append("最低").append(min[0]).append("度，最高").append(max[0])
                  .append("度，白天").append(description[0]).append("，夜间").append(night[0]).append("。");
            } else {
                sb.append(day).append("白天").append(description[0]).append("，夜间").append(night[0])
                  .append("，").append(min[0]).append("到").append(max[0]).append("度。");
            }
            return sb.toString();
        }
        int low = min[0], high = max[0];
        StringBuilder rainy = new StringBuilder();
        for (int i = 0; i < count; i++) {
            low = Math.min(low, min[i]); high = Math.max(high, max[i]);
            if (wet(description[i]) || wet(night[i])) {
                if (rainy.length() > 0) rainy.append("、");
                rainy.append(dayNumber(date[i]));
            }
        }
        String span = when != null && when.startsWith("未来") ? when : "未来" + count + "天";
        if ("rain".equals(focus) || "umbrella".equals(focus)) {
            if (rainy.length() == 0) sb.append(span).append("都不会下雨");
            else sb.append(span).append("有雨的是").append(rainy);
            if ("umbrella".equals(focus)) sb.append(rainy.length() == 0 ? "" : "，出门记得带伞");
            sb.append("，气温").append(low).append("到").append(high).append("度。");
            return sb.toString();
        }
        if ("temp".equals(focus) || "feel".equals(focus)) {
            sb.append(span).append("最低").append(low).append("度，最高").append(high).append("度");
            if ("feel".equals(focus)) {
                if (high <= 15) sb.append("，整体偏冷，注意保暖");
                else if (high >= 30) sb.append("，中午偏热");
            }
            if (rainy.length() == 0) sb.append("，没有明显降雨。");
            else sb.append("，").append(rainy).append("可能有雨。");
            return sb.toString();
        }
        sb.append(span).append("最低").append(low).append("度，最高").append(high).append("度");
        if (rainy.length() > 0) sb.append("，").append(rainy).append("可能有雨");
        sb.append("。今天白天").append(description[0]).append("，夜间").append(night[0]).append("。");
        return sb.toString();
    }
    static String formatHourlySpeech(JSONObject value) throws JSONException {
        JSONObject loc = value.getJSONObject("location");
        String city = loc.optString("city", "");
        String zone = loc.optString("timezone", "Asia/Shanghai");
        JSONArray hours = value.getJSONArray("hours");
        StringBuilder sb = new StringBuilder();
        if (value.optBoolean("stale", false)) sb.append("天气更新暂未成功，以下是缓存预报。");
        sb.append(city).append("的逐小时天气预报：");
        java.text.SimpleDateFormat time = new java.text.SimpleDateFormat("MM月dd日HH点", java.util.Locale.CHINA);
        time.setTimeZone(com.xiaobai.module.WeatherDates.zone(zone));
        for (int i = 0; i < hours.length(); i++) {
            JSONObject h = hours.getJSONObject(i);
            long at = h.has("at_ms") ? h.getLong("at_ms") : h.getLong("time_ms");
            String desc = h.optString("description", "");
            double temp = h.has("temp_c") ? h.getDouble("temp_c") : h.getDouble("temperature_c");
            sb.append(time.format(new java.util.Date(at))).append("，");
            if (!desc.isEmpty()) sb.append(desc).append("，");
            sb.append(Math.round(temp)).append("度");
            if (h.has("precipitation_probability") && !h.isNull("precipitation_probability")) {
                sb.append("，降水概率百分之").append(Math.round(h.getDouble("precipitation_probability")));
            }
            sb.append("。");
        }
        return sb.toString();
    }
    @Override public void queryMusic(String text, long token) {
        if (destroyed || !controller.waitingForMusic(token)) return;
        if (text.startsWith("navidrome:@id/") && !controller.restoringNavi(token)) {
            musicFailure(token, "reserved_query", "请说想听的歌名。", 104); return;
        }
        musicToken = token;
        pendingMusicKeyword = text;
        status("点歌查询 generation=" + token + " keyword=" + text);
        if (musicClient == null) musicClient = new MusicClient(this, main, new MusicEvents(this));
        if (musicClient.ready()) submitMusic();
        else musicClient.connect();
    }
    private void submitMusic() {
        if (destroyed || pendingMusicKeyword == null || !controller.waitingForMusic(musicToken)) return;
        musicClient.query(pendingMusicKeyword, musicToken);
    }
    private void cancelMusic() {
        if (musicToken != 0) status("点歌取消 generation=" + musicToken);
        pendingMusicKeyword = null;
        musicToken = 0;
        if (musicClient != null) musicClient.cancel();
    }
    private void musicFailure(long token, String reason, String speech, int face) {
        if (destroyed || !controller.waitingForMusic(token)) return;
        // musicResult may synchronously start fallback media; never clear its new title.
        NowPlaying.clear();
        pendingMusicKeyword = null;
        musicToken = 0;
        status("点歌失败 generation=" + token + " reason=" + reason);
        sendScene(token, face, BiliMusicContract.MOTION_TURN_CENTER);
        controller.musicResult(token, false, speech, face);
    }
    private void onMusicResult(long token, JSONObject value) {
        if (destroyed || !controller.waitingForMusic(token)) return;
        try {
            if (!value.optBoolean("ok", false)) {
                String message = value.optString("message", "未找到歌曲");
                musicFailure(token, "not_found", message, BiliMusicContract.FACE_PUZZLED);
                return;
            }
            JSONObject track = value.getJSONObject("track");
            // Navi is preferred, but the waterfall may land on a fallback provider.
            if (controller.waitingForNaviMusic(token)) {
                String source = track.optString("source", "");
                if (!source.matches("navidrome|bilibili|netease|qqmusic|local")) {
                    musicFailure(token, "wrong_source", "曲源暂未返回可播放歌曲。", BiliMusicContract.FACE_PUZZLED);
                    return;
                }
            }
            String title = track.optString("title", pendingMusicKeyword != null ? pendingMusicKeyword : "");
            // B站 full-text search is fuzzy: a product ad once won a "讲…的故事" request.
            // Only accept B站 hits that read like children's content; otherwise the
            // packaged story queued behind the query plays instead.
            if ("bilibili".equals(track.optString("source", "")) && pendingMusicKeyword != null
                    && pendingMusicKeyword.endsWith("儿童故事")
                    && !CHILD_STORY_TITLE.matcher(title).find()) {
                musicFailure(token, "story_title_mismatch",
                        "没找到合适的故事，小哥换个方式讲。", BiliMusicContract.FACE_PUZZLED);
                return;
            }
            // 儿歌同理：B站全文搜索会把流行曲（《完美》）当结果返回。校验不过就判
            // 失败，controller 用排队中的 navidrome 兜底继续放，而不是放错歌。
            if ("bilibili".equals(track.optString("source", "")) && pendingMusicKeyword != null
                    && (pendingMusicKeyword.endsWith("儿歌") || pendingMusicKeyword.endsWith("童谣")
                        || pendingMusicKeyword.endsWith("儿童歌曲"))
                    && !CHILD_SONG_TITLE.matcher(title).find()) {
                musicFailure(token, "song_title_mismatch",
                        "没找到合适的儿歌，小哥换个方式唱。", BiliMusicContract.FACE_PUZZLED);
                return;
            }
            String playUrl = track.optString("playable_url", "");
            if (playUrl.isEmpty()) playUrl = track.optString("proxy_url", "");
            if (playUrl.isEmpty()) playUrl = track.getString("stream_url");
            if (playUrl.isEmpty()) {
                musicFailure(token, "empty_url", "点歌解析无有效播放地址", BiliMusicContract.FACE_PUZZLED);
                return;
            }
            if (!audioReady) {
                musicFailure(token, "audio_unavailable", "播放器尚未就绪。", BiliMusicContract.FACE_PUZZLED);
                return;
            }
            android.net.Uri uri = android.net.Uri.parse(playUrl);
            if (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme())) {
                musicFailure(token, "invalid_stream_scheme", "这个音频地址暂不能播放。", BiliMusicContract.FACE_PUZZLED);
                return;
            }
            boolean restore = controller.restoringNavi(token);
            String id = "navidrome".equals(track.optString("source", ""))
                    && controller.waitingForNaviMusic(token) ? uri.getQueryParameter("id") : null;
            boolean bookmark = audioNaviBookmark && id != null && id.matches("[A-Za-z0-9_-]{1,64}");
            if (restore && (!bookmark || !("navidrome:@id/" + id).equals(pendingMusicKeyword))) {
                musicFailure(token, "resume_unavailable", "这首歌暂时不能从上次的位置接着播。", 104); return;
            }
            controller.naviTrack(token, id);
            preparedNaviToken = token;
            preparedNaviId = bookmark ? id : "";
            pendingMusicKeyword = null;
            musicToken = 0;
            // Resolution is not playback success. Only player STARTED prepares state.
            NowPlaying.write(title);
            controller.musicResult(token, true, "已找到“" + title + "”，正在准备播放。", BiliMusicContract.FACE_HAPPY);
            Bundle request = request(LocalProtocol.PLAY_STREAM, token);
            request.putString("url", playUrl);
            request.putBoolean("speech", false);
            if (bookmark) {
                request.putString("resume_key", "navi-" + id);
                request.putBoolean("resume", restore);
            }
            expectOutput(token, true, 20000L);
            if (!audio.send(request, null)) failed(token);
            status("点歌已解析 source=" + track.optString("source", "unknown")
                    + " generation=" + token + "，等待播放器开始事件");
        } catch (JSONException e) {
            musicFailure(token, "invalid_result", "点歌结果解析异常", BiliMusicContract.FACE_PUZZLED);
        }
    }
    private static final class MusicEvents implements MusicClient.Listener {
        final CoreService owner;
        MusicEvents(CoreService owner) { this.owner = owner; }
        @Override public void connected() { owner.submitMusic(); }
        @Override public void unavailable(String reason) { failed(owner.musicToken, reason); }
        @Override public void failed(long token, String reason) {
            owner.musicFailure(token, reason, "点歌暂未成功，请稍后再试。", BiliMusicContract.FACE_PUZZLED);
        }
        @Override public void result(long token, JSONObject value) {
            owner.onMusicResult(token, value);
        }
    }
    /** 自然播完后接下一首；延迟一点，让回中/表情先落地。 */
    private void autoNext() {
        main.postDelayed(new Runnable() {
            @Override public void run() {
                try { controller.autoAdvance(); } catch (RuntimeException ignored) { }
            }
        }, 700L);
    }

    /** 外部曲库目录：主人把 mp3 拷进来即可点歌，无需重打包。 */
    private static final String[] EXT_MUSIC_DIRS = {"/sdcard/xiaobai-music", "/data/local/xiaobai-music"};
    private volatile String activeMedia;

    /** ext/name 在两个候选目录里找真实文件。 */
    private static File extFile(String name) {
        for (String dirPath : EXT_MUSIC_DIRS) {
            File f = new File(dirPath, name);
            if (f.isFile()) return f;
        }
        return new File(EXT_MUSIC_DIRS[0], name);
    }

    /** 扫外部曲库并并入点歌列表（ext/ 前缀由 play() 解析到真实文件）。 */
    private void importExternalMusic() {
        try {
            java.util.ArrayList<String> titles = new java.util.ArrayList<String>();
            java.util.ArrayList<String> paths = new java.util.ArrayList<String>();
            for (String dirPath : EXT_MUSIC_DIRS) {
                File[] files = new File(dirPath).listFiles();
                if (files == null) continue;
                for (File f : files) {
                    if (f == null || !f.isFile()) continue;
                    String name = f.getName();
                    if (!name.toLowerCase().endsWith(".mp3")) continue;
                    if (titles.contains(name.substring(0, name.length() - 4))) continue;
                    titles.add(name.substring(0, name.length() - 4));
                    paths.add("ext/" + name);
                }
            }
            if (titles.isEmpty()) { Log.i(TAG, "EXT_MUSIC none"); return; }
            router.appendMusic(titles.toArray(new String[0]), paths.toArray(new String[0]));
            Log.i(TAG, "EXT_MUSIC imported=" + titles.size());
        } catch (RuntimeException e) { Log.i(TAG, "EXT_MUSIC failed " + e); }
    }

    @Override public void play(String relative, boolean media, long token) {
        play(relative, media, token, false);
    }
    @Override public void playResume(String relative, long token) {
        play(relative, true, token, true);
    }
    /** Sleep timer: stop playback after N minutes; never powers the device off. */
    private final java.util.concurrent.ScheduledExecutorService sleepTimer =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
    private java.util.concurrent.ScheduledFuture<?> sleepTimerTask;
    @Override public void sleepTimer(final int minutes, long revision) {
        if (destroyed || minutes < 1) return;
        cancelSleepTimer();
        final long due = SystemClock.elapsedRealtime() + minutes * 60000L;
        Log.i(TAG, "SLEEP_TIMER armed minutes=" + minutes);
        sleepTimerTask = sleepTimer.schedule(new Runnable() {
            @Override public void run() {
                main.post(new Runnable() {
                    @Override public void run() {
                        if (destroyed) return;
                        Log.i(TAG, "SLEEP_TIMER fired after " + minutes + "min");
                        if (controller != null) controller.stop(SystemClock.elapsedRealtime());
                    }
                });
            }
        }, Math.max(0L, due - SystemClock.elapsedRealtime()), java.util.concurrent.TimeUnit.MILLISECONDS);
    }
    private void cancelSleepTimer() {
        if (sleepTimerTask != null) { sleepTimerTask.cancel(false); sleepTimerTask = null; }
    }
    private void play(String relative, boolean media, long token, boolean resume) {
        if (destroyed || !state.current(token)) return;
        // A scheduled story or a panel-issued song is still an interaction: bring the
        // panel back before the first note, otherwise the robot plays to a dark screen.
        wakeFromSleep("play");
        lastActivityAt = SystemClock.elapsedRealtime();
        // 提示音一响就开始建流式会话：建连藏在应答音里，用户接着说时连接已就绪。
        if (!media) openStream();
        ParcelFileDescriptor descriptor = null;
        try {
            File file = relative != null && relative.startsWith("ext/")
                    ? extFile(relative.substring(4))
                    : content.resolve(relative);
            if (!Decision.safeLocalFile(relative) || !file.isFile() || !audioReady)
                throw new IllegalStateException("Local audio module or asset missing");
            descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
            Bundle value = request(LocalProtocol.PLAY, token);
            value.putLong("bytes", file.length()); value.putBoolean("speech", !media);
            // Local-file bookmark: the audio module stores/restores the position.
            if (media) {
                NowPlaying.write(NowPlaying.pretty(relative));
                activeMedia = relative;
                getSharedPreferences("core", MODE_PRIVATE).edit().putString("last_media", relative).commit();
            }
            value.putString("resume_key", relative); value.putBoolean("resume", resume);
            expectOutput(token, media, 10000L);
            if (!audio.send(value, descriptor)) failed(token);
        } catch (IOException | RuntimeException e) { failed(token); }
        finally { if (descriptor != null) try { descriptor.close(); } catch (IOException ignored) { } }
    }
    @Override public void synthesize(String text, long token) {
        markTalkChars(text);
        if (destroyed || !state.current(token)) return;
        Bundle value = request(LocalProtocol.SPEAK, token); value.putString("text", text); value.putBoolean("speech", true);
        expectOutput(token, false, 50000L);
        if (!audioReady || !audio.send(value, null)) failed(token);
    }
    private void failed(long token) {
        if (destroyed || !state.current(token)) return;
        clearDeadline(); outputPending = false;
        controller.failed(token, SystemClock.elapsedRealtime());
    }
    @Override public void pause() {
        invalidateCapture();
        if (!audioReady || !audio.send(request(LocalProtocol.PAUSE, state.generation()), null)) failed(state.generation());
    }
    @Override public void resume() {
        invalidateCapture();
        // The controller calls this only for an existing player; never substitute a previous local file.
        if (!audioReady || !audio.send(request(LocalProtocol.RESUME, state.generation()), null)) failed(state.generation());
    }
    /**
     * Captured segments that begin before this instant are our own speaker output.  Prompt
     * playback reports completion when it *starts*, so state.speechEndedAt() never moved for
     * replies and every answer was re-decoded 1-6 s later ("音量一票到了").  The window is
     * estimated from the media we handed over: ~70 kbps mp3, ~4.3 chars/s for TTS.
     */
    private volatile long talkUntil;
    /** Last time the wake word fired; the only key that opens the mic while we talk. */
    private volatile long wakeAt;
    /**
     * Learned room level.  A fixed RMS bar is wrong in both directions: it decodes a
     * television in a noisy room and refuses a quiet voice in a silent one.  This is
     * the "排除底噪" half we can do above the native layer, since libcae's front end
     * cannot be driven by us.
     */
    final NoiseFloor noiseFloor = new NoiseFloor();
    /** Consecutive decodes that came back empty; the SoC paid 3-10 s for each. */
    private int emptyStreak;
    private volatile long emptyStreakAt;
    /**
     * Xiaoai-style backoff: after two empty turns the room is clearly not talking to
     * us, so only the wake word may spend a decoder run until this expires.
     */
    private volatile long quietUntil;
    private void markTalk(long now, long ms, String source) {
        long until = now + Math.max(600L, Math.min(9000L, ms)) + 400L;
        if (until > talkUntil) {
            Log.i(TAG, "TALK_SET until=" + until + " ms=" + ms + " " + source);
            talkUntil = until;
        }
        // Close the recogniser stream the moment we start speaking: otherwise the open
        // cloud session keeps uploading our own reply and hands it back as a user turn
        // (observed as a phantom "音量也调大了。" 9 s after the answer).
        synchronized (this) {
            VoiceClient client = voiceClient;
            if (streamOpen && client != null) {
                streamOpen = false;
                try { client.finishStream(); } catch (RuntimeException ignored) { }
            }
        }
    }
    private void markTalkBytes(long bytes) { markTalk(SystemClock.elapsedRealtime(), bytes * 114L / 1000L, "bytes=" + bytes); }
    private void markTalkChars(String text) { markTalk(SystemClock.elapsedRealtime(), (text == null ? 0 : text.length()) * 230L, "chars=" + (text == null ? 0 : text.length())); }
    /** Shrink the echo window to the observed end of our own prompt audio. */
    private void tightenTalk(long completedAt) {
        long until = completedAt + 100L;
        if (until < talkUntil) {
            Log.i(TAG, "TALK_TIGHTEN from=" + talkUntil + " to=" + until);
            talkUntil = until;
        }
        // Our cue/reply just ended and the owner may speak any moment: connect the cloud
        // stream now instead of waiting for the next VAD onset.  Measured 12-11: wake
        // 21.641 s -> ASR_STREAM begin 23.391 s, i.e. the handshake started 1.05 s after
        // the cue and the first frames of a one-breath command were never streamed.
        scheduleStreamWarm(until);
    }
    /** Opens the cloud stream slightly after the echo window closes (main thread). */
    private void scheduleStreamWarm(long at) {
        if (main == null) return;
        long delay = Math.max(0L, at - SystemClock.elapsedRealtime()) + 150L;
        main.postDelayed(new StreamWarm(this), delay);
    }
    private static final class StreamWarm implements Runnable {
        final CoreService owner;
        StreamWarm(CoreService owner) { this.owner = owner; }
        @Override public void run() {
            synchronized (owner) {
                if (owner.destroyed || owner.streamOpen) return;
                owner.preopenStream();
            }
        }
    }
    private int volumeEstimate = 6;
    /** A wearable speaker at 0 is silent and unrecoverable by voice; never go below this. */
    private static final int VOLUME_FLOOR = 3;
    /** Two notches per request: one "大一点" from 1 must not land on 10. */
    private static final int VOLUME_STEP = 2;
    @Override public void volume(int delta, long revision) {
        syncVolumeEstimate();
        int next = Math.max(VOLUME_FLOOR, Math.min(15, volumeEstimate + delta * VOLUME_STEP));
        if (next == volumeEstimate) {
            status(delta < 0 ? "已经是最小声了" : "已经是最大声了");
            ensureAudible();
            return;
        }
        adoptVolumeStep(next);
        applyVolume(delta, revision, true, 1);
        ensureAudible();
    }
    /**
     * The estimate drifts from the real mixer (keyevents, panel, ducking), and a stale
     * estimate is why one "大一点" from 1 jumped to 10.  Re-read the mixer first; the
     * voice floor still applies so a spoken command never goes silent.
     */
    private void syncVolumeEstimate() {
        // AudioManager reads 15 while the codec line-out sits at 9/15: the stream value is
        // not what the speaker plays, so the estimate follows the step the hardware module
        // confirmed (persisted here) instead of the stream.
        int persisted = getSharedPreferences("volume", MODE_PRIVATE).getInt("step", volumeEstimate);
        volumeEstimate = Math.max(VOLUME_FLOOR, Math.min(15, persisted));
    }
    /** Seed the estimate from the module before the first voice command arrives. */
    private void queryVolume() {
        Bundle value = request(LocalProtocol.VOLUME, sceneToken());
        // A read-only probe rides as target=-1: LocalModuleService.primitives() has a
        // closed key whitelist (unknown keys are rejected outright), so no "query" flag.
        value.putInt("target", -1);
        if (!hardware.send(value, null)) status("硬件音量接口未就绪");
    }
    /** Adopt the gain the hardware module actually applied; the ack is the only truth. */
    private void adoptVolumeStep(int step) {
        volumeEstimate = Math.max(VOLUME_FLOOR, Math.min(15, step));
        getSharedPreferences("volume", MODE_PRIVATE).edit().putInt("step", volumeEstimate).apply();
    }
    /** Absolute 1..15 is sent as one exact target (no notch quantisation). */
    @Override public void volumeSet(int target, long revision) {
        if (target < VOLUME_FLOOR) status("再小声就听不见了，最小音量是" + VOLUME_FLOOR);
        int t = Math.max(VOLUME_FLOOR, Math.min(15, target));
        adoptVolumeStep(t);
        invalidateCapture();
        if (hardware == null || !hardware.ready() || (hardware.capabilities() & LocalProtocol.CAP_VOLUME) == 0) {
            status("本地硬件音量接口未就绪，音量未变更"); return;
        }
        Bundle value = request(LocalProtocol.VOLUME, sceneToken());
        value.putInt("target", t);
        if (!hardware.send(value, null)) { status("硬件音量请求未接收"); return; }
        status("音量已调到" + t);
    }
    private int volumeRemaining, volumeSign, volumeAttempt;
    /** Token of the last VOLUME request the hardware acknowledged; 0 = none yet. */
    private volatile long volumeAckToken;
    private volatile int volumeRetries;
    /**
     * The binder call can succeed while the module never executes the request (seen at
     * 11:45 today: {@code accepted=true}, no apply, no reject).  One bounded resend,
     * never more, so a stuck module cannot turn into a retry storm.
     */
    private void armVolumeAck(final long token, final int attempt) {
        if (main == null) return;
        main.postDelayed(new Runnable() { public void run() {
            if (destroyed || volumeAckToken == token) return;
            if (attempt >= 1) { Log.i(TAG, "VOLUME_LOST token=" + token); return; }
            volumeRetries++;
            Log.i(TAG, "VOLUME_RETRY token=" + token + " target=" + volumeEstimate + " n=" + volumeRetries);
            Bundle again = request(LocalProtocol.VOLUME, sceneToken());
            again.putInt("target", volumeEstimate);
            long next = again.getLong("generation", 0);
            hardware.send(again, null);
            armVolumeAck(next, attempt + 1);
        }}, 2200L);
    }
    private long volumeRevision;
    /** Never blast steps: a rejected send drops the module client, so wait for acceptance. */
    private static final class VolumeStep implements Runnable {
        final CoreService owner;
        VolumeStep(CoreService owner) { this.owner = owner; }
        @Override public void run() {
            if (owner.destroyed || owner.volumeRemaining == 0) return;
            boolean accepted = owner.applyVolume(owner.volumeSign, owner.volumeRevision, false, 1);
            if (accepted) { owner.volumeRemaining--; owner.volumeAttempt = 0; }
            else if (++owner.volumeAttempt > 3) {
                owner.volumeRemaining = 0;
                owner.status("音量只调了一半，硬件没响应");
                return;
            }
            if (owner.volumeRemaining > 0) owner.main.postDelayed(this, accepted ? 800L : 900L);
            else owner.status("音量已调到" + owner.volumeEstimate);
        }
    }
    private boolean applyVolume(int delta, long revision, boolean withPrompt, int unit) {
        invalidateCapture();
        if (hardware == null || !hardware.ready() || (hardware.capabilities() & LocalProtocol.CAP_VOLUME) == 0) {
            status("本地硬件音量接口未就绪，音量未变更"); return false;
        }
        // Nothing about VOLUME is sent to the AUDIO module: its request whitelist only
        // accepts PLAY/SPEAK/PAUSE/DUCK/STOP, so every such send was refused at enqueue
        // ("REJECT enqueue op=21") and the refusal tore the binder session down — that
        // rebind churn is what made barge-in flaky.  Gain lives in the hardware module;
        // the spoken acknowledgement is the reply itself.
        Bundle value = request(LocalProtocol.VOLUME, sceneToken());
        // Absolute target, not a delta: relative notches drifted from the module's own
        // scaling (one command moved six line-out units) and the two scales never met.
        value.putInt("target", volumeEstimate);
        long sentToken = sceneToken();
        value.putLong("generation", sentToken);
        boolean accepted = hardware.send(value, null);
        Log.i(TAG, "VOLUME_CMD delta=" + delta + " target=" + volumeEstimate + " accepted=" + accepted
                + " token=" + sentToken);
        if (accepted) armVolumeAck(sentToken, 0);
        if (!accepted) status("硬件音量请求未接收");
        return accepted;
    }
    private void sendScene(long token, int face) {
        sendScene(token, face, "hold");
    }
    /** Scene tokens must never go backwards: the module keeps its gate across our restarts. */
    private long sceneClock;
    private long moodUntil;
    private boolean bootCentered;
    /** The module client drops and rebinds after any rejection; re-send once it is back. */
    private static final class FaceRetry implements Runnable {
        final CoreService owner; final int face; int attempt;
        FaceRetry(CoreService owner, int face) { this.owner = owner; this.face = face; }
        @Override public void run() {
            synchronized (owner) {
                if (owner.destroyed || owner.selectedFace != face || ++attempt > 4) return;
                if (!owner.sendScene(owner.state.generation(), face, "hold")) owner.main.postDelayed(this, 500L);
            }
        }
    }
    private synchronized long sceneToken() {
        sceneClock = Math.max(System.currentTimeMillis(), sceneClock + 1);
        return sceneClock;
    }
    private long idleSleepMs() {
        try {
            return PowerPolicy.idleMs(getSharedPreferences("core", MODE_PRIVATE)
                    .getLong("idle_sleep_ms", PowerPolicy.DEFAULT_IDLE_MS));
        } catch (ClassCastException e) {
            return PowerPolicy.DEFAULT_IDLE_MS;
        }
    }
    /** Blank the panel after a silent spell; the wake word keeps running. */
    private void enterSleep() {
        if (asleep || destroyed) return;
        long now = SystemClock.elapsedRealtime();
        long idle = now - lastActivityAt;
        long limit = idleSleepMs();
        asleep = true;
        sleepStartedAt = now;
        Log.i(TAG, "POWER_SLEEP idle_ms=" + idle + " limit=" + limit
                + " media=" + state.media() + " paused=" + state.paused()
                + " out=" + state.hasOutput() + " console=" + (consoleOwner != null));
        // An idle cloud socket keeps the radio and a worker alive all night.
        boolean closing = streamOpen;
        dropStream();
        Log.i(TAG, "POWER_SLEEP stream_closed=" + (closing ? 1 : 0));
        // A console left open keeps the panel lit at full brightness, so close it first and
        // let the sleeping face land once its onPause has cleared consoleOwner.
        sleepFacePending = true;
        Object owner = consoleOwner;
        if (owner instanceof Activity) {
            // Closing the console is what clears consoleOwner; the next idle tick then lands
            // the face. Timing it here instead left the device "asleep" but lit when the
            // scene arrived before onPause had run.
            Log.i(TAG, "POWER_SLEEP close_console=1");
            ((Activity) owner).finish();
        } else {
            sendSleepFace();
        }
    }
    /** Face 130 is the sleeping face; the hardware module blanks the backlight for it. */
    private void sendSleepFace() {
        if (!asleep || !sleepFacePending || consoleOwner != null) return;
        boolean sent = sendScene(state.generation(), 130, "hold");
        if (sent) {
            sleepFacePending = false;
            long slept = sleepStartedAt == 0L ? -1L : SystemClock.elapsedRealtime() - sleepStartedAt;
            Log.i(TAG, "POWER_SLEEP face=130 sent=1 sleep_ms=" + slept);
        } else {
            Log.i(TAG, "POWER_SLEEP face=130 sent=0 retry_pending=" + sleepFacePending);
        }
    }
    /** Any real interaction calls this; cheap when already awake. */
    private void wakeFromSleep(final String why) {
        if (!asleep) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(new Runnable() { @Override public void run() { wakeFromSleep(why); } });
            return;
        }
        long slept = sleepStartedAt == 0L ? -1L : SystemClock.elapsedRealtime() - sleepStartedAt;
        asleep = false;
        sleepStartedAt = 0L;
        lastActivityAt = SystemClock.elapsedRealtime();
        Log.i(TAG, "POWER_WAKE reason=" + why + " asleep_ms=" + slept);
        boolean sent = sendScene(state.generation(), 102, "hold");
        Log.i(TAG, "POWER_WAKE scene=102 sent=" + sent);
    }
    private boolean sendScene(long token, int face, String motionCue) {
        clearAttention();
        // While asleep every repaint except the sleeping face itself would light the
        // panel again. Drop them here, at the single choke point, instead of chasing
        // each idle/mood caller.
        if (asleep && face != 130) return true;
        if (consoleOwner != null && (motionCue == null || "hold".equals(motionCue))) return true;
        token = sceneToken();
        // Single choke point: every neutral reset goes through here, so hold the mood once.
        if (face == 102 && SystemClock.elapsedRealtime() < moodUntil) return true;
        if (destroyed || token < 1 || !LocalProtocol.face(face) || hardware == null || !hardware.ready()) return false;
        // The module whitelists bundle keys (primitives()); an extra "emotion" field makes
        // every scene fail validation. The face int already carries the mood.
        Bundle value = request(LocalProtocol.SCENE, token); value.putInt("face", face);
        value.putString("motion_cue", motionCue != null ? motionCue : "hold");
        // Capability-gated extension keeps older display providers usable.
        String mode = "unsupported";
        if ((hardware.capabilities() & 256) != 0) {
            mode = state.media() ? (state.paused() ? "paused" : "music")
                    : (outputToken != 0 && !outputPending ? "speech" : "idle");
            value.putString("scene_mode", mode);
        }
        boolean sent = hardware.send(value, null);
        if (!sent || face != 102) Log.i(TAG, "SCENE_SENT face=" + face + " mode=" + mode
                + " token=" + token + " state_gen=" + state.generation() + " ok=" + sent);
        return sent;
    }
    /** Optional VAD cue; decorative IPC is always owned by the main Handler. */
    @Override public synchronized void attentionOnset(long epoch, long at) {
        if (destroyed || epoch != captureEpoch || attentionTask != null) return;
        if (state.active(SystemClock.elapsedRealtime())) openStream();
        attentionTask = new AttentionTask(this, epoch, at, connectionEpoch);
        if (!main.post(attentionTask)) attentionTask = null;
    }
    /** 边说边传：说话一开始就建连（模块后台连接，不阻塞采集线程）。 */
    private long streamSession;
    /** Check at dispatch, never authorize queued standby audio with a later wake. */
    private synchronized boolean cloudAllowed(long epoch, long session) {
        long now = SystemClock.elapsedRealtime();
        return session != 0L && epoch == captureEpoch && !suppressMic()
                && (state.active(now) || state.dictating(now))
                && state.cloudSession(now) == session;
    }
    private long activeCloudSession() {
        long now = SystemClock.elapsedRealtime();
        long session = state.cloudSession(now);
        return session != 0L && (state.active(now) || state.dictating(now))
                && !suppressMic() && !destroyed ? session : 0L;
    }
    private boolean diagnosticCloudAllowed() {
        try { return !destroyed && getSharedPreferences("core", MODE_PRIVATE).getBoolean("asr_probe_cloud", false); }
        catch (ClassCastException e) { return false; }
    }
    private synchronized void openStream() {
        if (streamBusy) { streamOpen = false; return; }
        if (!streamEnabled() || suppressMic() || SystemClock.elapsedRealtime() < talkUntil
                || !state.active(SystemClock.elapsedRealtime()) || remoteAsrBusy.get()) { streamOpen = false; return; }
        VoiceClient client = voiceClient;
        if (client == null || !client.ready()) { streamOpen = false; return; }
        if (streamOpen) return;
        long session = state.cloudSession(SystemClock.elapsedRealtime());
        if (!cloudAllowed(captureEpoch, session)) return;
        streamOpen = client.beginStream();
        streamSession = session;
        streamEpoch = captureEpoch;
        // A fresh socket means a fresh turn: anything stashed for the previous one must not
        // be uploaded ahead of this sentence (it was prepended verbatim and the recogniser
        // then returned only the tail, e.g. "播放两只老虎" for "公子小哥播放两只老虎").
        if (streamOpen) { streamFedAt = 0L; streamDead = 0L; streamPendingLen = 0; }
        Log.i(TAG, "ASR_STREAM begin=" + streamOpen);
        // A stream left open by a cancelled turn makes the vendor module answer
        // "already_open" for every later turn, and the fallback one-shot path costs
        // 3.2 s (measured 12-11: cloud_ms=3245).  Close the stale stream off the
        // capture thread, then let the next retry window open a fresh one.
        if (!streamOpen) reclaimStaleStream(client);
    }
    private void reclaimStaleStream(final VoiceClient client) {
        main.post(new Runnable() { @Override public void run() {
            if (destroyed || client != voiceClient) return;
            String stale = "";
            try { stale = client.finishStream(); } catch (RuntimeException ignored) { }
            Log.i(TAG, "ASR_STREAM_RECLAIM stale_chars=" + (stale == null ? 0 : stale.length()));
            streamRetryAt = 0L;
        }});
    }
    private boolean streamEnabled() {
        try { return getSharedPreferences("core", MODE_PRIVATE).getBoolean("asr_stream", true); }
        catch (ClassCastException e) { return true; }
    }
    /**
     * Connect the cloud stream while our own cue still plays.  Only the socket costs
     * time (~0.5 s here); uploading stays gated per frame by cloudAllowed(), so the
     * cue and its echo never reach the recogniser while the wake word is still fresh.
     */
    private synchronized void preopenStream() {
        if (destroyed || streamOpen || !streamEnabled()) return;
        if (SystemClock.elapsedRealtime() < streamRetryAt) return;
        VoiceClient client = voiceClient;
        if (client == null || !client.ready() || remoteAsrBusy.get()) return;
        long now = SystemClock.elapsedRealtime();
        if (!state.active(now)) return;
        long session = state.cloudSession(now);
        if (session == 0L) return;
        streamOpen = client.beginStream();
        streamSession = session;
        streamEpoch = captureEpoch;
        if (streamOpen) streamFedAt = 0L;
        Log.i(TAG, "ASR_STREAM preopen=" + streamOpen);
        if (!streamOpen) reclaimStaleStream(client); else scheduleStreamIdleClose();
    }
    /** Close the stream off the capture thread; finishStream() waits for the server. */
    private void closeStreamAsync() {
        VoiceClient client;
        synchronized (this) {
            streamOpen = false; streamSession = 0L; streamPendingLen = 0;
            // finishStream() takes ~100 ms; without this backoff the capture thread
            // immediately re-begins and the vendor answers "already_open" twice.
            streamRetryAt = SystemClock.elapsedRealtime() + 400L;
            client = voiceClient;
        }
        if (client == null) return;
        final VoiceClient target = client;
        main.post(new Runnable() { @Override public void run() {
            if (destroyed || target != voiceClient) return;
            try { target.finishStream(); } catch (RuntimeException ignored) { }
        }});
    }
    /** Close the streaming session without touching wake/VAD state (sleep, not a turn). */
    private synchronized void dropStream() {
        if (!streamOpen) return;
        streamOpen = false; streamSession = 0L; streamRetryAt = 0L;
        VoiceClient client = voiceClient;
        if (client != null) try { client.finishStream(); } catch (RuntimeException ignored) { }
    }
    /** 采集线程回调：说话期间每一帧实时交给流式识别。 */
    @Override public synchronized void chunk(short[] frame, int count, long epoch) {
        if (epoch != captureEpoch) return;
        // 一句话唤醒（"小白小白明天天气怎么样"）的语音起点早于唤醒回调，唤醒后的
        // 第一帧才第一次走到这里。按帧补开：openStream 自带 active/remoteAsrBusy
        // 校验，云会话仍有效就建连，不再让流式通道永远缺席。
        if (!streamOpen) {
            // 建连失败的模块不能每帧重试：512 样本一帧（32ms）会打成 Binder 热循环。
            long now = SystemClock.elapsedRealtime();
            // Do NOT stash here: this branch also fires after the turn's result was taken
            // (streamBusy), so stashed frames survive into the next turn and the next
            // sentence was decoded together with a second of stale audio.
            if (now < streamRetryAt || streamBusy) return;
            // This turn already took its result from the stream; a fresh socket for the
            // same session would only be torn down again and log begin=false every 500 ms.
            if (streamDead != 0L && streamDead == state.cloudSession(now)) return;
            openStream();
            if (!streamOpen) {
                // The socket is not up yet (a pre-roll decode still holds the vendor's single
                // session), but the user is already talking.  That audio used to be dropped and
                // the transcript arrived clipped ("怎么样？" for "今天天气怎么样").  Keep a short
                // tail and upload it as soon as the connection is up.
                if (SystemClock.elapsedRealtime() >= talkUntil && !selfAudio(SystemClock.elapsedRealtime()))
                    stashPending(streamBuf, count);
                streamRetryAt = now + 250L;
                return;
            }
        }
        if (epoch != streamEpoch || !streamEnabled()) { closeStreamAsync(); return; }
        // acceptWake() and dictate() both bump the cloud-session counter, so a socket that
        // preopen() opened during the cue carries the id from before the utterance started,
        // and the decode then saw session=false and threw away the whole stream.  The
        // websocket holds no per-turn state of its own - every frame is gated by
        // cloudAllowed() - so adopt the newer id while nothing has been uploaded yet.
        // Audio stashed for a socket that never came up belongs to a finished turn; drop it
        // rather than uploading it ahead of this sentence.
        if (streamPendingLen > 0 && SystemClock.elapsedRealtime() - streamStashAt > 4000L)
            streamPendingLen = 0;
        long liveSession = state.cloudSession(SystemClock.elapsedRealtime());
        // The counter moves mid-utterance (dictate() fires on speech onset, after the first
        // frames were already uploaded), so this must not require an unfed socket: the
        // websocket itself carries no turn identity, only cloudAllowed() decides what
        // audio may be uploaded.
        if (liveSession != 0L && liveSession != streamSession) {
            Log.i(TAG, "ASR_STREAM rebind from=" + streamSession + " to=" + liveSession);
            streamSession = liveSession;
            streamDead = 0L;
        }
        boolean allowed = cloudAllowed(epoch, streamSession);
        if (!allowed) {
            // Two very different reasons land here.  Our own cue/echo window just means
            // "do not upload these frames" — the socket we already paid for must survive,
            // otherwise the next begin() hits the vendor's stale "already_open" and the
            // turn falls to the 3 s one-shot path.  A wake session that has moved on is
            // terminal, so close it there.
            if (state.cloudSession(SystemClock.elapsedRealtime()) != streamSession) closeStreamAsync();
        }
        VoiceClient client = voiceClient;
        if (client == null) return;
        if (frame == null || count <= 0 || count > frame.length) return;
        // While the speaker is producing our own reply this microphone is hearing us,
        // and the cloud stream stays open across the whole turn: feeding it here is how
        // "好，声音大一点。" came back as "音量也调大了。" nine seconds later.  The wake
        // word still barges in because KWS reads the raw frames and wakeFromKeyword()
        // clears this window.
        if (selfAudio(SystemClock.elapsedRealtime())) {
            // Keep the socket.  Closing it here used to kill the connection preopen()
            // had just paid for during the cue, so the turn fell back to the 3 s one-shot
            // path - and an open-then-closed stream makes the vendor reject the next
            // begin().  Only the frames are wrong, not the connection; scheduleStreamIdleClose
            // still disposes of a stream that never receives real speech.
            return;
        }
        // This microphone carries a large DC bias (~-2300 measured). PcmVad strips the
        // per-frame mean before the local decoder sees audio; the streaming path used
        // to forward the raw frames, and iFlytek answered with zero characters
        // (ASR_STREAM finish chars=0) while the cleaned one-shot path returned text.
        // Remove the same bias here before uploading.
        if (streamBuf == null || streamBuf.length < count) streamBuf = new short[count];
        long total = 0;
        for (int i = 0; i < count; i++) total += frame[i];
        int dc = (int)(total / count);
        for (int i = 0; i < count; i++) {
            int value = frame[i] - dc;
            streamBuf[i] = (short)Math.max(-32768, Math.min(32767, value));
        }
        if (!allowed || !streamOpen) {
            // Frames here are our own cue bleeding into the mic plus the tail of the wake
            // word, so they must not be uploaded: iFlytek would transcribe the cue back to
            // us.  The socket is already connected (preopen during the cue), so only the
            // upload start is delayed — and TALK_TIGHTEN keeps that to the cue's real end.
            return;
        }
        // Catch up on audio captured while the socket was still connecting.  It must all go
        // out BEFORE the live frame: interleaving the two reorders the sentence and the
        // decoder drops the leading words ("公子小哥播放两只老虎" -> "小哥播放两只老虎").
        // One second of stash is 32 frames against the module's 500-frame queue, so a single
        // ordered burst cannot overflow it.
        flushPending(client, Integer.MAX_VALUE);
        client.feedStream(streamBuf, count);
        streamFedAt = SystemClock.elapsedRealtime();
    }
    /** Last frame actually uploaded to the open cloud stream (0 = nothing yet). */
    private volatile long streamFedAt;
    /** Cloud session whose stream result has already been consumed by a decode. */
    private volatile long streamDead;
    /** A decode is draining the open stream; the capture thread must not open or reclaim. */
    private volatile boolean streamBusy;
    /**
     * An open stream that never receives audio blocks the next turn's one-shot cloud
     * request (iFlytek allows one IAT session at a time), which silently degrades a
     * turn to the 4.8 s local decoder.  Close it if nothing was fed shortly after
     * opening; the normal openStream() path reconnects as soon as speech starts.
     */
    private void scheduleStreamIdleClose() {
        final long session = streamSession;
        main.postDelayed(new Runnable() { @Override public void run() {
            synchronized (CoreService.this) {
                // Only judge the stream this timer opened; a newer preopen owns its own timer.
                if (!streamOpen || streamSession != session || streamFedAt != 0L) return;
            }
            Log.i(TAG, "ASR_STREAM idle_close");
            closeStreamAsync();
        }}, STREAM_IDLE_MS);
    }
    private static final long STREAM_IDLE_MS = 6000L;
    /** Frames captured while the stream was still connecting; flushed on connect. */
    private short[] streamPending;
    private int streamPendingLen;
    private long streamStashAt;
    private static final int STREAM_PENDING_MAX = 16000; // 1 s at 16 kHz
    private synchronized void stashPending(short[] frame, int count) {
        if (frame == null || count <= 0) return;
        if (streamPending == null || streamPending.length < STREAM_PENDING_MAX)
            streamPending = new short[STREAM_PENDING_MAX];
        if (streamPendingLen + count > STREAM_PENDING_MAX) {
            // Keep the newest audio; a prefix of the utterance is already lost either way.
            int drop = streamPendingLen + count - STREAM_PENDING_MAX;
            if (drop >= streamPendingLen) { streamPendingLen = 0; }
            else { System.arraycopy(streamPending, drop, streamPending, 0, streamPendingLen - drop); streamPendingLen -= drop; }
        }
        System.arraycopy(frame, 0, streamPending, streamPendingLen, count);
        streamPendingLen += count;
        streamStashAt = SystemClock.elapsedRealtime();
    }
    /** Feed at most maxSlices 32 ms slices of stashed audio; keeps the send queue short. */
    private synchronized void flushPending(VoiceClient client, int maxSlices) {
        if (client == null || !streamOpen || streamPendingLen <= 0) return;
        int offset = 0, slices = 0;
        while (offset < streamPendingLen && slices < maxSlices) {
            int n = Math.min(512, streamPendingLen - offset);
            short[] slice = new short[n];
            System.arraycopy(streamPending, offset, slice, 0, n);
            long total = 0;
            for (int i = 0; i < n; i++) total += slice[i];
            int dc = (int)(total / n);
            for (int i = 0; i < n; i++) slice[i] = (short)Math.max(-32768, Math.min(32767, slice[i] - dc));
            client.feedStream(slice, n);
            offset += n; slices++;
        }
        int left = streamPendingLen - offset;
        if (left > 0) System.arraycopy(streamPending, offset, streamPending, 0, left);
        streamPendingLen = left;
        if (left == 0) Log.i(TAG, "ASR_STREAM flushed");
    }
    private short[] streamBuf;
    private short[] kwsBuf;
    /** Self-test only: pause the mic->KWS feed so an injected WAV is decoded alone. */
    private volatile boolean kwsFeedPaused;
    /** 下一次允许重试流式建连的时间；避免失败后每帧 Binder 热循环。 */
    private long streamRetryAt;
    private synchronized void clearAttention() {
        if (attentionTask != null) main.removeCallbacks(attentionTask);
        if (attentionTimeout != null) main.removeCallbacks(attentionTimeout);
        if (attentionRestore != null) main.removeCallbacks(attentionRestore);
        attentionRestore = null;
        attentionTask = null; attentionTimeout = null; attentionMode = null;
    }
    private void selectAttention(String mode, int face) {
        // A mood just shown must stay readable; listening/thinking would otherwise
        // repaint over it within a few hundred milliseconds.
        if (SystemClock.elapsedRealtime() < moodUntil) return;
        if (mode.equals(attentionMode)) return;
        clearAttention(); attentionMode = mode;
        sendAttention(mode, face);
        attentionTimeout = new AttentionTimeout(this, captureEpoch, connectionEpoch, mode);
        main.postDelayed(attentionTimeout, "listening".equals(mode) ? 7000L : MAX_RESULT_MS);
    }
    private void sendAttention(String mode, int face) {
        if (asleep) return;
        if (consoleOwner != null) return;
        if (destroyed || hardware == null || !hardware.ready()) return;
        Bundle value = request(LocalProtocol.SCENE, sceneToken());
        value.putInt("face", face); value.putString("motion_cue", "hold");
        if ((hardware.capabilities() & LocalProtocol.CAP_SCENE_MODE) != 0)
            value.putString("scene_mode", "idle");
        if ((hardware.capabilities() & LocalProtocol.CAP_ATTENTION_FACE) != 0) value.putString("text", mode);
        hardware.send(value, null);
    }
    private static final class AttentionTask implements Runnable {
        final CoreService owner; final long epoch, at; final int binding;
        AttentionTask(CoreService owner, long epoch, long at, int binding) {
            this.owner = owner; this.epoch = epoch; this.at = at; this.binding = binding;
        }
        @Override public void run() {
            synchronized (owner) {
            if (owner.attentionTask != this) return;
            owner.attentionTask = null;
            if (epoch != owner.captureEpoch || binding != owner.connectionEpoch || owner.suppressMic()
                    || !fresh(at, SystemClock.elapsedRealtime(), MAX_WAIT_MS)) return;
            owner.selectAttention("listening", 136);
            }
        }
    }
    private static final class AttentionTimeout implements Runnable {
        final CoreService owner; final long epoch; final int binding; final String mode;
        AttentionTimeout(CoreService owner, long epoch, int binding, String mode) {
            this.owner = owner; this.epoch = epoch; this.binding = binding; this.mode = mode;
        }
        @Override public void run() {
            synchronized (owner) {
                if (owner.attentionTimeout != this || epoch != owner.captureEpoch || binding != owner.connectionEpoch) return;
                owner.sendScene(Math.max(1L, owner.state.generation()), owner.state.media() ? 104 : 102, "hold");
            }
        }
    }
    private static final class AttentionRestore implements Runnable {
        final CoreService owner; final long epoch; final int binding;
        AttentionRestore(CoreService owner, long epoch, int binding) { this.owner = owner; this.epoch = epoch; this.binding = binding; }
        @Override public void run() {
            synchronized (owner) {
                if (owner.attentionRestore != this) return;
                owner.attentionRestore = null;
                if (epoch != owner.captureEpoch || binding != owner.connectionEpoch || owner.destroyed) return;
                owner.sendScene(Math.max(1L, owner.state.generation()), owner.state.media() ? 104 : 102, "hold");
            }
        }
    }
    private static final class DecodeAttention implements Runnable {
        final CoreService owner; final DecodeTask task;
        DecodeAttention(CoreService owner, DecodeTask task) { this.owner = owner; this.task = task; }
        @Override public void run() {
            synchronized (owner) {
                if (owner.inFlightDecode != task || task.epoch != owner.captureEpoch || task.mediaToken != owner.outputToken || owner.suppressMic()
                        || !fresh(task.endedAt, SystemClock.elapsedRealtime(), MAX_RESULT_MS)) return;
                owner.selectAttention("thinking", 141);
            }
        }
    }
    /** Every capture frame, including while we speak; the wake detector owns its own thread. */
    @Override public void frame(short[] buffer, int count, boolean suppressed) {
        KwsDetector detector = kws;
        // Our own playback is what `suppressed` means. Feeding it to the wake detector
        // made the robot wake itself: every TTS reply produced a KWS_HIT a second later.
        // Skip those frames entirely instead of teaching the model its own voice is a wake word.
        if (detector != null && !suppressed && count > 0 && !kwsFeedPaused) {
            // This microphone carries a large DC bias (~-2300). PcmVad and the cloud
            // upload path both strip the per-frame mean, but the wake detector used to
            // receive raw frames. A constant offset swamps the mel energy and the
            // keyword model never fires on a real voice. Remove the same bias here.
            if (kwsBuf == null || kwsBuf.length < count) kwsBuf = new short[count];
            long total = 0;
            for (int i = 0; i < count; i++) total += buffer[i];
            int dc = (int)(total / count);
            for (int i = 0; i < count; i++) {
                int value = buffer[i] - dc;
                kwsBuf[i] = (short)Math.max(-32768, Math.min(32767, value));
            }
            detector.feed(kwsBuf, count);
        }
        // Our own speech is what `suppressed` means. Feeding it to the pre-roll or the
        // noise estimate teaches the VAD that the robot's own voice is the ambient floor,
        // after which normal speech never crosses the trigger.
        if (suppressed) return;
        synchronized (preRoll) {
            int offset = 0;
            while (offset < count) {
                int take = Math.min(PRE_ROLL_SAMPLES - preRollPos, count - offset);
                System.arraycopy(buffer, offset, preRoll, preRollPos, take);
                preRollPos += take; offset += take; preRollFilled += take;
                if (preRollPos == PRE_ROLL_SAMPLES) preRollPos = 0;
            }
        }
    }
    /**
     * Two seconds of history is kept because VAD can miss a short, quiet wake word:
     * when it does, the words that followed the wake word are still in here and are
     * worth one decode instead of losing the whole request.
     */
    private void submitPreRoll(long now) {
        short[] copy;
        synchronized (preRoll) {
            if (preRollFilled < PRE_ROLL_MIN) return;
            int length = (int)Math.min(PRE_ROLL_SAMPLES, preRollFilled);
            int start = (preRollPos - length + PRE_ROLL_SAMPLES) % PRE_ROLL_SAMPLES;
            copy = new short[length];
            for (int i = 0; i < length; i++) copy[i] = preRoll[(start + i) % PRE_ROLL_SAMPLES];
            preRollFilled = 0;
        }
        segment(copy, captureEpoch, now);
    }
    @Override public void onKeyword(String keyword) {
        Log.i(TAG, "KWS_CALLBACK kw=" + keyword);
        // The wake word is the only way out of sleep when the panel is dark: wake on
        // the KWS thread's main-thread post before the wake task so the face is lit
        // by the time the reply starts.
        wakeFromSleep("kws");
        lastActivityAt = SystemClock.elapsedRealtime();
        String k = keyword == null ? "" : keyword.trim();
        // Media keys are local keywords, not transcripts: while music plays the mic is
        // full of the music itself and recognition returns garbage.
        // Battery answers only inside an active exchange (wake word within 12s). Six idle
        // "电量" hits answered "百分之100…正在充电" out of nowhere on 12-04/12-05; the owner
        // wants silence about battery except a reminder below 20%.
        if (k.contains("电量") && !asleep && SystemClock.elapsedRealtime() - wakeAt < 12000L) {
            main.post(new Runnable() { public void run() { text("电量"); } });
            return;
        }
        if (k.contains("暂停")) { main.post(new MediaKeyTask(this, LocalProtocol.PAUSE, "好，暂停。")); return; }
        if (k.contains("停止")) { main.post(new MediaKeyTask(this, LocalProtocol.STOP, "好，停止播放。")); return; }
        // "几点" as a keyword skips ASR entirely: wake -> local time answer in ~0.7 s
        // instead of 3 s cloud recognition (measured 12-11: cloud_ms=3245 on a 3.3 s clip).
        // 2026-12-16 §七 #3: TIME no longer passes the idle utility gate, so the keyword
        // path must stamp the wake window itself — like wakeFromKeyword, but without
        // the cue/face: the answer is the acknowledgement.
        if (k.contains("几点")) {
            wakeAt = SystemClock.elapsedRealtime();
            state.acceptWake(wakeAt);
            main.post(new Runnable() { public void run() { text("几点"); } }); return;
        }
        main.post(new WakeTask(this));
    }
    private static final class MediaKeyTask implements Runnable {
        final CoreService owner; final int op; final String reply;
        MediaKeyTask(CoreService owner, int op, String reply) {
            this.owner = owner; this.op = op; this.reply = reply;
        }
        @Override public void run() { owner.mediaKey(op, reply); }
    }
    /** Acts only when something is actually playing, so a stray match stays silent. */
    private void mediaKey(int op, String reply) {
        if (destroyed) return;
        boolean media = state.media() && !state.paused();
        if (!media && !outputPending) return;
        if (op == LocalProtocol.STOP) {
            cancelOutput();
        } else {
            long token = state.generation();
            Bundle value = request(op, token);
            if (!audioReady || !audio.send(value, null)) return;
            state.setPaused(token, true, SystemClock.elapsedRealtime());
        }
        status(reply);
    }
    private static final class WakeTask implements Runnable {
        final CoreService owner;
        WakeTask(CoreService owner) { this.owner = owner; }
        @Override public void run() { owner.wakeFromKeyword(); }
    }
    /**
     * Wake word heard: open the listening window, show attention, answer once.
     * If we were talking, the wake word is also a request to stop talking, so the
     * reply is cut before it starts and the mic reopens immediately.
     */
    /**
     * True when the frame under consideration can only be our own sound: we are inside
     * the reply window or a story/song is playing, and no wake word has arrived in the
     * last 8 s.  The wake word itself always passes (KWS reads raw frames, and
     * wakeFromKeyword() stamps wakeAt), so "小白小白停止" can still cut a story.
     */
    private boolean selfAudio(long now) {
        return now - wakeAt >= 8000L && (now < talkUntil || outputMedia);
    }

    void wakeFromKeyword() {
        if (destroyed) return;
        long now = SystemClock.elapsedRealtime();
        long previousWake = wakeAt;
        // The owner just spoke over us: from here on the microphone is theirs, so the
        // echo window must not eat the command that follows the wake word.
        talkUntil = 0L;
        wakeAt = now;
        // A real wake is a person: lift the empty-turn backoff and the inflated floor
        // immediately, otherwise "two empty turns" would keep us deaf for a minute.
        quietUntil = 0L;
        emptyStreak = 0;
        boolean talking = mic != null && mic.speaking;
        boolean wasSpeaking = outputPending && !outputMedia;
        boolean mediaPlaying = outputMedia;
        // 唤醒也是"先让音乐让位"：在同一个回调里直接降音，不等 DuckTask 的轮询，
        // 满足"命中后 1 秒内停播或降音"。用正在播放的媒体 token，不能用本次应答的新 token。
        long mediaToken = outputToken;
        if (wasSpeaking) cancelOutput();
        if (mediaPlaying) duckMediaNow(mediaToken);
        state.acceptWake(now);
        // A reply needs its own turn: begin() bumps the generation and marks output
        // active, otherwise the player drops SPEAK as stale and we never speak.
        long token = state.begin(now, true);
        clearAttention();
        selectAttention("listening", 136);
        // Keep the listening face after the cue completes: the completion handler
        // repaints selectedFace, which would otherwise fall back to the stale idle face.
        selectedFace = 136;
        // Do NOT submit the pre-roll here: at wake time the ring holds the wake word
        // itself, so decoding it costs a full local pass and can surface as a bogus
        // command (a 4-6 character fragment was matching volume_down and beeping).
        // The real one-breath command is captured by the VAD segment that follows.
        // Audible acknowledgement.  A silent wake looked like "no reaction" because the
        // face change is easy to miss.  The clip is a trimmed 0.4 s "在呢" so the mic is
        // muted only briefly; speech completion keeps the 18 s window open, so the
        // command spoken after the cue still lands.  A one-breath "小白小白+命令" can
        // lose its first syllable, which is why the cue is kept as short as possible.
        // Never send the cue while media is playing: PLAY is single-slot, so a cue
        // token would stop the song and leave the music page spinning with no audio.
        // Never send the cue while media is playing (PLAY is single-slot) and, critically,
        // never while the user is mid-utterance: the cue sets outputPending, which makes
        // suppressMic()/cloudAllowed() false for its whole duration, so the very command
        // that triggered the wake loses its cloud ASR window and falls to the slow local
        // decoder. Measured 50/54 turns: cloud skipped in 10-130 ms, local 1.5-13 s.
        // Owner wants the spoken acknowledgement on every wake: it is the only signal that
        // the robot heard you, and the face change is easy to miss at a distance.  It is
        // kept as the trimmed 0.4 s "在呢" so the mic is muted for as little as possible.
        // Only music blocks it: PLAY is single-slot, so a cue token would stop the song.
        // (Interrupting a reply is fine now — that reply was just cancelled anyway.)
        if (mediaPlaying) state.complete(token, true, now);
        else if (now - previousWake > 6000L) playWakePrompt(token);
        // Repeating the wake word seconds apart must not replay the cue: every cue opens a
        // fresh echo window that can swallow the command spoken right after it.
        else state.complete(token, true, now);
        // Pay the cloud handshake during the cue instead of after it (measured: 1.75 s
        // from wake to ASR_STREAM begin, so a one-breath command's opening was never
        // streamed and every such turn fell back to a 3.2 s one-shot decode).
        if (!mediaPlaying) main.postDelayed(new StreamWarm(this), 150L);
    }
    private static final String WAKE_PROMPT = "/data/local/tmp/prompts/wake_cue.mp3";
    private static final String WAKE_PROMPT_FALLBACK = "/data/local/tmp/prompts/zaine.mp3";
    private static final String NUDGE_PROMPT = "/data/local/tmp/prompts/pardon.mp3";

    /**
     * Say "didn't catch that" once per wake. Silence reads as a dead robot, but noise
     * must never make it babble: the listening face alone is not consent, because the
     * VAD paints it on any room noise. Require an open wake window, no speech in
     * flight, no media ducking, and one apology per wake session.
     */
    static boolean shouldNudgeEmpty(boolean media, boolean pending, boolean listening, boolean awake,
                                    long session, long nudgedSession, long now, long lastNudgeAt) {
        if (media || pending || !listening || !awake) return false;
        if (session != 0L && session == nudgedSession) return false;
        if (lastNudgeAt <= 0L) return true;
        return now - lastNudgeAt >= 4000L;
    }

    private void maybeNudgeEmpty() {
        final long token;
        synchronized (this) {
            long now = SystemClock.elapsedRealtime();
            long session = state.cloudSession(now);
            if (!shouldNudgeEmpty(outputMedia, outputPending,
                    "listening".equals(attentionMode), state.active(now),
                    session, lastNudgeSession, now, lastNudgeAt)) return;
            lastNudgeAt = now; lastNudgeSession = session;
            // outputToken is still 0 before anything has played, and a PLAY with token 0 is
            // refused by the module gate (token < 1), which tore the audio session down on
            // every empty decode: the pardon prompt never played, only reconnected.
            token = state.begin(now, false);
        }
        main.post(new Runnable() {
            @Override public void run() { playPromptFile(NUDGE_PROMPT, token, "\u6211\u6ca1\u542c\u6e05"); }
        });
    }
    private long lastNudgeAt;
    /** Wake session that already got its one apology; 0 means none yet. */
    private long lastNudgeSession;
    /**
     * Pre-rendered, because the vendor "offline" TTS opens an iFlytek cloud session:
     * that costs about a second and dies without network. The prompt is declared as
     * speech output rather than media so completion does not close the listening
     * window, which media completion does.
     */
    private void playWakePrompt(long token) {
        playPromptFile(new java.io.File(WAKE_PROMPT).isFile() ? WAKE_PROMPT : WAKE_PROMPT_FALLBACK,
                token, "\u5728\u5462");
    }
    private void playPromptFile(String preferred, long token, String fallbackText) {
        String path = new java.io.File(preferred).isFile() ? preferred : "";
        if (!path.isEmpty()) {
            ParcelFileDescriptor descriptor = null;
            try {
            java.io.File file = new java.io.File(path);
            markTalkBytes(file.length());
                descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
                Bundle value = request(LocalProtocol.PLAY, token);
                value.putLong("bytes", file.length());
                value.putBoolean("speech", true);
                expectOutput(token, false, 6000L);
                // The audio module only accepts PLAY as a file descriptor; a url is
                // reserved for PLAY_STREAM and is rejected here.
                if (audioReady && audio.send(value, descriptor)) return;
            } catch (java.io.IOException | RuntimeException ignored) {
            } finally {
                if (descriptor != null) try { descriptor.close(); } catch (java.io.IOException ignored) { }
            }
        }
        synthesize(fallbackText, token);
    }
    @Override public boolean suppressMic() {
        // CPU-bound decoding is not acoustic echo: keep draining PCM into VAD.
        return destroyed || !ready || !enabled || !audioReady || (outputPending && !outputMedia)
                || state.discardMic(SystemClock.elapsedRealtime());
    }
    @Override public boolean mediaPlaying() { return state.media() && !state.paused(); }
    @Override public long captureEpoch() { return captureEpoch; }
    /** Immediate injection compatibility; physical capture always uses the stamped overload. */
    @Override public void segment(short[] samples) {
        segment(samples, captureEpoch, SystemClock.elapsedRealtime());
    }
    @Override public void segment(short[] samples, long epoch, long endedAt) {
        if (samples == null) return;
        // Never acquire controller while holding the service monitor.
        long revision = controller.revision();
        synchronized (this) {
            long now = SystemClock.elapsedRealtime();
            if (epoch != captureEpoch || suppressMic() || !fresh(endedAt, now, MAX_WAIT_MS)
                    || samples.length == 0 || samples.length > PcmVad.MAX_SAMPLES
                    // Asleep: room noise must not cost a decoder run. The wake word is read
                    // from the raw frames by KWS, so dropping VAD segments loses nothing.
                    || asleep
                    // Our own reply, story or song is not a user turn: decoding it is how
                    // "好呀，小哥给你讲小红帽" came back as "的天鹅绒帽子。" mid-story.  The
                    // wake word still gets through because KWS reads the raw frames and
                    // wakeFromKeyword() clears the talk window.
                    || selfAudio(now)) {
                java.util.Arrays.fill(samples, (short)0); decodeStale++; updateDuck(); return;
            }
            // Only a sustained, speech-shaped segment is worth a 3-10s decoder run.
            // Ambient room noise (measured 500-950 RMS here) was being decoded into
            // hallucinated sentences and crowding the queue, so drop it before submit.
            // A passing segment also opens one bounded cloud window, so a local miss
            // can still be understood instead of dying as empty text.
            int gate = SpeechGate.verdict(samples);
            int segRms = (int)Math.min(Integer.MAX_VALUE, SpeechGate.rms(samples));
            // The learned room level replaces the factory constant.  `need` is what a
            // segment must reach to be treated as a person rather than the room; it is
            // floored at 900 RMS so a silent house does not make us twitchy.
            long need = noiseFloor.requirement();
            Log.i(TAG, "SEG ms=" + (samples.length / 16) + " rms=" + segRms + " need=" + need
                    + " gate=" + (gate == SpeechGate.SPEECH ? "speech"
                            : gate == SpeechGate.NOISE ? "noise" : "unknown"));
            dumpSegment(samples, gate, segRms);
            if (gate == SpeechGate.NOISE) {
                noiseFloor.heardNoise(segRms);
                java.util.Arrays.fill(samples, (short)0); updateDuck(); return;
            }
            // Nobody addressed us.  The wake word is the only thing that may start a turn:
            // decoding TV, room chatter or a passing cough costs 2-5 s on this SoC, blocks
            // the vendor ASR session and is exactly the "sometimes it lags" the user feels.
            // Measured 12-11 12:03:51: a 1.5 s noise segment (rms=1214) 7 s after the reply
            // burned local+cloud for 4.6 s and then produced nothing.
            int sinceWake = (int)Math.max(0L, now - wakeAt);
            // Xiaoai-style turn close: the follow-up window after our reply ends is
            // short; past it the wake word is again the only key. Late weak segments
            // (measured 12-11 12:26:20: rms=1710 at 11 s post-wake decoded 5.3 s for
            // nothing) skip like the post-window ones, while a loud/long real command
            // or anything above the room (rms>=need, >=3 s) still passes without re-waking.
            boolean lateTurn = sinceWake >= 12000 || (talkUntil > 0L && now > talkUntil + 6000L);
            // Two empty turns in a row mean the room is not talking to us: after that
            // only the wake word may spend a decoder run, or a TV keeps the SoC at
            // 100 % forever (measured 12-04: 4-5 s of local+cloud per mistaken segment).
            if (lateTurn && now < quietUntil) {
                Log.i(TAG, "ASR_SKIP_BACKOFF ms=" + (samples.length / 16) + " rms=" + segRms
                        + " left=" + (quietUntil - now));
                noiseFloor.heardNoise(segRms);
                java.util.Arrays.fill(samples, (short)0); updateDuck(); return;
            }
            long lateNeed = Math.max(1800L, need);
            // Loudness alone decides. A "long segment" exemption used to let a 6 s TV
            // segment at rms 1182 (floor 1864) through; measured 12-11 on device it burned
            // three empty decodes in one minute. Length is not evidence of a person.
            if (lateTurn && segRms < lateNeed) {
                Log.i(TAG, "ASR_SKIP_NOWAKE ms=" + (samples.length / 16) + " rms=" + segRms
                        + " need=" + lateNeed + " since_wake=" + sinceWake);
                // A segment nobody addressed is evidence of the room, even when it has
                // speech-like shape (a TV anchor). Without this the floor never learns
                // in exactly the case it exists for.
                noiseFloor.heardNoise(segRms);
                java.util.Arrays.fill(samples, (short)0); updateDuck(); return;
            }
            // A segment that got this far is a person speaking to us; let it pull an
            // inflated floor back down.
            noiseFloor.heardSpeech(segRms);
            if (gate == SpeechGate.SPEECH && samples.length >= SpeechGate.CLOUD_MIN_SAMPLES)
                state.dictate(now);
            // Normalise the accepted segment before any decoder sees it. Far-field speech
            // on this microphone lands at RMS ~900-1800 while both ASR paths were tuned on
            // louder audio, which is why accepted segments kept decoding to an empty string.
            int gain = normalizeSegment(samples, segRms);
            if (gain != 1) Log.i(TAG, "SEG_GAIN rms=" + segRms + " gain=" + gain);
            DecodeTask task = new DecodeTask(this, samples, revision, epoch, endedAt, outputToken);
            decodeAccepted++;
            if (decoding.get()) {
                if (pendingDecode != null) pendingReplaced++;
                clearPendingDecode(); pendingDecode = task;
                task.expiry = new WaitingExpiry(this, task);
                if (!main.postDelayed(task.expiry, MAX_WAIT_MS - (now - endedAt))) clearPendingDecode();
            } else submitDecode(task);
            updateDuck();
        }
    }
    private static boolean fresh(long at, long now, long budget) { return at <= now && now - at < budget; }
    /** 兜底解码只有在迟到门之前能完成才值得跑：否则结果注定被丢弃，还占住 worker。 */
    static boolean decodeFitsBudget(long endedAt, long now, int sampleCount) {
        if (sampleCount <= 0) return false;
        long remaining = MAX_RESULT_MS - (now - endedAt);
        if (remaining <= 0L) return false;
        // 16 kHz 单声道：样本数 / 16 = 音频毫秒。
        long audioMs = sampleCount / 16L;
        return remaining >= (long) (audioMs * DECODE_MS_PER_AUDIO_MS);
    }
    private static final java.util.concurrent.atomic.AtomicBoolean dumpLogged =
            new java.util.concurrent.atomic.AtomicBoolean();
    /**
     * Debug only: write an accepted segment as 16 kHz mono PCM under the app's own
     * external files dir. Enabled by creating segdump/ON, so production never pays
     * for it. The buffer is copied before returning: the caller zeroes it for noise.
     * API19 allows an app to write its own external files dir without the storage
     * permission, which this package does not hold.
     */
    private void dumpSegment(short[] samples, int gate, int rms) {
        try {
            final java.io.File root = new java.io.File(getFilesDir(), "segdump");
            if (dumpLogged.compareAndSet(false, true))
                Log.i(TAG, "SEGDUMP dir=" + root.getAbsolutePath() + " on="
                        + new java.io.File(root, "ON").exists());
            if (!new java.io.File(root, "ON").exists()) return;
            final short[] copy = java.util.Arrays.copyOf(samples, samples.length);
            final String name = System.currentTimeMillis() + "_" + (samples.length / 16) + "ms_"
                    + rms + "_" + (gate == SpeechGate.SPEECH ? "speech" : "noise");
            new Thread(new Runnable() { @Override public void run() {
                java.io.FileOutputStream out = null;
                try {
                    if (!root.exists() && !root.mkdirs()) return;
                    out = new java.io.FileOutputStream(new java.io.File(root, name + ".pcm"));
                    byte[] buf = new byte[copy.length * 2];
                    for (int i = 0; i < copy.length; i++) {
                        buf[i * 2] = (byte)(copy[i] & 0xff);
                        buf[i * 2 + 1] = (byte)((copy[i] >> 8) & 0xff);
                    }
                    out.write(buf);
                } catch (Exception ignored) { }
                finally { if (out != null) try { out.close(); } catch (Exception ignored) { } }
            } }, "segdump").start();
        } catch (Exception ignored) { }
    }
    /**
     * Bring an accepted segment up to a level both decoders expect, in place.
     * Boost-only and capped so a quiet room never gets amplified into distortion.
     * @return the integer gain applied (1 when already loud enough).
     */
    private static int normalizeSegment(short[] samples, int rms) {
        if (samples == null || samples.length == 0 || rms <= 0) return 1;
        final int target = 3000;
        if (rms >= target) return 1;
        int gain = Math.min(6, Math.max(1, target / rms));
        if (gain <= 1) return 1;
        for (int i = 0; i < samples.length; i++) {
            int v = samples[i] * gain;
            samples[i] = (short)(v > 32767 ? 32767 : v < -32768 ? -32768 : v);
        }
        return gain;
    }
    /** 本地模型缺失时补加载（幂等）。返回当前是否可用。 */
    private boolean ensureAsr() {
        if (asr != null) return true;
        synchronized (this) {
            if (asr != null) return true;
            if (destroyed) return false;
            try {
                asr = new NativeAsr(new File(getFilesDir(), "content/models").getAbsolutePath());
                Log.i(TAG, "LOCAL_MODEL loaded");
            } catch (Exception | LinkageError e) {
                asr = null;
                Log.e(TAG, "LOCAL_MODEL load failed: " + e.getClass().getSimpleName());
            }
            return asr != null;
        }
    }
    private synchronized void invalidateCapture() {
        boolean restore = attentionMode != null;
        clearAttention();
        captureEpoch++; clearPendingDecode(); vadDuck = false; vadLatch = false; duckHoldUntil = 0L; duckIgnoreUntil = 0L; updateDuck();
        // VOICE_V1 has no abort. Never send finish (which dispatches audio) after
        // cancellation. Provider timeout/next begin owns cleanup of an abandoned stream.
        streamOpen = false; streamSession = 0L; streamRetryAt = 0L;
        if (restore && !destroyed) {
            attentionRestore = new AttentionRestore(this, captureEpoch, connectionEpoch);
            if (!main.post(attentionRestore)) attentionRestore = null;
        }
    }
    /** Caller holds this monitor; the in-flight slot includes main-thread completion. */
    private void submitDecode(DecodeTask task) {
        decoding.set(true); inFlightDecode = task;
        try { worker.execute(task); }
        catch (java.util.concurrent.RejectedExecutionException e) {
            decoding.set(false); inFlightDecode = null; java.util.Arrays.fill(task.samples, (short)0); updateDuck();
        }
    }
    private synchronized void clearPendingDecode() {
        if (pendingDecode != null) {
            if (pendingDecode.expiry != null) main.removeCallbacks(pendingDecode.expiry);
            java.util.Arrays.fill(pendingDecode.samples, (short)0);
        }
        pendingDecode = null;
    }
    private synchronized void postDecoded(Decoded result) {
        if (destroyed || !main.post(result)) {
            clearPendingDecode(); decoding.set(false); inFlightDecode = null; updateDuck();
        }
    }
    private static boolean debugTranscript() {
        try {
            Class<?> props = Class.forName("android.os.SystemProperties");
            return (Boolean) props.getMethod("getBoolean", String.class, Boolean.TYPE)
                    .invoke(null, "debug.xiaobai.asrtext", false);
        } catch (Throwable ignored) {
            return false;
        }
    }
    private static boolean meaningful(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isLetterOrDigit(c) || Character.UnicodeBlock.of(c) == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS) return true;
        }
        return false;
    }
    private void decoded(Decoded result) {
        final long diagnosticArrival = SystemClock.elapsedRealtime();
        final String heard = result.text == null ? "" : result.text.trim();
        // Do not log transcript content: ASR_HEARD/STATE lines are captured by log
        // collectors and the diagnostics contract forbids persisting recognized text.
        Log.i(TAG, "ASR_HEARD len=" + heard.length() + " meaningful=" + meaningful(heard)
                + " ms=" + result.ms);
        // Opt-in only: `setprop debug.xiaobai.asrtext 1` turns on a verbatim copy so a
        // misrecognition can be diagnosed on the device. Default is off, so transcripts
        // are never persisted in normal operation.
        if (debugTranscript()) Log.i(TAG, "ASR_TEXT \"" + heard + "\"");
        // Noise is silent, but must still hand off a fresh waiting utterance.
        // The common completion path owns queue freshness, cancellation and wiping.
        boolean hasText = meaningful(heard);
        if (!hasText) {
            synchronized (this) { decodeDropped++; }
            // Two empty decodes in a row: the room is not addressing us.  Back off so a
            // television cannot keep buying 3-10 s decoder runs until the battery dies.
            long nowEmpty = SystemClock.elapsedRealtime();
            synchronized (this) {
                if (nowEmpty - emptyStreakAt > 120000L) emptyStreak = 0;
                emptyStreakAt = nowEmpty;
                emptyStreak++;
                if (emptyStreak >= 2) {
                    quietUntil = nowEmpty + 60000L;
                    emptyStreak = 0;
                    Log.i(TAG, "ASR_BACKOFF until=" + quietUntil + " empty=2");
                }
            }
            // A woken robot that hears nothing used to just keep staring: say it once.
            maybeNudgeEmpty();
        } else {
            synchronized (this) { emptyStreak = 0; quietUntil = 0L; }
        }
        // Controller -> service is the only nested order. No service lock spans accept().
        synchronized (controller) {
            long revision = controller.revision();
            boolean deliver;
            synchronized (this) {
                deliver = hasText && !suppressMic() && result.task.epoch == captureEpoch
                        && result.task.revision == revision
                        && fresh(result.task.endedAt, SystemClock.elapsedRealtime(), MAX_RESULT_MS);
            }
            // A segment that *started* while our own TTS was still playing is our own voice,
            // however long the decoder then took (measured 220 ms to 5.5 s after the speaker
            // stopped).  Timing the delivery instead missed them and produced phantom turns:
            // "音量一条道了" re-ran the volume, "因量以调到了" got a "没听懂" reply.  Delivery
            // is judged on capture time; a wake word still passes so the user can interrupt.
            // stopped).  Delivery is judged on capture time; a wake word still passes so the
            // user can interrupt.  The segment start must come from the VAD window itself
            // (endedAt minus the PCM length at 16 kHz mono) — backdating by the *decode*
            // duration inflated the start by the whole decoder wait (2.7-4.5 s observed) and
            // swallowed the command spoken right after the wake cue ("天气预报"/"播放歌曲"
            // both landed inside the echo window and were dropped as our own voice).
            if (deliver) {
                long vadMs = result.task.samples == null ? 0L
                        : result.task.samples.length * 1000L / 16000L;
                long segStart = result.task.endedAt - vadMs;
                Log.i(TAG, "ASR_SEG start=" + segStart + " ended=" + result.task.endedAt
                        + " vad_ms=" + vadMs + " talk=" + talkUntil + " in=" + heard);
                // Only drop a segment that lies entirely inside the cue window.  Comparing the
                // segment START alone threw away commands spoken right after the wake word: the
                // VAD window begins a few hundred ms before the user's first syllable, so it
                // still started inside talkUntil and the whole sentence was discarded as our own
                // voice (observed: "今天天气怎么样" -> ASR_ECHO_SEG, no reply at all).
                if (talkUntil > 0L && result.task.endedAt <= talkUntil + 300L
                        && !LocalRouter.mentionsWake(heard)) {
                    Log.i(TAG, "ASR_ECHO_SEG start=" + segStart + " ended=" + result.task.endedAt
                            + " talk=" + talkUntil);
                    deliver = false;
                }
            }
            if (deliver) controller.accept(heard, result.task.revision,
                    SystemClock.elapsedRealtime(), System.currentTimeMillis(), battery());
            long after = controller.revision();
            if (deliver) synchronized (this) {
                if (result.task.epoch == captureEpoch && result.task.mediaToken == outputToken)
                    vadLatch = false;
            }
            synchronized (this) {
                decodeCompleted++;
                if (!deliver) decodeStale++;
                // Volume/pause also establish a new input boundary without cancelOutput().
                if (after != revision && result.task.epoch == captureEpoch) invalidateCapture();
                DecodeTask next = pendingDecode; pendingDecode = null;
                if (next != null && next.expiry != null) main.removeCallbacks(next.expiry);
                if (next != null && (suppressMic() || next.epoch != captureEpoch || next.revision != after
                        || !fresh(next.endedAt, SystemClock.elapsedRealtime(), MAX_WAIT_MS))) {
                    java.util.Arrays.fill(next.samples, (short)0); decodeStale++; next = null;
                }
                decoding.set(false); inFlightDecode = null;
                if (next != null) submitDecode(next);
                if (next == null && "thinking".equals(attentionMode) && result.task.epoch == captureEpoch
                        && result.task.mediaToken == outputToken)
                    sendScene(Math.max(1L, state.generation()), state.media() ? 104 : 102, "hold");
                updateDuck();
                asrDiagnostics.completion(AsrDiagnostics.duration(result.postedAt, diagnosticArrival),
                        AsrDiagnostics.duration(result.task.endedAt, diagnosticArrival), deliver);
                asrDiagnostics.queue(decodeAccepted, pendingReplaced, decodeExpired, decodeStale, decodeCompleted);
            }
        }
        // Formatting/logging stays outside controller/service monitors. No new callbacks.
        String diagnostic = asrDiagnostics.poll(SystemClock.elapsedRealtime());
        if (diagnostic != null) Log.i(TAG, diagnostic);
    }
    @Override public void duck(boolean value) { duck(value, captureEpoch); }
    @Override public synchronized void duck(boolean value, long epoch) {
        if (destroyed || epoch != captureEpoch) return;
        if (!value) { duckHoldUntil = 0L; vadLatch = false; }
        long nowRel = SystemClock.elapsedRealtime();
        // Onset debounce: ignore a re-trigger during the short grace window that
        // follows a release, so the music leaking into the mic cannot immediately
        // quiet->loud->quiet the speaker in a loop (the old ~3s pumping).
        if (value && nowRel < duckIgnoreUntil) return;
        if (value) { vadLatch = true; duckHoldUntil = nowRel + 8000L; }
        else vadLatch = false;
        vadDuck = value; vadDuckToken = outputToken; updateDuck();
    }
    private boolean decodeDuck(DecodeTask task) {
        return task != null && task.epoch == captureEpoch && task.mediaToken == outputToken;
    }
    /** Coalesce notifications; read both reasons on main instead of replaying stale booleans. */
    /** 立刻给正在播放的媒体发降音指令；token 不属于当前媒体时什么都不做。 */
    private void duckMediaNow(long token) {
        if (token == 0L || audio == null) return;
        try {
            Bundle value = request(LocalProtocol.DUCK, token);
            value.putBoolean("duck", true);
            audio.send(value, null);
            // A wake during music has to stay quiet through the whole one-breath
            // command, not just the first 1.2 s: the owner reported the song coming
            // back up mid-sentence, which reads as "the interrupt was ignored".
            // 8 s matches the VAD latch and the wake window, and any decoded segment
            // keeps refreshing it via decodeDuck().
            duckHoldUntil = SystemClock.elapsedRealtime() + 8000L;
        } catch (RuntimeException | LinkageError ignored) { }
    }
    private void updateDuck() {
        if (destroyed) return;
        if (duckUpdate != null) main.removeCallbacks(duckUpdate);
        long now = SystemClock.elapsedRealtime();
        boolean active = vadDuck || vadLatch || decodeDuck(inFlightDecode) || decodeDuck(pendingDecode);
        long hold = !active && duckHoldUntil > now ? duckHoldUntil - now : 0L;
        duckUpdate = new DuckTask(this, captureEpoch, outputToken);
        if (hold > 0 ? !main.postDelayed(duckUpdate, hold) : !main.post(duckUpdate)) duckUpdate = null;
    }
    private static final class WaitingExpiry implements Runnable {
        final CoreService owner; final DecodeTask task;
        WaitingExpiry(CoreService owner, DecodeTask task) { this.owner = owner; this.task = task; }
        @Override public void run() {
            synchronized (owner) {
                if (owner.pendingDecode != task) return;
                // Handler uses uptime, whereas policy uses elapsedRealtime (including sleep).
                long remaining = MAX_WAIT_MS - (SystemClock.elapsedRealtime() - task.endedAt);
                if (remaining > 0) { owner.main.postDelayed(this, remaining); return; }
                owner.decodeExpired++; owner.clearPendingDecode(); owner.updateDuck();
            }
        }
    }
    @Override public void micStatus(boolean available) { status(available ? "本地麦克风已打开" : "麦克风暂未就绪，正在有界重试"); }
    @Override public void onDestroy() {
        if (self == this) self = null;
        if (controller != null) {
            synchronized (controller) { synchronized (this) { destroyLocked(); } }
        } else {
            synchronized (this) { destroyLocked(); }
        }
    }
    private void destroyLocked() {
        if (destroyed) return;
        main.removeCallbacks(idleCheck);
        cancelSleepTimer(); sleepTimer.shutdownNow();
        enabled = false; mic.stop(); if (kws != null) kws.stop();
        // Send STOP while the transport is still live, before closing its session.
        controller.stop(SystemClock.elapsedRealtime());
        destroyed = true; ready = false; audioReady = false;
        decoding.set(false); inFlightDecode = null; duckUpdate = null; // Posted completion may be removed.
        inputEpoch++;
        if (inputReconnect != null) main.removeCallbacks(inputReconnect);
        inputReconnect = null;
        if (input != null) input.close();
        clearDeadline(); observer = null;
        if (audio != null) audio.close(); if (hardware != null) hardware.close();
        if (weather != null) weather.close();
        if (steward != null) steward.close();
        if (musicClient != null) musicClient.close();
        if (voiceClient != null) { voiceClient.close(); voiceClient = null; }
        main.removeCallbacksAndMessages(null);
        if (wakeLock.isHeld()) wakeLock.release();
        worker.execute(new CloseTask(this)); worker.shutdown(); cloudPool.shutdown(); decodePool.shutdown(); stopForeground(true); super.onDestroy();
    }
    private static final class AudioEvents implements ModuleClient.Listener {
        final CoreService owner; final int epoch;
        AudioEvents(CoreService owner, int epoch) { this.owner = owner; this.epoch = epoch; }
        @Override public void connected(int capabilities) {
            if (owner.destroyed || epoch != owner.connectionEpoch) return;
            owner.reconnectAttempts = 0;
            owner.audioNaviBookmark = (capabilities & LocalProtocol.CAP_NAVI_BOOKMARK) != 0;
            owner.audioReady = (capabilities & LocalProtocol.CAP_PLAY) != 0 && (capabilities & LocalProtocol.CAP_SPEAK) != 0;
            owner.status(owner.audioReady ? "本地播放器接口已连接；监听保持当前设置" : "播放器能力不完整"); owner.maybeListen();
        }
        @Override public void unavailable(String reason) {
            owner.main.post(new AudioLost(owner, reason, owner.outputToken, epoch));
        }
        @Override public void event(Bundle event) {
            long token = event.getLong("generation", 0);
            int kind = event.getInt("state", 0);
            if (owner.destroyed || epoch != owner.connectionEpoch) return;
            // Volume uses the session/epoch and op, never the active media token/timeline.
            // Its COMPLETED confirms digital gain only; all other lifecycle states stay isolated.
            if (event.getInt("op") == LocalProtocol.VOLUME) {
                if (kind == LocalProtocol.COMPLETED && "digital_gain_applied".equals(event.getString("reason")))
                    owner.status("数字增益已应用；硬件响度待现场确认");
                else if (kind == LocalProtocol.FAILED || kind == LocalProtocol.REJECTED)
                    owner.status("数字增益变更失败，音量未确认");
                return;
            }
            if (!owner.state.current(token) || token != owner.outputToken
                    || event.getInt("op") == LocalProtocol.STOP) return;
            // Control acknowledgements must never masquerade as natural completion.
            int op = event.getInt("op");
            if (kind == LocalProtocol.COMPLETED && op != 0 && op != LocalProtocol.PLAY
                    && op != LocalProtocol.PLAY_STREAM && op != LocalProtocol.SPEAK) return;
            // Our own speech ended: shrink the echo window to the observed end. TTS replies
            // often carry no scene, so this must run before the scene branches below —
            // otherwise the window kept the byte/char estimate and swallowed the command the
            // user spoke a second after the reply ("天气预报" was eaten by a chat reply).
            if (kind == LocalProtocol.COMPLETED && !owner.outputMedia)
                owner.tightenTalk(SystemClock.elapsedRealtime());
            InteractionTimeline.Scene scene = owner.timeline.onEvent(token, kind);
            if (kind == LocalProtocol.STARTED && scene != null) {
                if (!owner.controller.prepared(token, owner.outputMedia, SystemClock.elapsedRealtime())) return;
                if (owner.outputMedia) owner.rememberNaviId(op == LocalProtocol.PLAY_STREAM
                        && token == owner.preparedNaviToken ? owner.preparedNaviId : "");
                owner.clearDeadline(); owner.outputPending = false; owner.updateDuck();
                owner.sendScene(token, scene.face, scene.motionCue);
                owner.status(owner.outputMedia ? (event.getInt("op") == LocalProtocol.PLAY_STREAM
                        ? "独立模块开始在线音乐／故事播放" : "独立模块播放本地音乐／故事") : "独立模块播放本地回复");
            } else if (kind == LocalProtocol.COMPLETED && scene != null) {
                boolean wasMedia = owner.outputMedia;
                if (wasMedia && token == owner.preparedNaviToken && op == LocalProtocol.PLAY_STREAM)
                    owner.rememberNaviId("");
                owner.clearDeadline(); owner.outputPending = false; owner.outputMedia = false; owner.outputToken = 0;
                owner.controller.finished(token, true, SystemClock.elapsedRealtime());
                // Completion may synchronously create a new random query/output.
                if (!owner.state.current(token)) {
                    Log.i("XiaobaiCore", "COMPLETE_STALE token=" + token + " gen=" + owner.state.generation()
                            + " ducked=" + owner.duckedMedia + " media=" + owner.activeMedia);
                    return;
                }
                Log.i("XiaobaiCore", "COMPLETE token=" + token + " wasMedia=" + wasMedia
                        + " ducked=" + owner.duckedMedia + " media=" + owner.activeMedia);
                if (wasMedia) {
                    String finished = owner.activeMedia;
                    owner.activeMedia = null;
                    NowPlaying.clear();
                    owner.sendScene(token, 102, BiliMusicContract.MOTION_TURN_CENTER);
                    // 本地音乐自动连播；在线点歌播完不连播（省流量、不误播）。
                    if (finished != null && finished.startsWith("music/") && op == LocalProtocol.PLAY)
                        owner.autoNext();
                } else if (owner.duckedMedia) {
                    // The sentence rode on top of a song; hand the output back to the song.
                    owner.duckedMedia = false;
                    boolean alive = event.getBoolean("media_alive", true);
                    boolean resumed = alive && owner.state.continueMedia(token, SystemClock.elapsedRealtime());
                    if (resumed) {
                        owner.duckResumeToken = token;
                        owner.outputToken = token; owner.outputPending = true; owner.outputMedia = true;
                        owner.sendScene(token, 104, BiliMusicContract.MOTION_GENTLE_SWAY);
                    } else {
                        String finished = owner.activeMedia;
                        owner.activeMedia = null;
                        NowPlaying.clear();
                        owner.sendScene(token, 102, BiliMusicContract.MOTION_TURN_CENTER);
                        if (finished != null && finished.startsWith("music/")) owner.autoNext();
                    }
                } else {
                    owner.sendScene(token, owner.selectedFace);
                }
            } else if (kind == LocalProtocol.STOPPED) {
                // A stop is final whatever the timeline knows: the panel/voice stop path
                // reached the module without a scene, and gating on scene left media=true
                // for good (no sleep, music face repainted every 20s, panel never dimmed).
                NowPlaying.clear();
                owner.activeMedia = null;
                owner.duckedMedia = false; owner.duckResumeToken = 0;
                owner.outputMedia = false; owner.outputPending = false; owner.outputToken = 0;
                owner.clearDeadline();
                owner.controller.stop(SystemClock.elapsedRealtime());
                if (scene == null) owner.sendScene(Math.max(1L, owner.state.generation()), 102,
                        BiliMusicContract.MOTION_TURN_CENTER);
            } else if (kind == LocalProtocol.FAILED || kind == LocalProtocol.REJECTED) {
                if (token != 0 && token == owner.duckResumeToken) {
                    // The song ended between the sentence's start and its end, so the
                    // player no longer has a player to resume. That is a finished
                    // song, not a voice failure: advance instead of showing face 120.
                    owner.duckResumeToken = 0;
                    owner.duckedMedia = false;
                    String finished = owner.activeMedia;
                    owner.activeMedia = null;
                    NowPlaying.clear();
                    owner.sendScene(token, 102, BiliMusicContract.MOTION_TURN_CENTER);
                    if (finished != null && finished.startsWith("music/")) owner.autoNext();
                } else owner.failed(token);
            }
            else if (scene != null) {
                if (token != 0 && token == owner.duckResumeToken) owner.duckResumeToken = 0;
                owner.sendScene(token, scene.face,
                    kind == LocalProtocol.RESUMED && owner.outputMedia ? BiliMusicContract.MOTION_GENTLE_SWAY : "hold");
            }
        }
    }
    private static final class AudioLost implements Runnable {
        final CoreService owner; final String reason; final long token; final int epoch;
        AudioLost(CoreService owner, String reason, long token, int epoch) { this.owner = owner; this.reason = reason; this.token = token; this.epoch = epoch; }
        @Override public void run() {
            if (owner.destroyed || epoch != owner.connectionEpoch) return;
            if (owner.audio == null || !owner.audio.ready()) {
                owner.audioReady = false; owner.mic.stop();
                owner.controller.stop(SystemClock.elapsedRealtime());
                if (owner.wakeLock.isHeld()) owner.wakeLock.release();
                owner.scheduleReconnect();
            } else if (token != 0 && token == owner.outputToken) owner.failed(token);
            owner.status("本地播放器接口状态：" + reason);
        }
    }
    private void scheduleReconnect() {
        if (destroyed || reconnectTask != null || reconnectAttempts >= 5) return;
        reconnectTask = new Reconnect(this, connectionEpoch);
        main.postDelayed(reconnectTask, Math.min(30000L, 1000L << reconnectAttempts++));
    }
    private static final class Reconnect implements Runnable {
        final CoreService owner; final int epoch;
        Reconnect(CoreService owner, int epoch) { this.owner=owner; this.epoch=epoch; }
        @Override public void run() {
            owner.reconnectTask=null;
            if (!owner.destroyed && epoch==owner.connectionEpoch && !owner.audioReady) owner.connectModules();
        }
    }
    private static final class InputEvents implements ModuleClient.Listener {
        final CoreService owner; final int epoch; final InputGate gate = new InputGate();
        boolean available, retired;
        InputEvents(CoreService owner, int epoch) { this.owner = owner; this.epoch = epoch; }
        private boolean current() { return !owner.destroyed && !retired && epoch == owner.inputEpoch; }
        @Override public void connected(int capabilities) {
            if (!current()) return;
            available = (capabilities & LocalProtocol.CAP_INPUT) != 0;
            if (!available) { unavailable("input_capability_missing"); return; }
            owner.inputRetries = 0;
            if (owner.inputReconnect != null) owner.main.removeCallbacks(owner.inputReconnect);
            owner.inputReconnect = null;
            Log.i(TAG, "INPUT_CONNECTED");
        }
        @Override public void unavailable(String reason) {
            if (!current()) return;
            available = false; retired = true; gate.close(); owner.retryInput();
            Log.i(TAG, "INPUT_DISCONNECTED");
        }
        @Override public void event(Bundle event) {
            if (!current() || !available || owner.input == null || !owner.input.ready()) return;
            try {
                if (event == null || event.size() != 6 || event.hasFileDescriptors()
                        || !(event.get("version") instanceof Integer) || event.getInt("version") != LocalProtocol.VERSION
                        || !(event.get("session") instanceof String) || !LocalProtocol.identifier(event.getString("session"))
                        || !(event.get("op") instanceof Integer) || event.getInt("op") != LocalProtocol.INPUT
                        || !(event.get("kind") instanceof Integer) || !(event.get("sequence") instanceof Long)
                        || !(event.get("elapsed_ms") instanceof Long)) return;
                int kind = event.getInt("kind");
                if (gate.accept(kind, event.getLong("sequence"), event.getLong("elapsed_ms"), SystemClock.elapsedRealtime()))
                    owner.physicalInput(kind);
            } catch (RuntimeException ignored) { }
        }
    }
    private static final class InputReconnect implements Runnable {
        final CoreService owner; final int epoch;
        InputReconnect(CoreService owner, int epoch) { this.owner = owner; this.epoch = epoch; }
        @Override public void run() {
            if (owner.destroyed || epoch != owner.inputEpoch) return;
            owner.inputReconnect = null; owner.connectInput();
        }
    }
    private static final class HardwareEvents implements ModuleClient.Listener {
        final CoreService owner;
        HardwareEvents(CoreService owner) { this.owner = owner; }
        @Override public void connected(int capabilities) {
            Log.i(TAG, "HARDWARE_CONNECTED capabilities=" + capabilities + " motion=on-demand");
            owner.main.postDelayed(new Runnable() {
                @Override public void run() { if (!owner.destroyed) owner.queryVolume(); }
            }, 2500L);
            // The neck has no absolute position, so a cold boot leaves it at the left limit.
            // One controlled recenter to our own center preset (same path as 回到中间).
            if (!owner.bootCentered && (capabilities & LocalProtocol.CAP_MOTION) != 0) {
                owner.bootCentered = true;
                owner.main.postDelayed(new Runnable() {
                    @Override public void run() {
                        if (owner.destroyed) return;
                        Log.i(TAG, "BOOT_CENTER requested");
                        owner.motion(102, "turn_center", "开机回到中间");
                    }
                }, 15000L);
            }
        }
        @Override public void unavailable(String reason) { Log.i(TAG, "HARDWARE_STATUS=" + reason); }
        @Override public void event(Bundle event) {
            if (event.getInt("op") == LocalProtocol.VOLUME) {
                boolean ok = event.getInt("state") == LocalProtocol.COMPLETED;
                int step = event.getInt("step", -1);
                // Any answer — even a failure — proves the module executed the request, so
                // the bounded resend in armVolumeAck() must stand down.
                owner.volumeAckToken = event.getLong("generation", 0);
                if (ok && step >= 0) owner.adoptVolumeStep(step);
                owner.status(ok ? "软件音量与线出增益已读回" : "音量变更未确认");
            }
        }
    }
    private static final class Initialize implements Runnable {
        final CoreService owner; final int attempt;
        Initialize(CoreService owner) { this(owner, 1); }
        Initialize(CoreService owner, int attempt) { this.owner = owner; this.attempt = attempt; }
        @Override public void run() {
            boolean ok = false;
            try {
                if (owner.content == null) owner.content = BundleContent.load(owner, owner.router);
                owner.importExternalMusic();
                ok = owner.ensureAsr();
            } catch (Exception | LinkageError e) { Log.e(TAG, "Local init failed: " + e.getClass().getSimpleName()); }
            if (!ok && !owner.destroyed && attempt < MODEL_LOAD_ATTEMPTS) {
                Log.i(TAG, "LOCAL_MODEL retry " + attempt);
                owner.main.postDelayed(new Initialize(owner, attempt + 1), MODEL_LOAD_RETRY_MS);
                return;
            }
            owner.main.post(new Initialized(owner, ok));
        }
    }
    private static final class Initialized implements Runnable {
        final CoreService owner; final boolean ok;
        Initialized(CoreService owner, boolean ok) { this.owner = owner; this.ok = ok; }
        @Override public void run() {
            if (owner.destroyed) return; owner.ready = ok;
            owner.status(ok ? "离线资源与识别引擎就绪；本地模块独立；监听默认关闭" : "本地资源初始化失败，监听保持关闭");
            owner.maybeListen();
            // Warm the iFlytek stream once per process: the first begin after a cold
            // boot pays DNS+TLS+WS, which is what made the first command of a session
            // the slowest one.  Probe only: no audio, no result.
            if (ok) owner.main.postDelayed(new WarmCloud(owner), 5000L);
        }
    }
    private static final class WarmCloud implements Runnable {
        final CoreService owner;
        WarmCloud(CoreService owner) { this.owner = owner; }
        @Override public void run() {
            VoiceClient client;
            synchronized (owner) { if (owner.destroyed) return; client = owner.voiceClient; }
            if (client == null || !client.ready()) return;
            boolean began = client.beginStream();
            String text = "";
            try { if (began) text = client.finishStream(); } catch (RuntimeException ignored) { }
            Log.i(TAG, "ASR_WARM begin=" + began + " chars=" + (text == null ? 0 : text.length()));
        }
    }
    /** One outstanding remote decode, no queue; timeout cannot cancel a Binder transaction. */
    static final class BoundedAsrCall {
        static String call(final CoreService owner, final VoiceClient client,
                           short[] samples, final int count, long waitMs,
                           final long epoch, final long session, final long endedAt) {
            if (client == null || waitMs <= 0 || !owner.cloudAllowed(epoch, session)
                    || !owner.remoteAsrBusy.compareAndSet(false, true)) {
                Log.i(TAG, "ASR_REMOTE outcome=skipped");
                return "";
            }
            // The worker wipes its input on return; a late Binder call owns a separate bounded buffer.
            final short[] pcm = samples == null ? null : java.util.Arrays.copyOf(samples, count);
            java.util.concurrent.FutureTask<String> task = new java.util.concurrent.FutureTask<String>(
                    new java.util.concurrent.Callable<String>() {
                @Override public String call() {
                    try {
                        // Recheck on the actual dispatch thread after scheduling/copying.
                        if (!owner.cloudAllowed(epoch, session)
                                || !fresh(endedAt, SystemClock.elapsedRealtime(), MAX_RESULT_MS)
                                || (pcm == null && !owner.streamEnabled())) return "";
                        String result = pcm == null ? client.finishStream() : client.transcribe(pcm, count);
                        return owner.cloudAllowed(epoch, session) ? result : "";
                    }
                    finally {
                        if (pcm != null) java.util.Arrays.fill(pcm, (short)0);
                        owner.remoteAsrBusy.set(false);
                    }
                }
            });
            Thread thread = new Thread(task, "asr-remote-bounded");
            thread.setDaemon(true);
            try {
                thread.start();
            } catch (RuntimeException failure) {
                if (pcm != null) java.util.Arrays.fill(pcm, (short)0);
                owner.remoteAsrBusy.set(false);
                return "";
            }
            try {
                String result = task.get(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS);
                return result == null ? "" : result.trim();
            } catch (java.util.concurrent.TimeoutException timeout) {
                Log.i(TAG, "ASR_REMOTE outcome=timeout wait_ms=" + waitMs);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (java.util.concurrent.ExecutionException failed) {
                Log.i(TAG, "ASR_REMOTE outcome=error");
            }
            // Keep the busy gate until actual completion; late results have no delivery callback.
            return "";
        }
    }
    private static final class DecodeTask implements Runnable {
        final CoreService owner; final short[] samples;
        final long revision, epoch, endedAt, mediaToken, cloudSession;
        Runnable expiry;
        DecodeTask(CoreService owner, short[] samples, long revision) {
            this(owner, samples, revision, owner.captureEpoch, SystemClock.elapsedRealtime(), owner.outputToken);
        }
        DecodeTask(CoreService owner, short[] samples, long revision, long epoch, long endedAt, long mediaToken) {
            this.owner = owner; this.samples = samples; this.revision = revision;
            this.epoch = epoch; this.endedAt = endedAt; this.mediaToken = mediaToken;
            this.cloudSession = owner.activeCloudSession();
        }
        @Override public void run() {
            String text = ""; long began = SystemClock.elapsedRealtime();
            long decodeMs = -1, cpuMs = -1, streamMs = -1, localMs = -1, cloudMs = -1;
            String provider = "none";
            boolean localFailed = false;
            int outcome = AsrDiagnostics.SKIPPED;
            try {
                long currentRevision = owner.controller.revision();
                boolean valid;
                synchronized (owner) {
                    valid = !owner.suppressMic() && epoch == owner.captureEpoch
                            && revision == currentRevision && fresh(endedAt, SystemClock.elapsedRealtime(), MAX_WAIT_MS);
                    if (!valid) owner.decodeStale++;
                }
                if (valid) {
                    owner.main.post(new DecodeAttention(owner, this));
                    outcome = AsrDiagnostics.CALLED;
                    long cpuBegan = diagnosticCpuTime();
                    long decodeBegan = SystemClock.elapsedRealtime();
                    int decodeCount = trimAudio(samples);
                    // 流式：音频在说话期间已传完，这里通常只剩末帧与最终结果。
                    if (owner.streamOpen && owner.streamFedAt != 0L && owner.streamEpoch == epoch
                            && owner.cloudAllowed(epoch, cloudSession)) {
                        owner.streamOpen = false;
                        owner.streamBusy = true;
                        // Authorise with the live session, not the id the socket was opened
                        // under: BoundedAsrCall re-checks cloudAllowed() before returning and
                        // the counter moved when the utterance began.
                        long streamSession = cloudSession;
                        long streamBegan = SystemClock.elapsedRealtime();
                        try {
                            text = BoundedAsrCall.call(owner, owner.voiceClient, null, 0, STREAM_WAIT_MS,
                                    epoch, streamSession, endedAt);
                        } catch (Exception ignored) { text = null; }
                        finally { owner.streamBusy = false; }
                        streamMs = AsrDiagnostics.duration(streamBegan, SystemClock.elapsedRealtime());
                        if (text != null && !text.trim().isEmpty()) provider = "stream";
                        owner.streamDead = streamSession;
                    }
                    else if (owner.streamOpen) {
                        Log.i(TAG, "ASR_STREAM skip fed=" + owner.streamFedAt + " epoch=" + (owner.streamEpoch == epoch)
                                + " allowed=" + owner.cloudAllowed(epoch, cloudSession)
                                + " open=" + owner.streamOpen);
                    }
                    // A segment that arrives between the cue and the first real word (the wake
                    // pre-roll) used to close the preopened stream here, which cost the turn its
                    // connection and pushed it onto the 3 s one-shot path. Streams that never
                    // receive audio are disposed of by scheduleStreamIdleClose instead.
                    // A valid stream result is final. Otherwise run local and cloud in
                    // parallel and take the first non-empty result: serializing them here
                    // stacked the cloud wait on top of a slow local decode.
                    // A valid stream result is final. Otherwise run local and cloud in
                    // parallel and take the FIRST NON-EMPTY result. Each provider gets a
                    // thread of its own and a latch releases the wait as soon as either
                    // answers; a provider that finishes empty must not delay the other,
                    // and a fast cloud answer must not sit behind the local decode.
                    if (text == null || text.trim().isEmpty()) {
                        final boolean cloudReady = owner.voiceClient != null && owner.voiceClient.ready();
                        // The local decode is a blocking native call (~1.6ms per audio ms).
                        // It runs on its own thread so a cloud answer that finishes first
                        // ends the wait immediately instead of queueing behind the decode.
                        final java.util.concurrent.atomic.AtomicBoolean localDone =
                                new java.util.concurrent.atomic.AtomicBoolean();
                        final java.util.concurrent.atomic.AtomicBoolean cloudDone =
                                new java.util.concurrent.atomic.AtomicBoolean();
                        final java.util.concurrent.atomic.AtomicReference<String> localRef =
                                new java.util.concurrent.atomic.AtomicReference<String>();
                        final java.util.concurrent.atomic.AtomicReference<String> cloudRef =
                                new java.util.concurrent.atomic.AtomicReference<String>();
                        final java.util.concurrent.atomic.AtomicBoolean localFail =
                                new java.util.concurrent.atomic.AtomicBoolean();
                        final java.util.concurrent.atomic.AtomicLong localDur =
                                new java.util.concurrent.atomic.AtomicLong(-1L);
                        java.util.concurrent.Future<?> cloudFuture = null;
                        short[] cloudPcm = null;
                        long cloudBegan = 0L;
                        long localBeganAt = 0L;
                        if (cloudReady) {
                            // Cloud is the primary decoder on this device: the local model needs
                            // ~1.6 ms of CPU per audio ms (a 6 s sentence takes ~10 s), while
                            // the cloud answers in 2.4-3.3 s. Local decode also steals CPU from
                            // the VAD and the wake detector. Never gate the cloud on the local
                            // model being present - a failed local load used to disable both.
                            // The cloud thread copies lazily; hand it its own buffer so the
                            // worker's wipe of samples() cannot race it.
                            cloudBegan = SystemClock.elapsedRealtime();
                            cloudPcm = java.util.Arrays.copyOf(samples, decodeCount);
                            final short[] pcm = cloudPcm;
                            cloudFuture = owner.cloudPool.submit(new java.util.concurrent.Callable<String>() {
                                @Override public String call() {
                                    String result = "";
                                    try {
                                        result = BoundedAsrCall.call(owner, owner.voiceClient, pcm, pcm.length,
                                                Math.min(CLOUD_WAIT_MS, Math.max(0L, MAX_RESULT_MS
                                                        - (SystemClock.elapsedRealtime() - endedAt))),
                                                epoch, cloudSession, endedAt);
                                    } catch (Exception ignored) { }
                                    cloudRef.set(result == null ? "" : result);
                                    cloudDone.set(true);
                                    return cloudRef.get();
                                }
                            });
                        }

                        // The decode no longer runs on this thread, so it needs its own copy:
                        // the worker wipes samples() in the finally below, possibly while the
                        // local decode is still reading it.
                        try {
                            if (!cloudReady && (owner.asr != null || owner.ensureAsr())) {
                                final short[] localPcm = java.util.Arrays.copyOf(samples, decodeCount);
                                final int count = decodeCount;
                                localBeganAt = SystemClock.elapsedRealtime();
                                owner.decodePool.execute(new Runnable() {
                                    @Override public void run() {
                                        long began = SystemClock.elapsedRealtime();
                                        String result = null;
                                        try {
                                            result = owner.asr.decode(localPcm, count);
                                        } catch (Exception decodeError) {
                                            // Surface local decode failures in diagnostics; still fall through to cloud.
                                            localFail.set(true);
                                        } finally {
                                            localDur.set(AsrDiagnostics.duration(began, SystemClock.elapsedRealtime()));
                                            localRef.set(result);
                                            java.util.Arrays.fill(localPcm, (short)0);
                                            localDone.set(true);
                                        }
                                    }
                                });
                            } else {
                                localDone.set(true);
                            }
                        } catch (RuntimeException skipped) {
                            localDone.set(true);
                        }

                        // Take the first non-empty answer and stop; if the cloud comes back
                        // empty, keep waiting for the local decode until the hard deadline.
                        long pollBegan = SystemClock.elapsedRealtime();
                        // Each provider gets its own ceiling. The cloud call has been seen to
                        // ignore the budget handed to it and run for 13s; waiting on it after
                        // its own deadline only lengthens the endpoint without adding a result.
                        long localDeadline = localBeganAt > 0L ? localBeganAt + MAX_WAIT_MS : 0L;
                        long cloudDeadline = cloudBegan > 0L ? cloudBegan + CLOUD_WAIT_MS : 0L;
                        while (true) {
                            String local = localRef.get();
                            if (local != null && !local.trim().isEmpty()) {
                                text = local; provider = "local"; break;
                            }
                            String cloud = cloudRef.get();
                            if (cloud != null && !cloud.trim().isEmpty()) {
                                text = cloud; provider = "cloud"; break;
                            }
                            boolean localSettled = localDone.get(), cloudSettled = cloudDone.get();
                            if (localSettled && cloudSettled) break;
                            long now = SystemClock.elapsedRealtime();
                            if ((localSettled || now >= localDeadline)
                                    && (cloudSettled || now >= cloudDeadline)) break;
                            try {
                                Thread.sleep(10L);
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                break;
                            }
                        }
                        localMs = localDur.get();
                        if (localMs < 0L) localMs = AsrDiagnostics.duration(decodeBegan, SystemClock.elapsedRealtime());
                        localFailed = localFail.get();
                        cloudMs = AsrDiagnostics.duration(cloudBegan == 0L ? pollBegan : cloudBegan,
                                SystemClock.elapsedRealtime());
                        if (cloudPcm != null) {
                            java.util.Arrays.fill(cloudPcm, (short)0);
                            cloudFuture.cancel(true);
                        }
                        // Cloud came back empty (network, quota, silence): fall back to the
                        // local model inline. It is slow, but a slow answer beats no answer.
                        if ((text == null || text.trim().isEmpty()) && cloudReady
                                && (owner.asr != null || owner.ensureAsr())
                                && fresh(endedAt, SystemClock.elapsedRealtime(), MAX_RESULT_MS)
                                && decodeFitsBudget(endedAt, SystemClock.elapsedRealtime(), decodeCount)) {
                            try {
                                long fallbackBegan = SystemClock.elapsedRealtime();
                                String fallback = owner.asr.decode(samples, decodeCount);
                                localMs = AsrDiagnostics.duration(fallbackBegan, SystemClock.elapsedRealtime());
                                if (fallback != null && !fallback.trim().isEmpty()) {
                                    text = fallback; provider = "local-fallback";
                                }
                            } catch (Exception | LinkageError ignored) { }
                        }
                    }
                    if (localFailed && (text == null || text.trim().isEmpty()))
                        outcome = AsrDiagnostics.ERROR;
                    decodeMs = AsrDiagnostics.duration(decodeBegan, SystemClock.elapsedRealtime());
                    cpuMs = AsrDiagnostics.duration(cpuBegan, diagnosticCpuTime());
                }
            }
            catch (RuntimeException | LinkageError e) {
                outcome = AsrDiagnostics.ERROR; Log.e(TAG, "Local decode error");
            }
            finally { java.util.Arrays.fill(samples, (short)0); }
            long finished = SystemClock.elapsedRealtime();
            Log.i(TAG, "ASR_STAGES provider=" + provider
                    + " queue_ms=" + AsrDiagnostics.duration(endedAt, began)
                    + " stream_ms=" + streamMs + " local_ms=" + localMs + " cloud_ms=" + cloudMs
                    + " task_ms=" + AsrDiagnostics.duration(began, finished)
                    + " endpoint_ms=" + AsrDiagnostics.duration(endedAt, finished));
            owner.asrDiagnostics.worker(samples.length, AsrDiagnostics.duration(endedAt, began),
                    decodeMs, cpuMs, AsrDiagnostics.duration(began, finished), outcome);
            owner.postDecoded(new Decoded(owner, this, text == null ? "" : text, finished - began));
        }

        private static int trimAudio(short[] samples) {
            if (samples == null || samples.length <= 24000) return samples == null ? 0 : samples.length;
            int step = 512;
            int lastActive = samples.length;
            for (int i = samples.length - step; i >= 16000; i -= step) {
                long energy = 0;
                for (int j = 0; j < step; j++) {
                    short s = samples[i + j];
                    energy += (long)s * s;
                }
                if (Math.sqrt((double)energy / (double)step) >= 1400.0) {
                    lastActive = i + step;
                    break;
                }
            }
            int trimmed = Math.min(samples.length, lastActive + 8000);
            return Math.max(24000, trimmed);
        }
    }
    private static long diagnosticCpuTime() {
        try { return SystemClock.currentThreadTimeMillis(); }
        catch (RuntimeException | LinkageError ignored) { return -1; }
    }
    private static final class Decoded implements Runnable {
        final CoreService owner; final DecodeTask task; final String text; final long ms;
        final long postedAt = SystemClock.elapsedRealtime();
        Decoded(CoreService owner, DecodeTask task, String text, long ms) {
            this.owner = owner; this.task = task; this.text = text; this.ms = ms;
        }
        @Override public void run() { owner.decoded(this); }
    }
    private static final class CloseTask implements Runnable {
        final CoreService owner;
        CloseTask(CoreService owner) { this.owner = owner; }
        @Override public void run() { if (owner.asr != null) { owner.asr.close(); owner.asr = null; } }
    }
    private static final class StatusTask implements Runnable {
        final CoreService owner; final String text;
        StatusTask(CoreService owner, String text) { this.owner = owner; this.text = text; }
        @Override public void run() { owner.status(text); }
    }
    private static final class DuckTask implements Runnable {
        final CoreService owner; final long epoch, token;
        DuckTask(CoreService owner, long epoch, long token) { this.owner = owner; this.epoch = epoch; this.token = token; }
        @Override public void run() {
            synchronized (owner) {
                if (owner.duckUpdate != this) return;
                owner.duckUpdate = null;
                if (!owner.destroyed && epoch == owner.captureEpoch && owner.audioReady
                        && token != 0 && token == owner.outputToken && owner.outputMedia) {
                    boolean duck = (owner.steward != null && owner.steward.quiet())
                            || owner.vadLatch || (owner.vadDuck && owner.vadDuckToken == token)
                            || owner.decodeDuck(owner.inFlightDecode) || owner.decodeDuck(owner.pendingDecode);
                    boolean held = !duck && owner.duckHoldUntil > SystemClock.elapsedRealtime();
                    if (!duck && !held) owner.duckIgnoreUntil = SystemClock.elapsedRealtime() + 2500L;
                    Bundle value = request(LocalProtocol.DUCK, token); value.putBoolean("duck", duck || held); owner.audio.send(value, null);
                }
            }
        }
    }
    private static final class OutputTimeout implements Runnable {
        final CoreService owner; final long token;
        OutputTimeout(CoreService owner, long token) { this.owner = owner; this.token = token; }
        @Override public void run() { if (owner.outputToken == token && owner.outputPending) owner.failed(token); }
    }
}
