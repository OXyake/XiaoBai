package com.xiaobai.core;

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
import com.xiaobai.module.InputGate;
import com.xiaobai.module.LocalProtocol;
import com.xiaobai.module.ModuleClient;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Local ASR and orchestration only; replaceable audio/hardware Binder modules. */
public final class CoreService extends Service implements CoreController.WeatherPort, MicCapture.EpochListener {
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
    private final AtomicBoolean decoding = new AtomicBoolean();
    // One in flight (including its main-thread completion), one latest waiting
    // segment. PCM ownership transfers at segment(); replaced buffers are wiped.
    private DecodeTask pendingDecode;
    private DecodeTask inFlightDecode;
    static final long MAX_WAIT_MS = 12000L, MAX_RESULT_MS = 20000L;
    private volatile long captureEpoch;
    private boolean vadDuck;
    private long vadDuckToken;
    private Runnable duckUpdate;
    private long decodeAccepted, pendingReplaced, decodeExpired, decodeStale, decodeCompleted;
    private final AsrDiagnostics asrDiagnostics = new AsrDiagnostics(SystemClock.elapsedRealtime());
    private final CoreState state = new CoreState();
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
    private WeatherClient weather;
    private JSONObject pendingWeather;
    private long weatherToken;
    private int connectionEpoch;
    private int reconnectAttempts;
    private Runnable reconnectTask;
    private volatile boolean destroyed;
    private volatile boolean ready;
    private volatile boolean enabled;
    private volatile boolean audioReady;
    private volatile boolean outputPending;
    private volatile boolean outputMedia;
    private volatile long outputToken;
    private long sceneToken;
    private int selectedFace = 102;
    private Runnable outputDeadline;
    private Observer observer;
    private String lastStatus = "准备离线资源和本地模块";

