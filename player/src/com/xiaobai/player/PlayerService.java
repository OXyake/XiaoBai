package com.xiaobai.player;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import org.json.JSONObject;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 极简网络音频播放与硬件拾音服务，适配 Android 4.4 (API 19)。
 */
public class PlayerService extends Service
        implements MediaPlayer.OnPreparedListener,
                   MediaPlayer.OnCompletionListener,
                   MediaPlayer.OnErrorListener {

    public static final String TAG = "XiaobaiPlayer";
    public static final String ACTION_PLAY = "com.xiaobai.player.PLAY";
    public static final String ACTION_STOP = "com.xiaobai.player.STOP";
    public static final String ACTION_PAUSE = "com.xiaobai.player.PAUSE";
    public static final String ACTION_SPEAK = "com.xiaobai.player.SPEAK";
    public static final String ACTION_VOL_UP = "com.xiaobai.player.VOL_UP";
    public static final String ACTION_VOL_DOWN = "com.xiaobai.player.VOL_DOWN";
    public static final String EXTRA_URL = "url";
    public static final String EXTRA_TITLE = "title";

    public static volatile boolean isTTS = false;
    private static volatile PlayerService instance;
    private static final AtomicLong interactionVersion = new AtomicLong(0);
    private static volatile long suppressMicUntil = 0;
    private int completionFace = 104;
    private volatile boolean destroyed = false;
    private boolean preparing = false;
    private boolean paused = false;
    private boolean mediaIsSpeech = false;
    private long nativeSpeechToken = 0;
    private boolean stoppingNativeSpeech;
    private Runnable prepareDeadline;
    private volatile long conversationUntil = 0;
    private DeviceSteward deviceSteward;
    private boolean nightMode = false;
    private int daytimeVolumeStep = 10;

    public static PlayerService currentInstance() { return instance; }

    public boolean acceptsInteraction(long generation) {
        return !destroyed && instance == this && generation == interactionVersion.get();
    }

    public boolean isMediaBusy() {
        return preparing || paused || player != null || nativeSpeechToken != 0 || isTTS;
    }

    public boolean isConversationActive() {
        return SystemClock.elapsedRealtime() < conversationUntil;
    }

    public long beginVoiceInteraction() {
        stopPlayback("new_voice_command");
        markConversationActive();
        return interactionVersion.get();
    }

    public void markConversationActive() {
        conversationUntil = SystemClock.elapsedRealtime() + 20000L;
    }

    private static class LocalCommand implements Runnable {
        private final java.lang.ref.WeakReference<PlayerService> owner;
        private final long generation;
        private final int kind;
        private final String text;
        private final String title;
        private final Intent intent;
        LocalCommand(PlayerService service, long generation, int kind, String text, String title, Intent intent) {
            owner = new java.lang.ref.WeakReference<PlayerService>(service);
            this.generation = generation; this.kind = kind; this.text = text; this.title = title; this.intent = intent;
        }
        @Override public void run() {
            PlayerService service = owner.get();
            if (service == null || !service.acceptsInteraction(generation)) return;
            if (kind == 0) service.playUrl(text, title);
            else if (kind == 1) service.speakOnMain(text);
            else if (kind == 2) service.applyLocalActionOnMain(text);
            else if (kind == 3) service.emitOnMain(intent);
        }
    }

    private void dispatch(LocalCommand command) {
        if (Looper.myLooper() == Looper.getMainLooper()) command.run();
        else animHandler.post(command);
    }

    public void playForGeneration(String url, String title, long generation) {
        dispatch(new LocalCommand(this, generation, 0, url, title, null));
    }

    public void speakForGeneration(String text, long generation) {
        dispatch(new LocalCommand(this, generation, 1, text, null, null));
    }

    public void applyLocalAction(String action, long generation) {
        dispatch(new LocalCommand(this, generation, 2, action, null, null));
    }

    public void emitForGeneration(Intent intent, long generation) {
        dispatch(new LocalCommand(this, generation, 3, null, null, intent));
    }

    private void emitOnMain(Intent intent) {
        if (intent == null) return;
        // This generic route is display-only while motion is isolated. An
        // allowlist also rejects unknown future motor and raw-packet actions.
        if (!"com.gowild.action.face_gif".equals(intent.getAction())) {
            Log.w(TAG, "Motion isolation: blocked non-display emission");
            return;
        }
        int face = intent.getIntExtra("status", 0);
        if (!EmotionPolicy.knownFace(face) && face != 144 && face != -1) return;
        if (face != 1003 && face != 141 && face != 144 && face > 0) completionFace = face;
        sendBroadcast(new Intent("com.gowild.action.face_gif").putExtra("status", face));
    }

    private void applyLocalActionOnMain(String action) {
        if ("stop".equals(action)) stopPlayback("stopped");
        else if ("pause".equals(action)) setPaused(true);
        else if ("resume".equals(action)) setPaused(false);
        else if ("vol_up".equals(action) || "vol_down".equals(action)) adjustVolume("vol_up".equals(action));
    }

    public boolean handleAlarm(String text, long generation) {
        return deviceSteward != null && deviceSteward.handleAlarm(text, generation);
    }

    private void speakOnMain(String text) {
        if (destroyed || text == null || text.trim().length() == 0) return;
        stopPlayback(null);
        OfflineTts.init(this);
        if (!OfflineTts.speak(text)) {
            Log.e(TAG, "STATE=error reason=local-tts-start");
            playUrl("file:///data/local/tmp/prompts/voice_unavailable.mp3", "本地语音暂时不可用");
        }
    }

    public void nativeSpeechStarted(long token, long generation) {
        if (token == 0 || !acceptsInteraction(generation)) return;
        nativeSpeechToken = token;
        isTTS = true;
        EarManager.setPlaying(true);
        if (acceptsInteraction(generation)) sendBroadcast(new Intent("com.gowild.action.face_gif").putExtra("status", 1003));
        scheduleAudioProfile();
    }

    public void nativeSpeechFinished(long token, long generation, boolean success) {
        if (token == 0 || token != nativeSpeechToken || destroyed) return;
        nativeSpeechToken = 0;
        finishSpeech();
        EarManager.setPlaying(player != null && !paused && !preparing);
        if (acceptsInteraction(generation)) {
            sendBroadcast(new Intent("com.gowild.action.face_gif").putExtra("status", nightMode ? 102 : completionFace));
            if (deviceSteward != null) deviceSteward.onSpeechCompleted(success, System.currentTimeMillis());
            if (!success && !stoppingNativeSpeech) animHandler.post(new SpeechFailure(this, generation));
        }
    }

    private static final class SpeechFailure implements Runnable {
        private final PlayerService owner;
        private final long generation;
        SpeechFailure(PlayerService owner, long generation) { this.owner = owner; this.generation = generation; }
        @Override public void run() {
            // A synchronous start failure already dispatched its prompt. Cancellation
            // or replacement must also leave the queued asynchronous notice silent.
            if (owner.acceptsInteraction(generation) && !owner.isMediaBusy())
                owner.playUrl("file:///data/local/tmp/prompts/voice_unavailable.mp3", "本地语音暂时不可用");
        }
    }

    public static long interactionGeneration() {
        return interactionVersion.get();
    }

    public static void invalidateVoiceReplies() {
        interactionVersion.incrementAndGet();
    }

    public static boolean shouldSuppressMic() {
        return isTTS || SystemClock.elapsedRealtime() < suppressMicUntil;
    }

    public static void finishSpeech() {
        if (isTTS) suppressMicUntil = SystemClock.elapsedRealtime() + 350;
        isTTS = false;
    }

    private static class BrainCommand implements Runnable {
        private final java.lang.ref.WeakReference<PlayerService> serviceRef;
        private final String body;
        private final long generation;

        BrainCommand(PlayerService service, String body, long generation) {
            this.serviceRef = new java.lang.ref.WeakReference<PlayerService>(service);
            this.body = body;
            this.generation = generation;
        }

        @Override
        public void run() {
            PlayerService service = serviceRef.get();
            if (service == null || instance != service || generation != interactionVersion.get()) {
                Log.i(TAG, "Ignored stale voice reply");
                return;
            }
            service.applyResponseOnMain(body);
        }
    }

    public void applyBrainResponse(String body, long generation) {
        animHandler.post(new BrainCommand(this, body, generation));
    }

    private void applyResponseOnMain(String body) {
        try {
            JSONObject json = new JSONObject(body);
            if (!json.optBoolean("ok", false)) {
                duckVolume(false);
                return;
            }
            String action = json.optString("action", "");
            String audio = json.optString("audio", "");
            if ("pause".equals(action)) {
                togglePause();
                return;
            }
            if ("vol_up".equals(action) || "vol_down".equals(action)) {
                adjustVolume("vol_up".equals(action));
                return;
            }
            if (json.optBoolean("wake", false) || "stop".equals(action) || audio.length() > 0) {
                stopPlayback("barge_in");
            }
            int face = json.optInt("face", 0);
            if (EmotionPolicy.knownFace(face)) {
                if (face == 102) {
                    emitOnMain(new Intent("com.gowild.action.face_gif").putExtra("status", 144));
                }
                emitOnMain(new Intent("com.gowild.action.face_gif").putExtra("status", face));
            }
            // Temporary all-mode software isolation: legacy turn fields are
            // never executed, including turn=0 (which is not measured center).
            if (json.has("turn")) Log.w(TAG, "Motion request blocked: legacy turn field");
            if (audio.length() > 0) {
                playUrl(audio, json.optString("title", json.optString("reply", "音频")));
                if (EmotionPolicy.knownFace(face) && face != 1003 && face != 141) completionFace = face;
            }
        } catch (Exception e) {
            Log.e(TAG, "Invalid brain response: " + e.getClass().getSimpleName());
        } finally {
            duckVolume(false);
        }
    }

    private MediaPlayer player;
    private String currentUrl = "";
    private EarManager earManager;
    private TouchReceiver touchReceiver;

    private final Handler animHandler = new Handler(Looper.getMainLooper());
    private static class MainCommand implements Runnable {
        private final java.lang.ref.WeakReference<PlayerService> serviceRef;
        private final boolean play;
        private final String argument;
        private final String title;
        private final long generation;

        MainCommand(PlayerService service, boolean play, String argument, String title) {
            this.serviceRef = new java.lang.ref.WeakReference<PlayerService>(service);
            this.play = play;
            this.argument = argument;
            this.title = title;
            this.generation = interactionVersion.get();
        }

        @Override
        public void run() {
            PlayerService service = serviceRef.get();
            if (service == null || !service.acceptsInteraction(generation)) return;
            if (play) service.playUrl(argument, title);
            else service.stopPlayback(argument);
        }
    }
    private volatile boolean isMusicAnimRunning = false;
    private int musicAnimStep = 0;

    private static class MusicAnimTask implements Runnable {
        private final java.lang.ref.WeakReference<PlayerService> serviceRef;
        private static final int[] ANIM_SEQ = {104, 101, 137, 104, 119, 101};

        MusicAnimTask(PlayerService service) {
            this.serviceRef = new java.lang.ref.WeakReference<PlayerService>(service);
        }

        @Override
        public void run() {
            PlayerService service = serviceRef.get();
            if (service == null || !service.isMusicAnimRunning) return;
            try {
                int faceStatus = ANIM_SEQ[service.musicAnimStep % ANIM_SEQ.length];
                service.musicAnimStep++;
                Intent face = new Intent("com.gowild.action.face_gif");
                face.putExtra("status", faceStatus);
                service.sendBroadcast(face);
            } catch (Exception ignored) {}
            service.animHandler.postDelayed(this, 2500);
        }
    }

    private final MusicAnimTask musicAnimRunnable = new MusicAnimTask(this);

    private void startMusicAnimation() {
        if (!isTTS && !isMusicAnimRunning) {
            isMusicAnimRunning = true;
            musicAnimStep = 0;
            animHandler.post(musicAnimRunnable);
        }
    }

    private void stopMusicAnimation() {
        isMusicAnimRunning = false;
        animHandler.removeCallbacks(musicAnimRunnable);
    }

    private static class DuckCommand implements Runnable {
        private final java.lang.ref.WeakReference<PlayerService> serviceRef;
        private final boolean duck;

        DuckCommand(PlayerService service, boolean duck) {
            this.serviceRef = new java.lang.ref.WeakReference<PlayerService>(service);
            this.duck = duck;
        }

        @Override
        public void run() {
            PlayerService service = serviceRef.get();
            if (service != null && instance == service) service.setDucked(duck);
        }
    }

    public static void duckVolume(boolean duck) {
        PlayerService service = instance;
        if (service != null) service.animHandler.post(new DuckCommand(service, duck));
    }

    private void setDucked(boolean duck) {
        if (player != null && !isTTS) {
            try {
                if (duck) {
                    player.setVolume(0.15f, 0.15f);
                } else {
                    player.setVolume(1.0f, 1.0f);
                }
            } catch (Exception ignored) {}
        }
    }

    private android.os.Handler stewardHandler = new android.os.Handler();
    private StewardTask stewardRunnable;

    private static class StewardTask implements Runnable {
        private final PlayerService service;
        public StewardTask(PlayerService service) { this.service = service; }
        @Override
        public void run() {
            if (service.destroyed || instance != service) return;
            try {
                service.checkHourlySteward();
            } catch (Exception ignored) {}
            if (!service.destroyed && service.stewardHandler != null) {
                service.stewardHandler.postDelayed(this, 30000);
            }
        }
    }

    private void checkHourlySteward() {
        if (!destroyed && deviceSteward != null) deviceSteward.tick(System.currentTimeMillis());
    }

    private String getHourlyGreeting(int hour) {
        switch (hour) {
            case 9: return "早上好！9点整啦，元气满满的一天开始咯！";
            case 10: return "上午10点啦，喝口水活动一下身体吧！";
            case 11: return "上午11点整，午饭准备吃什么美味呀？";
            case 12: return "中午12点啦，小哥提醒你按时吃午餐哦！";
            case 13: return "下午1点啦，小睡一会儿下午更有精神！";
            case 14: return "下午2点整，工作学习加油鸭！";
            case 15: return "下午3点啦，下午茶时间到，伸个懒腰吧！";
            case 16: return "下午4点啦，喝杯温水，休息一下眼睛！";
            case 17: return "下午5点整，今天辛苦啦！";
            case 18: return "傍晚6点啦，开开心心享用晚餐吧！";
            case 19: return "晚上7点啦，饭后散散步有益健康！";
            case 20: return "晚上8点整，享受属于你的惬意时光吧！";
            case 21: return "晚上9点啦，准备洗漱休息，小哥祝你有个好梦！";
            default: return "现在是北京时间" + hour + "点整啦！";
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        destroyed = false;
        instance = this;
        currentVolumeStep = Math.max(3, Math.min(15,
                getSharedPreferences("player_settings", Context.MODE_PRIVATE).getInt("volume_step", 10)));
        daytimeVolumeStep = currentVolumeStep;
        deviceSteward = new DeviceSteward(this);
        java.util.Calendar startup = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
        startup.setTimeInMillis(System.currentTimeMillis());
        int hour = startup.get(java.util.Calendar.HOUR_OF_DAY);
        if (hour >= 22 || hour < 8) {
            // Keep the steward's policy state aligned with the parent's cold
            // start, even if its first delayed tick occurs after 08:00.
            deviceSteward.tick(startup.getTimeInMillis());
        } else {
            AudioManager audio = (AudioManager)getSystemService(Context.AUDIO_SERVICE);
            if (audio != null) audio.setStreamVolume(AudioManager.STREAM_MUSIC, currentVolumeStep, 0);
            scheduleAudioProfile();
        }
        earManager = new EarManager(this);
        earManager.start();
        touchReceiver = new TouchReceiver(this);
        try {
            android.content.IntentFilter filter = new android.content.IntentFilter("com.gowild.action.clickUp_action");

            registerReceiver(touchReceiver, filter);
        } catch (Exception ignored) {}
        try {
            stewardRunnable = new StewardTask(this);
            stewardHandler.postDelayed(stewardRunnable, 10000);
        } catch (Exception ignored) {}
        Log.i(TAG, "PlayerService created, physical touch registered, hourly chimes disabled, head motion isolated, EarManager started");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (action != null) invalidateVoiceReplies();
        if (ACTION_PLAY.equals(action)) {
            playUrl(intent.getStringExtra(EXTRA_URL), intent.getStringExtra(EXTRA_TITLE));
        } else if (ACTION_SPEAK.equals(action)) {
            String text = intent.getStringExtra("text");
            if (text != null && text.length() > 0) {
                speakOnMain(text);
            }
        } else if (ACTION_STOP.equals(action)) {
            stopPlayback("stopped");
        } else if (ACTION_PAUSE.equals(action)) {
            togglePause();
        } else if (ACTION_VOL_UP.equals(action)) {
            adjustVolume(true);
        } else if (ACTION_VOL_DOWN.equals(action)) {
            adjustVolume(false);
        }
        return START_STICKY;
    }

    private int currentVolumeStep = 10;
    private volatile boolean volumePending = false;
    private final java.util.concurrent.ExecutorService hardwareExecutor = java.util.concurrent.Executors.newSingleThreadExecutor();
    private long volumeSerial = 0;
    private boolean profilePending = false;

    private static class ProfileTask implements Runnable {
        private final java.lang.ref.WeakReference<PlayerService> owner;
        private final int step;
        private final long serial;
        ProfileTask(PlayerService service, int step, long serial) {
            owner = new java.lang.ref.WeakReference<PlayerService>(service); this.step = step; this.serial = serial;
        }
        @Override public void run() {
            PlayerService service = owner.get();
            if (service == null || service.destroyed) return;
            boolean ok = service.volumeSerial == serial && AudioProfile.apply(step);
            service.animHandler.post(new ProfileDone(service, ok, step, serial));
        }
    }

    private static class ProfileDone implements Runnable {
        private final java.lang.ref.WeakReference<PlayerService> owner;
        private final boolean ok;
        private final int step;
        private final long serial;
        ProfileDone(PlayerService service, boolean ok, int step, long serial) {
            owner = new java.lang.ref.WeakReference<PlayerService>(service); this.ok = ok; this.step = step; this.serial = serial;
        }
        @Override public void run() {
            PlayerService service = owner.get();
            if (service == null || service.destroyed) return;
            service.profilePending = false;
            if (service.volumeSerial != serial) { service.scheduleAudioProfile(); return; }
            if (!ok) Log.e(TAG, "Audio profile readback failed");
            else Log.i(TAG, "Audio profile verified step=" + step + " mic=4");
        }
    }

    private void scheduleAudioProfile() {
        if (destroyed || profilePending) return;
        profilePending = true;
        hardwareExecutor.execute(new ProfileTask(this, currentVolumeStep, volumeSerial));
    }

    public void setNightMode(boolean night) {
        if (destroyed || nightMode == night) return;
        nightMode = night;
        if (night) {
            daytimeVolumeStep = currentVolumeStep;
            conversationUntil = 0;
            // Cancel pending voice and volume results even while no media is
            // yet busy; an in-flight daytime adjustment must not wake DND.
            stopPlayback("night_sleep");
        }
        int target = night ? 3 : daytimeVolumeStep;
        currentVolumeStep = Math.max(3, Math.min(15, target));
        volumeSerial++;
        AudioManager am = (AudioManager)getSystemService(Context.AUDIO_SERVICE);
        if (am != null) am.setStreamVolume(AudioManager.STREAM_MUSIC, currentVolumeStep, 0);
        completionFace = night ? 102 : 104;
        sendBroadcast(new Intent("com.gowild.action.face_gif").putExtra("status", 144));
        sendBroadcast(new Intent("com.gowild.action.face_gif").putExtra("status", completionFace));
        scheduleAudioProfile();
        Log.i(TAG, "Night mode=" + night + " step=" + currentVolumeStep);
    }

    private static class VolumeTask implements Runnable {
        private final java.lang.ref.WeakReference<PlayerService> serviceRef;
        private final int target;
        private final boolean up;
        private final long generation;

        VolumeTask(PlayerService service, int target, boolean up, long generation) {
            this.serviceRef = new java.lang.ref.WeakReference<PlayerService>(service);
            this.target = target;
            this.up = up;
            this.generation = generation;
        }

        @Override
        public void run() {
            PlayerService service = serviceRef.get();
            if (service == null || service.destroyed) return;
            boolean confirmed = service.acceptsInteraction(generation) && AudioProfile.apply(target);
            if (service != null) service.animHandler.post(new VolumeDone(service, target, up, generation, confirmed));
        }
    }

    private static class VolumeDone implements Runnable {
        private final java.lang.ref.WeakReference<PlayerService> serviceRef;
        private final int target;
        private final boolean up;
        private final long generation;
        private final boolean confirmed;

        VolumeDone(PlayerService service, int target, boolean up, long generation, boolean confirmed) {
            this.serviceRef = new java.lang.ref.WeakReference<PlayerService>(service);
            this.target = target;
            this.up = up;
            this.generation = generation;
            this.confirmed = confirmed;
        }

        @Override
        public void run() {
            PlayerService service = serviceRef.get();
            if (service == null || instance != service) return;
            service.volumePending = false;
            if (!service.acceptsInteraction(generation)) return;
            if (!confirmed) {
                Log.e(TAG, "Hardware volume update failed verification; no success prompt");
                return;
            }
            service.currentVolumeStep = target;
            service.volumeSerial++;
            if (!service.nightMode) service.daytimeVolumeStep = target;
            AudioManager am = (AudioManager)service.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
            if (!service.nightMode) {
                service.getSharedPreferences("player_settings", Context.MODE_PRIVATE).edit().putInt("volume_step", target).apply();
            }
            Log.i(TAG, "Hardware & Software Volume verified: step=" + target + " lineout=" + (target * 31 / 15) + " master=" + (target * 63 / 15));
            if (generation == interactionVersion.get()) {
                service.playUrl("file:///data/local/tmp/prompts/" + (up ? "vol_up.mp3" : "vol_down.mp3"), up ? "音量已调大啦！" : "音量已调小啦！");
            }
        }
    }

    private int adjustVolume(boolean up) {
        AudioManager am = (AudioManager)getSystemService(Context.AUDIO_SERVICE);
        if (am == null || volumePending) return -1;
        int current = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        int target = Math.max(3, Math.min(15, current + (up ? 3 : -3)));
        volumePending = true;
        hardwareExecutor.execute(new VolumeTask(this, target, up, interactionVersion.get()));
        return target * 100 / 15;
    }

    public void playUrl(String url, String title) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            animHandler.post(new MainCommand(this, true, url, title));
            return;
        }
        if (destroyed || instance != this) return;
        if (url == null || url.length() == 0) {
            Log.e(TAG, "STATE=error reason=empty-url");
            return;
        }
        stopPlayback(null);
        if (url.startsWith("tts://")) {
            String text = url.substring(6);
            speakOnMain(text);
            return;
        }
        currentUrl = url;
        mediaIsSpeech = (url.startsWith("http://192.168.124.200:8765/media/")
                || url.startsWith("file:///data/local/tmp/prompts/")
                || url.equals("file:///data/local/tmp/zaine.mp3"));
        isTTS = mediaIsSpeech;
        preparing = true;
        paused = false;
        if (!mediaIsSpeech) {
            conversationUntil = 0;
            completionFace = EmotionPolicy.preferredMusicFace(title);
            emitOnMain(new Intent("com.gowild.action.face_gif").putExtra("status", completionFace));
        }
        Log.i(TAG, "STATE=loading source=" + sourceKind(url) + " isTTS=" + isTTS);
        if (!isTTS) {
            try {
                Intent musicUi = new Intent(this, MusicActivity.class);
                musicUi.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                musicUi.putExtra("title", title);
                musicUi.putExtra("emotion", completionFace);
                startActivity(musicUi);
            } catch (Exception e) {
                Log.e(TAG, "Failed to launch MusicActivity: " + e.getMessage());
            }
        } else {
            sendBroadcast(new Intent(MusicActivity.ACTION_CLOSE_UI));
            MusicActivity.close();
        }
        try {
            player = new MediaPlayer();
            player.setAudioStreamType(AudioManager.STREAM_MUSIC);
            player.setDataSource(url);
            player.setOnPreparedListener(this);
            player.setOnCompletionListener(this);
            player.setOnErrorListener(this);
            prepareDeadline = new PrepareTimeout(this, player);
            animHandler.postDelayed(prepareDeadline, 10000L);
            player.prepareAsync();
        } catch (Exception exc) {
            Log.e(TAG, "STATE=error reason=" + exc.getClass().getSimpleName() + " " + exc.getMessage());
            release();
        }
    }

    private void clearPrepareDeadline() {
        if (prepareDeadline != null) animHandler.removeCallbacks(prepareDeadline);
        prepareDeadline = null;
    }
    private static final class PrepareTimeout implements Runnable {
        private final PlayerService owner;
        private final MediaPlayer player;
        PrepareTimeout(PlayerService owner, MediaPlayer player) { this.owner = owner; this.player = player; }
        @Override public void run() {
            if (!owner.destroyed && owner.player == player && owner.preparing)
                owner.onError(player, -1, 0);
        }
    }

    @Override
    public void onPrepared(MediaPlayer mp) {
        if (mp == null || mp != player || destroyed || !preparing) return;
        clearPrepareDeadline();
        try {
            // Prompt files are loudness-normalised on disk (hourly ones ~3 dB lower on
            // purpose), so every clip plays at unity and the codec stays the only volume stage.
            float gain = 1.0f;
            mp.setVolume(gain, gain);
            mp.start();
            preparing = false;
            isTTS = mediaIsSpeech;
            EarManager.setPlaying(true);
            scheduleAudioProfile();
            Log.i(TAG, "STATE=playing source=" + sourceKind(currentUrl) + " duration=" + mp.getDuration());
        } catch (RuntimeException e) { onError(mp, -1, 0); }
    }

    @Override
    public void onCompletion(MediaPlayer mp) {
        if (mp == null || mp != player || destroyed) return;
        Log.i(TAG, "STATE=completed source=" + sourceKind(currentUrl));
        release();
        if (deviceSteward != null) deviceSteward.onSpeechCompleted(true, System.currentTimeMillis());
        try {
            Intent face = new Intent("com.gowild.action.face_gif");
            face.putExtra("status", nightMode ? 102 : completionFace);
            sendBroadcast(face);
        } catch (Exception ignored) {}
    }

    @Override
    public boolean onError(MediaPlayer mp, int what, int extra) {
        if (mp == null || mp != player || destroyed) return true;
        Log.e(TAG, "STATE=error what=" + what + " extra=" + extra);
        release();
        if (deviceSteward != null) deviceSteward.onSpeechCompleted(false, System.currentTimeMillis());
        return true;
    }

    private void togglePause() {
        setPaused(!paused);
    }

    private void setPaused(boolean pause) {
        if (player == null) {
            if (pause) OfflineTts.pause(); else OfflineTts.resume();
            return;
        }
        if (preparing || pause == paused) return;
        try {
            if (pause) {
                player.pause();
                paused = true;
                finishSpeech();
                EarManager.setPlaying(false);
                Log.i(TAG, "STATE=paused");
            } else {
                player.start();
                paused = false;
                isTTS = mediaIsSpeech;
                EarManager.setPlaying(true);
                scheduleAudioProfile();
                Log.i(TAG, "STATE=playing resumed=true");
            }
        } catch (RuntimeException exc) {
            Log.e(TAG, "STATE=error reason=pause " + exc.getClass().getSimpleName());
            onError(player, -1, 0);
        }
    }

    public void stopPlayback(String reason) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            animHandler.post(new MainCommand(this, false, reason, null));
            return;
        }
        if (reason == null && isMediaBusy()) invalidateVoiceReplies();
        if (reason != null && !"barge_in".equals(reason) && !"switching".equals(reason)) invalidateVoiceReplies();
        sendBroadcast(new Intent(MusicActivity.ACTION_CLOSE_UI));
        MusicActivity.close();
        stopMusicAnimation();
        stoppingNativeSpeech = true;
        try { OfflineTts.stop(); }
        finally { stoppingNativeSpeech = false; nativeSpeechToken = 0; }
        if (player != null) {
            try {
                player.stop();
            } catch (IllegalStateException ignored) {
            }
            Log.i(TAG, "STATE=" + (reason == null ? "switching" : reason));
            release();
        }
        finishSpeech();
        EarManager.setPlaying(false);
        preparing = false;
        paused = false;
    }

    private void release() {
        clearPrepareDeadline();
        sendBroadcast(new Intent(MusicActivity.ACTION_CLOSE_UI));
        MusicActivity.close();
        stopMusicAnimation();
        finishSpeech();
        EarManager.setPlaying(false);
        MediaPlayer current = player;
        player = null; // Invalidate callbacks before touching the framework object.
        if (current != null) {
            try { current.reset(); } catch (RuntimeException ignored) { }
            try { current.release(); } catch (RuntimeException ignored) { }
        }
        currentUrl = "";
        preparing = false;
        paused = false;
        mediaIsSpeech = false;
    }

    private static String sourceKind(String url) {
        if (url == null) return "none";
        if (url.startsWith("file:")) return "local";
        if (url.startsWith("tts:")) return "tts";
        return "network";
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\n', ' ').replace('\r', ' ');
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        invalidateVoiceReplies();
        stewardHandler.removeCallbacksAndMessages(null);
        if (deviceSteward != null) deviceSteward.destroy();
        hardwareExecutor.shutdownNow();
        StandaloneBrain.resetForService(this);
        stopPlayback("destroyed");
        animHandler.removeCallbacksAndMessages(null);
        if (instance == this) instance = null;
        try {
            unregisterReceiver(touchReceiver);
        } catch (Exception ignored) {}
        if (earManager != null) {
            earManager.stop();
            earManager = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
