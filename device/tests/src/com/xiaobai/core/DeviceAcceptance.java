package com.xiaobai.core;

import android.app.Instrumentation;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Map;
import java.util.HashMap;
import java.util.Set;
import android.os.Bundle;
import android.os.IBinder;
import android.os.SystemClock;
import java.util.concurrent.CountDownLatch;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** ADB instrumentation: real app service, Binder player and speaker, no mocks. */
public final class DeviceAcceptance extends Instrumentation implements ServiceConnection, CoreService.Observer {
    private volatile CoreService service;
    private Bundle arguments;
    private final CountDownLatch bound = new CountDownLatch(1);
    private volatile String last = "";
    private final StringBuilder events = new StringBuilder();
    private boolean boundRequested;
    private boolean initialListening;
    private final List<String> currentEvents = new ArrayList<String>();
    private int assertions;
    private short[] pcm;
    private boolean fileInput, fileVad, closing;
    private int waitMs = 10000;
    private Boolean restoreListening;
    private CoreService observedService;
    private volatile Throwable connectionFailure;
    private MicCapture isolatedMic;
    private Thread captureThread;
    private SharedPreferences weatherPrefs;
    private Map<String, Object> weatherBefore;
    private final List<String> cleanupErrors = new ArrayList<String>();
    private static final String[] WEATHER_KEYS = {
        "weather_city", "weather_timezone", "weather_latitude", "weather_longitude"
    };
    @Override public void status(String text) {
        last = text;
        synchronized (events) { events.append(SystemClock.elapsedRealtime()).append('|').append(text).append('\n'); currentEvents.add(text); }
        Bundle status = new Bundle(); status.putString("event", text); sendStatus(1, status);
    }
    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        if (closing) return;
        try {
            CoreService connected = ((CoreService.LocalBinder)binder).service();
            if (observedService != null) throw new IllegalStateException("service reconnected during acceptance");
            initialListening = connected.listening();
            observedService = connected;
            service = connected;
            connected.observe(this);
        } catch (Throwable failure) { connectionFailure = failure; }
        finally { bound.countDown(); }
    }
    @Override public void onServiceDisconnected(ComponentName name) {
        service = null;
        connectionFailure = new IllegalStateException("service disconnected during acceptance");
    }
    @Override public void onCreate(Bundle args) { super.onCreate(args); arguments = args; start(); }
    @Override public void onStart() {
        Bundle result = new Bundle(); int code = 0;
        try {
            validateArguments();
            // Reject malformed files before service or preference side effects.
            if (fileInput) pcm = loadPcm(arguments.getString("pcm"));
            runMain(0, null);
            if (!bound.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("bind timeout");
            checkConnection();
            long until = SystemClock.elapsedRealtime() + 90000;
            while (!requireService().ready() && SystemClock.elapsedRealtime() < until) SystemClock.sleep(200);
            if (!requireService().ready()) throw new IllegalStateException("resources not ready: " + last);
            if (fileInput) {
                runMain(3, null);
                // Never join a capture worker on the main thread.
                if (captureThread != null) {
                    captureThread.join(3000);
                    if (captureThread.isAlive()) throw new IllegalStateException("microphone drain timeout");
                }
                runMain(5, null);
                until = SystemClock.elapsedRealtime() + 5000;
                while (requireService().suppressMic() && SystemClock.elapsedRealtime() < until) SystemClock.sleep(20);
                synchronized (events) { currentEvents.clear(); }
                if (fileVad) pcm = throughVad(pcm);
                runMain(4, null);
                waitForInput(waitMs);
            } else if (arguments != null && arguments.containsKey("command")) {
                submit(arguments.getString("command"), waitMs);
                if ("true".equals(arguments.getString("media_controls"))) {
                    if (arguments.containsKey("expect")) expect(arguments.getString("expect"));
                    submit("暂停", 4000); expect("好，先暂停");
                    submit("继续播放", 5000); expect("好，继续播放");
                    submit("停止", 2500); expect("已停止");
                }
            } else {
                submit("公子小哥呀，公子小哥啊", 4000); expect("在呢！"); expect("独立模块播放本地回复");
                submit("公子小哥播放小星星", 4000); expect("小星星"); expect("独立模块播放本地音乐／故事");
                submit("暂停", 1200); expect("好，先暂停");
                submit("继续播放", 2000); expect("好，继续播放");
                submit("下一首", 3500); expect("两只老虎"); expect("独立模块播放本地音乐／故事");
                submit("上一首", 3500); expect("小星星"); expect("独立模块播放本地音乐／故事");
                submit("停止", 1500); expect("已停止");
                submit("公子小哥讲个小红帽的故事吧", 5000); expect("小红帽"); expect("独立模块播放本地音乐／故事");
                submit("暂停故事", 1200); expect("好，先暂停");
                submit("继续讲故事", 2000); expect("好，继续播放");
                submit("下一首", 2500); expect("小马过河");
                submit("上一首", 2500); expect("小红帽");
                submit("停止", 1500); expect("已停止");
                submit("故事的主角叫公子小哥", 1000); expectSilent();
            }
            if (arguments != null && arguments.containsKey("expect")
                    && !"true".equals(arguments.getString("media_controls"))) expect(arguments.getString("expect"));
            if (arguments != null && arguments.containsKey("expect2")) expect(arguments.getString("expect2"));
            checkConnection();
        } catch (Throwable failure) {
            result.putString("failure", failure.toString()); code = 1;
        } finally {
            try { runMain(2, null); }
            catch (Throwable failure) { cleanupError("main cleanup", failure); }
            finally { if (pcm != null) { Arrays.fill(pcm, (short)0); pcm = null; } }
            if (!cleanupErrors.isEmpty()) {
                String failures = cleanupErrors.toString();
                result.putString("cleanup_failure", failures);
                if (!result.containsKey("failure")) result.putString("failure", failures);
                code = 1;
            }
        }
        if (code == 0) result.putString("execution", "finished");
        result.putInt("assertions", assertions);
        result.putString("scope", fileInput
            ? (fileVad
                ? "real-device synthetic-file VAD-to-ASR-to-action; microphone isolated; human listening separate"
                : "real-device synthetic-file ASR-to-action; microphone isolated; human listening separate")
            : "real-device text-to-action; microphone and human listening separate");
        synchronized (events) { result.putString("events", events.toString()); }
        finish(code, result);
    }
    private short[] throughVad(short[] input) {
        PcmVad vad = new PcmVad(); short[] segment = null;
        short[] frame = new short[512]; int segments = 0;
        boolean returned = false;
        try {
            // Quiet lead/trail only: never join split utterances into a pass.
            for (int off = -8192; off < input.length + 16384; off += frame.length) {
                Arrays.fill(frame, (short)0);
                for (int i = 0; i < frame.length; i++) {
                    int at = off + i; if (at >= 0 && at < input.length) frame[i] = input[at];
                }
                short[] value = vad.accept(frame, frame.length, false);
                if (value != null) {
                    segments++;
                    if (segment != null) Arrays.fill(segment, (short)0);
                    segment = value;
                }
            }
            if (segments != 1) throw new IllegalStateException("Expected one VAD segment, observed=" + segments);
            status("FILE_VAD segments=" + segments + " samples=" + segment.length);
            assertions++; returned = true; return segment;
        } finally {
            Arrays.fill(input, (short)0); Arrays.fill(frame, (short)0);
            if (!returned && segment != null) Arrays.fill(segment, (short)0);
            vad.reset();
        }
    }
    private static short[] loadPcm(String path) throws Exception {
        if (path == null || path.trim().isEmpty()) throw new IllegalArgumentException("PCM fixture path");
        java.io.File f = new java.io.File(path);
        long length = f.length();
        if (!f.isFile() || length < 44 || length > 256044) throw new IllegalArgumentException("PCM fixture size");
        byte[] bytes = new byte[(int)length];
        try {
            try (java.io.DataInputStream in = new java.io.DataInputStream(new java.io.FileInputStream(f))) {
                in.readFully(bytes);
                if (in.read() != -1) throw new IllegalArgumentException("PCM fixture changed size");
            }
            return parseWav(bytes);
        } finally { Arrays.fill(bytes, (byte)0); }
    }
    private static short[] parseWav(byte[] bytes) {
        if (bytes.length < 44 || !tag(bytes, 0, "RIFF") || !tag(bytes, 8, "WAVE")
                || u32(bytes, 4) != bytes.length - 8L) throw new IllegalArgumentException("WAV RIFF/WAVE size");
        boolean format = false; int dataAt = -1, dataSize = 0, pos = 12;
        while (pos < bytes.length) {
            if (bytes.length - pos < 8) throw new IllegalArgumentException("WAV truncated chunk header");
            long size = u32(bytes, pos + 4);
            long end = pos + 8L + size, next = end + (size & 1);
            if (next > bytes.length) throw new IllegalArgumentException("WAV truncated chunk/padding");
            int at = pos + 8;
            if (tag(bytes, pos, "fmt ")) {
                if (format || dataAt >= 0 || (size != 16 && size != 18)) throw new IllegalArgumentException("WAV fmt chunk");
                if (u16(bytes, at) != 1 || u16(bytes, at + 2) != 1 || u32(bytes, at + 4) != 16000
                        || u32(bytes, at + 8) != 32000 || u16(bytes, at + 12) != 2 || u16(bytes, at + 14) != 16
                        || (size == 18 && u16(bytes, at + 16) != 0))
                    throw new IllegalArgumentException("WAV requires PCM16 mono 16000Hz");
                format = true;
            } else if (tag(bytes, pos, "data")) {
                if (!format || dataAt >= 0 || size == 0 || (size & 1) != 0 || size / 2 > PcmVad.MAX_SAMPLES)
                    throw new IllegalArgumentException("WAV PCM data bounds/order");
                dataAt = at; dataSize = (int)size;
            }
            pos = (int)next;
        }
        if (!format || dataAt < 0) throw new IllegalArgumentException("Missing WAV fmt/data");
        short[] samples = new short[dataSize / 2];
        for (int i = 0; i < samples.length; i++) samples[i] = (short)u16(bytes, dataAt + i * 2);
        return samples;
    }
    private static boolean tag(byte[] bytes, int at, String tag) {
        for (int i = 0; i < 4; i++) if (bytes[at + i] != tag.charAt(i)) return false;
        return true;
    }
    private static int u16(byte[] bytes, int at) { return (bytes[at] & 255) | ((bytes[at + 1] & 255) << 8); }
    private static long u32(byte[] bytes, int at) {
        return (u16(bytes, at) | ((long)u16(bytes, at + 2) << 16));
    }
    private void expect(String fragment) {
        synchronized (events) {
            for (String event : currentEvents) if (event.contains(fragment)) { assertions++; return; }
            throw new IllegalStateException("Missing event: " + fragment + "; observed=" + currentEvents);
        }
    }
    private void expectSilent() {
        synchronized (events) {
            for (String event : currentEvents) if (event.contains("在呢") || event.contains("独立模块播放"))
                throw new IllegalStateException("Narrative caused output: " + event);
            assertions++;
        }
    }
    private void validateArguments() {
        if (arguments == null) return;
        fileInput = arguments.containsKey("pcm");
        String[] strings = {"pcm", "command", "expect", "expect2", "weather_city"};
        for (String key : strings) if (arguments.containsKey(key)) {
            Object value = arguments.get(key);
            if (!(value instanceof String) || ((String)value).trim().isEmpty())
                throw new IllegalArgumentException("Invalid argument: " + key);
        }
        for (String key : new String[]{"listen", "vad", "media_controls"}) if (arguments.containsKey(key)) {
            Object value = arguments.get(key);
            if (!"true".equals(value) && !"false".equals(value)) throw new IllegalArgumentException("Invalid boolean: " + key);
        }
        if (arguments.containsKey("media_controls") && (fileInput || !arguments.containsKey("command")
                || !arguments.containsKey("expect") || arguments.containsKey("expect2")))
            throw new IllegalArgumentException("media_controls requires command and start expect only");
        if (arguments.containsKey("listen")) restoreListening = Boolean.valueOf(arguments.getString("listen"));
        fileVad = "true".equals(arguments.getString("vad"));
        if (arguments.containsKey("vad") && !fileInput) throw new IllegalArgumentException("vad requires pcm");
        if (arguments.containsKey("wait_ms")) {
            Object value = arguments.get("wait_ms");
            if (!(value instanceof String)) throw new IllegalArgumentException("Invalid wait_ms");
            waitMs = Math.max(1000, Math.min(Integer.parseInt((String)value), 60000));
        }
        if (!fileInput && !arguments.containsKey("command")
                && (arguments.containsKey("expect") || arguments.containsKey("expect2")))
            throw new IllegalArgumentException("expect requires command or pcm");
    }
    private void checkConnection() {
        if (connectionFailure != null) throw new IllegalStateException("service connection failed", connectionFailure);
    }
    private CoreService requireService() {
        checkConnection(); CoreService current = service;
        if (current == null) throw new IllegalStateException("service unavailable");
        return current;
    }
    private void waitForInput(long wait) {
        long until = SystemClock.elapsedRealtime() + wait;
        do { requireService(); SystemClock.sleep(Math.min(100, Math.max(1, until - SystemClock.elapsedRealtime()))); }
        while (SystemClock.elapsedRealtime() < until);
        requireService();
    }
    private void submit(String command, long wait) {
        synchronized (events) { currentEvents.clear(); }
        Bundle status = new Bundle(); status.putString("command", command); sendStatus(2, status);
        runMain(1, command); waitForInput(wait);
    }
    private void runMain(int operation, String command) {
        MainTask task = new MainTask(this, operation, command);
        runOnMainSync(task);
        // Android's runOnMainSync does not marshal runnable exceptions to the caller.
        if (task.failure != null) throw new IllegalStateException("main operation " + operation + ": " + task.failure, task.failure);
    }
    private static Field field(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name); field.setAccessible(true); return field;
    }
    private void prepareFileInput() throws Exception {
        CoreService current = requireService();
        isolatedMic = (MicCapture)field(CoreService.class, "mic").get(current);
        if (isolatedMic == null) throw new IllegalStateException("missing microphone capture");
        current.setListening(false); // Stop capture and invalidate pre-test PCM via normal epoch path.
        synchronized (isolatedMic) {
            captureThread = (Thread)field(MicCapture.class, "thread").get(isolatedMic);
        }
    }
    private void enableFileInput() throws Exception {
        CoreService current = requireService();
        // Instrumentation-only adapter for the frozen core. A parked capture has
        // no recorder/worker; a sentinel prevents launch even across start/stop.
        // Never change enabled, epoch, suppressMic or the segment admission gates.
        MicCapture parked = new MicCapture(current);
        field(MicCapture.class, "thread").set(parked, new Thread("AcceptanceParkedMicrophone"));
        field(CoreService.class, "mic").set(current, parked);
        current.setListening(true);
        if (!current.listening()) throw new IllegalStateException("file listening gate not enabled");
    }
    private void injectFile() {
        CoreService current = requireService();
        if (!current.ready() || !current.listening() || current.suppressMic())
            throw new IllegalStateException("file input blocked by production gate");
        // Ownership transfers to CoreService; it wipes accepted/rejected buffers.
        // Clear our reference only after a successful handoff.
        current.segment(pcm, current.captureEpoch(), SystemClock.elapsedRealtime());
        pcm = null;
    }
    private void overrideWeather(Context context) {
        if (arguments == null || !arguments.containsKey("weather_city")) return;
        weatherPrefs = context.getSharedPreferences("core", Context.MODE_PRIVATE);
        Map<String, ?> all = weatherPrefs.getAll();
        weatherBefore = new HashMap<String, Object>();
        for (String key : WEATHER_KEYS) if (all.containsKey(key)) weatherBefore.put(key, all.get(key));
        SharedPreferences.Editor edit = weatherPrefs.edit();
        edit.putString("weather_city", arguments.getString("weather_city"))
            .putString("weather_timezone", "Asia/Shanghai").remove("weather_latitude").remove("weather_longitude");
        if (!edit.commit()) throw new IllegalStateException("weather override commit failed");
    }
    @SuppressWarnings("unchecked")
    private void restoreWeather() {
        if (weatherBefore == null) return;
        SharedPreferences.Editor edit = weatherPrefs.edit();
        for (String key : WEATHER_KEYS) {
            Object value = weatherBefore.get(key);
            if (!weatherBefore.containsKey(key)) edit.remove(key);
            else if (value == null || value instanceof String) edit.putString(key, (String)value);
            else if (value instanceof Boolean) edit.putBoolean(key, (Boolean)value);
            else if (value instanceof Integer) edit.putInt(key, (Integer)value);
            else if (value instanceof Long) edit.putLong(key, (Long)value);
            else if (value instanceof Float) edit.putFloat(key, (Float)value);
            else if (value instanceof Set) edit.putStringSet(key, (Set<String>)value);
            else throw new IllegalStateException("weather preference type: " + key);
        }
        if (!edit.commit()) throw new IllegalStateException("weather restore commit failed");
        Map<String, ?> all = weatherPrefs.getAll();
        for (String key : WEATHER_KEYS) {
            Object expected = weatherBefore.get(key), actual = all.get(key);
            if (all.containsKey(key) != weatherBefore.containsKey(key)
                    || (expected == null ? actual != null : !expected.equals(actual)))
                throw new IllegalStateException("weather restore not confirmed: " + key);
        }
        weatherBefore = null;
    }
    private void cleanupError(String step, Throwable failure) { cleanupErrors.add(step + ": " + failure); }
    private void cleanup() {
        closing = true;
        CoreService current = observedService; // Retain the observer owner even after disconnect.
        if (current != null) {
            try { current.physicalStop(); } catch (Throwable failure) { cleanupError("stop", failure); }
            if (isolatedMic != null) {
                try {
                    MicCapture parked = (MicCapture)field(CoreService.class, "mic").get(current);
                    if (parked != isolatedMic) parked.stop();
                } catch (Throwable failure) { cleanupError("parked microphone stop", failure); }
                try { field(CoreService.class, "mic").set(current, isolatedMic); }
                catch (Throwable failure) { cleanupError("microphone restore", failure); }
            }
            try {
                boolean restore = restoreListening != null ? restoreListening.booleanValue() : initialListening;
                current.setListening(restore);
                if (current.listening() != restore) throw new IllegalStateException("Listening setting restore not confirmed");
            } catch (Throwable failure) { cleanupError("listening restore", failure); }
        }
        try { restoreWeather(); } catch (Throwable failure) { cleanupError("weather restore", failure); }
        if (current != null) try { current.clearObserver(this); }
        catch (Throwable failure) { cleanupError("observer release", failure); }
        if (boundRequested) try { getTargetContext().unbindService(this); boundRequested = false; }
        catch (Throwable failure) { cleanupError("unbind", failure); }
        service = null; observedService = null; isolatedMic = null; captureThread = null;
    }
    private static final class MainTask implements Runnable {
        final DeviceAcceptance owner; final int operation; final String command;
        Throwable failure;
        MainTask(DeviceAcceptance owner, int operation, String command) { this.owner=owner; this.operation=operation; this.command=command; }
        @Override public void run() {
            try { execute(); } catch (Throwable error) { failure = error; }
        }
        private void execute() throws Exception {
            if (operation == 0) {
                Context context = owner.getTargetContext();
                owner.overrideWeather(context);
                Intent intent = new Intent(context, CoreService.class);
                context.startService(intent);
                owner.boundRequested = context.bindService(intent, owner, Context.BIND_AUTO_CREATE);
                if (!owner.boundRequested) throw new IllegalStateException("bindService returned false");
            } else if (operation == 1) owner.requireService().text(command);
            else if (operation == 2) owner.cleanup();
            else if (operation == 3) owner.prepareFileInput();
            else if (operation == 4) owner.injectFile();
            else if (operation == 5) owner.enableFileInput();
            else throw new IllegalArgumentException("main operation " + operation);
        }
    }
}