    @Override public void onCreate() {
        super.onCreate();
        router.setWeatherModuleEnabled(true);
        controller = new CoreController(router, state, this);
        mic = new MicCapture(this);
        enabled = getSharedPreferences("core", MODE_PRIVATE).getBoolean("enabled", false);
        PowerManager power = (PowerManager)getSystemService(POWER_SERVICE);
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "xiaobai:offline-core");
        startForeground(7, notification());
        connectModules();
        connectInput();
        worker.execute(new Initialize(this));
    }
    private void connectModules() {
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
    @Override public int onStartCommand(Intent intent, int flags, int id) { return START_STICKY; }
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
            mic.start(); status("本地监听中，唤醒词：公子小哥；播放由独立模块处理");
        } else {
            mic.stop(); controller.stop(SystemClock.elapsedRealtime());
            if (wakeLock.isHeld()) wakeLock.release();
            status("监听关闭，独立本地模块待使用");
        }
    }
    private void maybeListen() { if (enabled && ready && audioReady) setListening(true); }
    void text(String text) {
        if (!ready() || destroyed) { status("资源或播放器模块未就绪"); return; }
        controller.accept(text, controller.revision(), SystemClock.elapsedRealtime(), System.currentTimeMillis(), battery());
    }
    void physicalStop() { if (!destroyed && controller != null) controller.stop(SystemClock.elapsedRealtime()); }
    private void physicalInput(int kind) {
        if (destroyed || controller == null) return;
        if (kind == LocalProtocol.INPUT_STOP) { physicalStop(); return; }
        if (kind == LocalProtocol.INPUT_PRESS && controller.physicalBusy(SystemClock.elapsedRealtime())) {
            physicalStop(); return;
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
        return level >= 0 && scale > 0 ? Math.min(100, (int)(level * 100L / scale)) : -1;
    }
    private void status(String text) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post(new StatusTask(this, text)); return; }
        if (destroyed) return;
        lastStatus = text;
        if (observer != null) observer.status(text);
        Log.i(TAG, "STATE=" + text);
    }
    @Override public void show(int face, String text) {
        selectedFace = face;
        status(text);
        if (!outputPending && face == 102) sendScene(state.generation(), face);
    }
    private static Bundle request(int op, long token) {
        Bundle value = new Bundle(); value.putInt("op", op); value.putLong("generation", token); return value;
    }
    private void clearDeadline() {
        if (outputDeadline != null) main.removeCallbacks(outputDeadline);
        outputDeadline = null;
    }
    @Override public void cancelOutput() {
        invalidateCapture();
        if (weatherToken != 0) status("天气取消 generation=" + weatherToken);
        pendingWeather = null; weatherToken = 0;
        if (weather != null) weather.cancel();
        clearDeadline(); outputPending = false; outputMedia = false; outputToken = 0;
        if (!destroyed && audioReady) audio.send(request(LocalProtocol.STOP, state.generation()), null);
    }
    private synchronized void expectOutput(long token, boolean media, long timeout) {
        // Includes the first weather response, whose controller revision is unchanged.
        if (!media) invalidateCapture();
        clearDeadline();
        outputToken = token; outputPending = true; outputMedia = media;
        if (token > sceneToken) { timeline.select(token, LocalProtocol.face(selectedFace) ? selectedFace : 104, !media); sceneToken = token; }
        outputDeadline = new OutputTimeout(this, token); main.postDelayed(outputDeadline, timeout);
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
            status("天气查询 generation=" + token + " mode=" + (network ? "device_ip" : "city"));
            if (weather == null) weather = new WeatherClient(this, main, new WeatherEvents(this));
            if (weather.ready()) submitWeather();
            else weather.connect(); // Asynchronous bind; WeatherEvents sends the queued request.
        } catch (JSONException | IllegalArgumentException | ClassCastException e) {
            weatherFailure(token, "invalid_request", "请检查天气地点和日期；支持未来十六天内连续一到七天的预报。", 104);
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
                String speech = value.getString("speech").trim();
                String source = value.getString("source");
                boolean stale = value.getBoolean("stale");
                if (speech.isEmpty() || speech.length() > 4000
                        || !(source.equals("network") || source.equals("cache") || source.equals("stale_cache"))
                        || stale != source.equals("stale_cache")) throw new JSONException("invalid_speech_source");
                JSONArray days = value.getJSONArray("days");
                StringBuilder dates = new StringBuilder();
                for (int i = 0; i < days.length(); i++) {
                    if (i > 0) dates.append(',');
                    dates.append(days.getJSONObject(i).getString("date"));
                }
                int face = value.optInt("face", 104);
                if (!LocalProtocol.face(face)) face = 104;
                owner.pendingWeather = null; owner.weatherToken = 0;
                owner.status("天气结果 source=" + source + " dates=" + dates + " stale=" + stale
                        + " generation=" + token + " speech=" + speech);
                owner.controller.weatherResult(token, speech, face);
            } catch (JSONException e) { failed(token, "invalid_result"); }
        }
    }
    @Override public void play(String relative, boolean media, long token) {
        if (destroyed || !state.current(token)) return;
        ParcelFileDescriptor descriptor = null;
        try {
            File file = content.resolve(relative);
            if (!Decision.safeLocalFile(relative) || !file.isFile() || !audioReady)
                throw new IllegalStateException("Local audio module or asset missing");
            descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
            Bundle value = request(LocalProtocol.PLAY, token);
            value.putLong("bytes", file.length()); value.putBoolean("speech", !media);
            expectOutput(token, media, 10000L);
            if (!audio.send(value, descriptor)) failed(token);
        } catch (IOException | RuntimeException e) { failed(token); }
        finally { if (descriptor != null) try { descriptor.close(); } catch (IOException ignored) { } }
    }
    @Override public void synthesize(String text, long token) {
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
        if (!audioReady || !audio.send(request(LocalProtocol.RESUME, state.generation()), null)) failed(state.generation());
    }
    @Override public void volume(int delta, long revision) {
        invalidateCapture();
        if (hardware == null || !hardware.ready() || (hardware.capabilities() & LocalProtocol.CAP_VOLUME) == 0) {
            status("本地硬件音量接口未就绪，音量未变更"); return;
        }
        Bundle value = request(LocalProtocol.VOLUME, Math.max(1, state.generation())); value.putInt("delta", delta);
        if (!hardware.send(value, null)) status("硬件音量请求未接收");
    }
    private void sendScene(long token, int face) {
        if (destroyed || token < 1 || !LocalProtocol.face(face) || hardware == null || !hardware.ready()) return;
        Bundle value = request(LocalProtocol.SCENE, token); value.putInt("face", face); value.putString("motion_cue", "hold");
        hardware.send(value, null);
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
                    || samples.length == 0 || samples.length > PcmVad.MAX_SAMPLES) {
                java.util.Arrays.fill(samples, (short)0); decodeStale++; updateDuck(); return;
            }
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
    private synchronized void invalidateCapture() {
        captureEpoch++; clearPendingDecode(); vadDuck = false; updateDuck();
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
    private void decoded(Decoded result) {
        final long diagnosticArrival = SystemClock.elapsedRealtime();
        // Controller -> service is the only nested order. No service lock spans accept().
        synchronized (controller) {
            long revision = controller.revision();
            boolean deliver;
            synchronized (this) {
                deliver = !suppressMic() && result.task.epoch == captureEpoch
                        && result.task.revision == revision
                        && fresh(result.task.endedAt, SystemClock.elapsedRealtime(), MAX_RESULT_MS);
            }
            if (deliver) controller.accept(result.text, result.task.revision,
                    SystemClock.elapsedRealtime(), System.currentTimeMillis(), battery());
            long after = controller.revision();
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
        vadDuck = value; vadDuckToken = outputToken; updateDuck();
    }
    private boolean decodeDuck(DecodeTask task) {
        return task != null && task.epoch == captureEpoch && task.mediaToken == outputToken;
    }
    /** Coalesce notifications; read both reasons on main instead of replaying stale booleans. */
    private void updateDuck() {
        if (destroyed) return;
        if (duckUpdate != null) main.removeCallbacks(duckUpdate);
        duckUpdate = new DuckTask(this, captureEpoch, outputToken);
        if (!main.post(duckUpdate)) duckUpdate = null;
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
        synchronized (controller) { synchronized (this) { destroyLocked(); } }
    }
    private void destroyLocked() {
        if (destroyed) return;
        enabled = false; mic.stop();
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
        main.removeCallbacksAndMessages(null);
        if (wakeLock.isHeld()) wakeLock.release();
        worker.execute(new CloseTask(this)); worker.shutdown(); stopForeground(true); super.onDestroy();
    }
    private static final class AudioEvents implements ModuleClient.Listener {
        final CoreService owner; final int epoch;
        AudioEvents(CoreService owner, int epoch) { this.owner = owner; this.epoch = epoch; }
        @Override public void connected(int capabilities) {
            if (owner.destroyed || epoch != owner.connectionEpoch) return;
            owner.reconnectAttempts = 0;
            owner.audioReady = (capabilities & LocalProtocol.CAP_PLAY) != 0 && (capabilities & LocalProtocol.CAP_SPEAK) != 0;
            owner.status(owner.audioReady ? "本地播放器接口已连接；监听保持当前设置" : "播放器能力不完整"); owner.maybeListen();
        }
        @Override public void unavailable(String reason) {
            owner.main.post(new AudioLost(owner, reason, owner.outputToken, epoch));
        }
        @Override public void event(Bundle event) {
            long token = event.getLong("generation", 0);
            int kind = event.getInt("state", 0);
            if (owner.destroyed || epoch != owner.connectionEpoch || !owner.state.current(token) || token != owner.outputToken
                    || event.getInt("op") == LocalProtocol.STOP) return;
            InteractionTimeline.Scene scene = owner.timeline.onEvent(token, kind);
            if (kind == LocalProtocol.STARTED && scene != null) {
                if (!owner.controller.prepared(token, owner.outputMedia, SystemClock.elapsedRealtime())) return;
                owner.clearDeadline(); owner.outputPending = false;
                if (scene != null) owner.sendScene(token, scene.face);
                owner.status(owner.outputMedia ? "独立模块播放本地音乐／故事" : "独立模块播放本地回复");
            } else if (kind == LocalProtocol.COMPLETED && scene != null) {
                owner.clearDeadline(); owner.outputPending = false; owner.outputToken = 0;
                owner.controller.finished(token, true, SystemClock.elapsedRealtime()); owner.sendScene(token, owner.selectedFace);
            } else if (kind == LocalProtocol.FAILED || kind == LocalProtocol.REJECTED) owner.failed(token);
            else if (scene != null) owner.sendScene(token, scene.face);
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
        @Override public void connected(int capabilities) { Log.i(TAG, "HARDWARE_CONNECTED capabilities=" + capabilities + " motion=off"); }
        @Override public void unavailable(String reason) { Log.i(TAG, "HARDWARE_STATUS=" + reason); }
        @Override public void event(Bundle event) {
            if (event.getInt("op") == LocalProtocol.VOLUME)
                owner.status(event.getInt("state") == LocalProtocol.COMPLETED ? "软件音量已读回；硬件响度待现场确认" : "音量变更未确认");
        }
    }
    private static final class Initialize implements Runnable {
        final CoreService owner;
        Initialize(CoreService owner) { this.owner = owner; }
        @Override public void run() {
            boolean ok = false;
            try {
                owner.content = BundleContent.load(owner, owner.router);
                if (!owner.destroyed) owner.asr = new NativeAsr(new File(owner.getFilesDir(), "content/models").getAbsolutePath());
                ok = owner.asr != null;
            } catch (Exception | LinkageError e) { Log.e(TAG, "Local init failed: " + e.getClass().getSimpleName()); }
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
        }
    }
    private static final class DecodeTask implements Runnable {
        final CoreService owner; final short[] samples;
        final long revision, epoch, endedAt, mediaToken;
        Runnable expiry;
        DecodeTask(CoreService owner, short[] samples, long revision) {
            this(owner, samples, revision, owner.captureEpoch, SystemClock.elapsedRealtime(), owner.outputToken);
        }
        DecodeTask(CoreService owner, short[] samples, long revision, long epoch, long endedAt, long mediaToken) {
            this.owner = owner; this.samples = samples; this.revision = revision;
            this.epoch = epoch; this.endedAt = endedAt; this.mediaToken = mediaToken;
        }
        @Override public void run() {
            String text = ""; long began = SystemClock.elapsedRealtime();
            long decodeMs = -1, cpuMs = -1;
            int outcome = AsrDiagnostics.SKIPPED;
            try {
                long currentRevision = owner.controller.revision();
                boolean valid;
                synchronized (owner) {
                    valid = !owner.suppressMic() && owner.asr != null && epoch == owner.captureEpoch
                            && revision == currentRevision && fresh(endedAt, SystemClock.elapsedRealtime(), MAX_WAIT_MS);
                    if (!valid) owner.decodeStale++;
                }
                if (valid) {
                    outcome = AsrDiagnostics.CALLED;
                    long cpuBegan = diagnosticCpuTime();
                    long decodeBegan = SystemClock.elapsedRealtime();
                    try { text = owner.asr.decode(samples, samples.length); }
                    finally {
                        decodeMs = AsrDiagnostics.duration(decodeBegan, SystemClock.elapsedRealtime());
                        cpuMs = AsrDiagnostics.duration(cpuBegan, diagnosticCpuTime());
                    }
                }
            }
            catch (RuntimeException | LinkageError e) {
                outcome = AsrDiagnostics.ERROR; Log.e(TAG, "Local decode error");
            }
            finally { java.util.Arrays.fill(samples, (short)0); }
            long finished = SystemClock.elapsedRealtime();
            owner.asrDiagnostics.worker(samples.length, AsrDiagnostics.duration(endedAt, began),
                    decodeMs, cpuMs, AsrDiagnostics.duration(began, finished), outcome);
            owner.postDecoded(new Decoded(owner, this, text == null ? "" : text, finished - began));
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
                    boolean duck = (owner.vadDuck && owner.vadDuckToken == token)
                            || owner.decodeDuck(owner.inFlightDecode) || owner.decodeDuck(owner.pendingDecode);
                    Bundle value = request(LocalProtocol.DUCK, token); value.putBoolean("duck", duck); owner.audio.send(value, null);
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
