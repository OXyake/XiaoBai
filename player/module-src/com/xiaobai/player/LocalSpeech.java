package com.xiaobai.player;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.BroadcastReceiver;
import android.content.pm.ApplicationInfo;
import android.os.Handler;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.util.Log;
import java.lang.reflect.InvocationTargetException;
import dalvik.system.DexClassLoader;
import java.io.File;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/** Device-installed factory local engine renders a private WAV, never plays it. */
public final class LocalSpeech {
    public interface Callback { void ready(File wav, long token); void failed(long token); }
    private final Context context;
    private final Handler handler;
    private final File common;
    private final File voice;
    private Object synth;
    private Method render;
    private Method stop;
    private Class<?> listenerClass;
    private long active;
    private long jobSequence;
    private long callbackToken;
    private File output;
    private String pendingText;
    private Callback callback;
    private static final String TAG = "XiaobaiLocalSpeech";
    // JNI libraries belong to their defining loader. Keep one across retries and
    // service recreation; a changed factory package requires a process restart.
    private static DexClassLoader factoryLoader;
    private static String factoryIdentity;
    private String stage = "idle";
    private Runnable timeout;

    private static final class LocalContext extends ContextWrapper {
        private ConnectivityManager offline;
        LocalContext(Context context) { super(context); }
        @Override public Context getApplicationContext() { return this; }
        @Override public synchronized Object getSystemService(String name) {
            if (!Context.CONNECTIVITY_SERVICE.equals(name)) return super.getSystemService(name);
            if (offline == null) {
                try {
                    // API19 constructor. This is a local object, not the system
                    // service: no Binder, permission change, or global hook.
                    Class<?> service = Class.forName("android.net.IConnectivityManager");
                    Object disconnected = Proxy.newProxyInstance(service.getClassLoader(),
                            new Class<?>[]{service}, new OfflineNetwork());
                    offline = ConnectivityManager.class
                            .getConstructor(service).newInstance(disconnected);
                } catch (Exception | LinkageError e) {
                    throw new IllegalStateException("Offline connectivity adapter failed", e);
                }
            }
            return offline;
        }
        @Override public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter) { return null; }
        @Override public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter,
                String permission, Handler scheduler) { return null; }
        @Override public void unregisterReceiver(BroadcastReceiver receiver) { }
    }
    private static final class OfflineNetwork implements InvocationHandler {
        @Override public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("hashCode".equals(name)) return Integer.valueOf(System.identityHashCode(proxy));
            if ("equals".equals(name)) return Boolean.valueOf(args != null && args.length == 1 && proxy == args[0]);
            if ("toString".equals(name)) return "LocalSpeechOfflineNetwork";
            if ("getActiveNetworkInfo".equals(name) || "getNetworkInfo".equals(name)) return null;
            if ("getAllNetworkInfo".equals(name)) return new NetworkInfo[0];
            // Fail visibly on SDK drift; never pretend a mutating call succeeded.
            throw new UnsupportedOperationException("Offline connectivity query: " + name);
        }
    }
    private static synchronized DexClassLoader factoryLoader(Context context, ApplicationInfo app, File apk) throws Exception {
        String identity = apk.getAbsolutePath() + ":" + apk.length() + ":" + apk.lastModified()
                + ":" + app.nativeLibraryDir;
        if (factoryLoader != null) {
            if (!identity.equals(factoryIdentity)) throw new IllegalStateException("Factory package changed; restart audio process");
            return factoryLoader;
        }
        factoryLoader = new DexClassLoader(apk.getAbsolutePath(),
                context.getDir("speech-dex", Context.MODE_PRIVATE).getAbsolutePath(),
                app.nativeLibraryDir, context.getClassLoader());
        factoryIdentity = identity;
        return factoryLoader;
    }
    public LocalSpeech(Context context, Handler handler) {
        this(context, handler, new File("/data/local/tmp/tts/common.jet"),
                new File("/data/local/tmp/tts/xiaocaoNeutral.jet"));
    }
    // Package-private resource seam; the production entry point keeps fixed paths.
    LocalSpeech(Context context, Handler handler, File common, File voice) {
        Context app = context.getApplicationContext();
        this.context = new LocalContext(app == null ? context : app); this.handler = handler;
        this.common = common; this.voice = voice;
    }
    private String resource(File file) {
        return "fo|" + file.getAbsolutePath() + "|0|" + file.length();
    }
    private void initialize() throws Exception {
        if (synth != null) return;
        stage = "package";
        ApplicationInfo app = context.getPackageManager().getApplicationInfo("com.gowild.voiceserver.man", 0);
        stage = "resources";
        File apk = new File(app.sourceDir);
        if (!apk.isFile() || !apk.canRead() || !common.isFile() || !common.canRead() || common.length() == 0
                || !voice.isFile() || !voice.canRead() || voice.length() == 0)
            throw new IllegalStateException("Factory local speech data missing");
        stage = "loader";
        DexClassLoader loader = factoryLoader(context, app, apk);
        stage = "utility";
        Class<?> util = loader.loadClass("com.iflytek.cloud.SpeechUtility");
        Object utility = util.getMethod("createUtility", Context.class, String.class).invoke(null, context,
                "appid=561f610d,engine_mode=msc,force_login=true");
        if (utility == null) throw new IllegalStateException("Factory utility rejected");
        stage = "native";
        if (!Boolean.TRUE.equals(loader.loadClass("com.iflytek.msc.MSC").getMethod("isLoaded").invoke(null)))
            throw new IllegalStateException("Factory native library not loaded");
        stage = "synthesizer";
        Class<?> type = loader.loadClass("com.iflytek.cloud.SpeechSynthesizer");
        Class<?> listener = loader.loadClass("com.iflytek.cloud.SynthesizerListener");
        Method renderMethod = type.getMethod("synthesizeToUri", String.class, String.class, listener);
        Method stopMethod = type.getMethod("stopSpeaking");
        Object created = type.getMethod("createSynthesizer", Context.class,
                loader.loadClass("com.iflytek.cloud.InitListener")).invoke(null, context, null);
        if (created == null) throw new IllegalStateException("Factory local speech rejected");
        try {
            Method set = type.getMethod("setParameter", String.class, String.class);
            parameter(set, created, "engine_type", "local");
            parameter(set, created, "tts_res_path", resource(common) + ";" + resource(voice));
            parameter(set, created, "voice_name", "xiaocao");
            parameter(set, created, "emot", "neutral"); parameter(set, created, "speed", "55");
            parameter(set, created, "pitch", "50"); parameter(set, created, "volume", "65");
            parameter(set, created, "audio_format", "wav");
            parameter(set, created, "request_audio_focus", "false");
        } catch (Exception | LinkageError e) {
            try { type.getMethod("destroy").invoke(created); }
            catch (Exception | LinkageError cleanup) { diagnostic("destroy", cleanup); }
            throw e;
        }
        // Publish only a fully configured instance, never a partially initialized one.
        listenerClass = listener; render = renderMethod; stop = stopMethod; synth = created;
    }
    private void parameter(Method set, Object created, String key, String value) throws Exception {
        stage = "parameter:" + key;
        if (!Boolean.TRUE.equals(set.invoke(created, key, value)))
            throw new IllegalStateException("Factory parameter rejected");
    }
    private static void diagnostic(String stage, Throwable error) {
        // Unwrap reflection without logging utterances, vendor messages or file paths.
        Throwable cause = error;
        for (int i = 0; i < 8 && cause.getCause() != null; i++) {
            if (!(cause instanceof InvocationTargetException) && !(cause instanceof IllegalStateException)) break;
            cause = cause.getCause();
        }
        Log.e(TAG, "stage=" + stage + " error=" + cause.getClass().getSimpleName());
    }
    private void stopQuietly() {
        if (synth != null && stop != null) try { stop.invoke(synth); }
        catch (Exception | LinkageError e) { diagnostic("stop", e); }
    }
    /** Replays a previously rendered WAV for the same utterance; false means synthesize. */
    private boolean copyCached(String text, File target) {
        File cached = cacheEntry(text);
        if (cached == null || !cached.isFile()) return false;
        long size = cached.length();
        if (size <= 44 || size > 4000000L) { cached.delete(); return false; }
        java.io.FileInputStream in = null; java.io.FileOutputStream out = null;
        try {
            in = new java.io.FileInputStream(cached);
            out = new java.io.FileOutputStream(target);
            byte[] buffer = new byte[8192]; int read;
            while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
            out.flush();
            cached.setLastModified(System.currentTimeMillis());
            return true;
        } catch (Exception e) {
            Log.e(TAG, "stage=cache-replay error=" + e.getClass().getSimpleName());
            if (target.exists()) target.delete();
            return false;
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) { }
            if (out != null) try { out.close(); } catch (Exception ignored) { }
        }
    }
    /** Persists a successful render so the same text never pays synthesis latency twice. */
    private void storeCached(String text, File wav) {
        if (text == null || wav == null || !wav.isFile()) return;
        long size = wav.length();
        if (size <= 44 || size > 4000000L) return;
        File target = cacheEntry(text);
        if (target == null) return;
        java.io.FileInputStream in = null; java.io.FileOutputStream out = null;
        try {
            in = new java.io.FileInputStream(wav);
            out = new java.io.FileOutputStream(target);
            byte[] buffer = new byte[8192]; int read;
            while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
            out.flush();
            pruneCache(target);
        } catch (Exception e) {
            Log.e(TAG, "stage=cache-store error=" + e.getClass().getSimpleName());
            target.delete();
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) { }
            if (out != null) try { out.close(); } catch (Exception ignored) { }
        }
    }
    private File cacheEntry(String text) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-1");
            byte[] hash = digest.digest(("v1|" + text).getBytes("UTF-8"));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            File dir = new File(context.getCacheDir(), "speech-cache");
            if (!dir.isDirectory() && !dir.mkdirs()) return null;
            return new File(dir, hex + ".wav");
        } catch (Exception e) { return null; }
    }
    /** Bounds the cache: 48 entries, 12 MB, oldest touched first. */
    private void pruneCache(File recent) {
        File dir = recent.getParentFile();
        File[] files = dir == null ? null : dir.listFiles();
        if (files == null) return;
        long total = 0;
        for (File f : files) total += f.length();
        if (files.length <= 48 && total <= 12L * 1024L * 1024L) return;
        java.util.Arrays.sort(files, new java.util.Comparator<File>() {
            @Override public int compare(File a, File b) { return Long.valueOf(a.lastModified()).compareTo(Long.valueOf(b.lastModified())); }
        });
        long remaining = total;
        for (File f : files) {
            if (files.length <= 48 && remaining <= 12L * 1024L * 1024L) break;
            if (f.equals(recent)) continue;
            long size = f.length();
            if (f.delete()) remaining -= size;
        }
    }
    public synchronized void render(String text, long token, Callback callback) {
        cancel(); active = ++jobSequence; callbackToken = token; this.callback = callback;
        long job = active;
        try {
            stage = "text";
            if (text == null || text.trim().isEmpty() || text.length() > 512) throw new IllegalArgumentException("Speech length");
            pendingText = text; cacheReplay = false;
            stage = "output";
            output = new File(context.getCacheDir(), "core-speech-" + job + ".wav");
            if (output.exists() && !output.delete()) throw new IllegalStateException("Speech cache cleanup failed");
            // Repeated utterances (same-day weather, fixed replies) replay a rendered WAV instead of re-synthesizing.
            if (copyCached(text, output)) { cacheReplay = true; finish(job, true); return; }
            initialize();
            Object listener = Proxy.newProxyInstance(listenerClass.getClassLoader(),
                    new Class<?>[]{listenerClass}, new SpeechListener(this, job));
            stage = "render";
            Object rc = render.invoke(synth, text, output.getAbsolutePath(), listener);
            if (!(rc instanceof Number) || ((Number)rc).intValue() != 0) {
                Log.e(TAG, "stage=render code=" + (rc instanceof Number ? ((Number)rc).intValue() : -1));
                finish(job, false); return;
            }
            if (active == job) {
                timeout = new Deadline(this, job);
                handler.postDelayed(timeout, Math.min(45000L, Math.max(8000L, text.length() * 350L)));
            }
        } catch (Exception | LinkageError e) { diagnostic(stage, e); finish(job, false); }
    }
    public synchronized void cancel() {
        active = 0;
        if (timeout != null) handler.removeCallbacks(timeout);
        timeout = null; callback = null;
        stopQuietly();
        if (output != null && output.exists()) output.delete(); output = null;
    }
    private synchronized void finish(long token, boolean success) {
        if (token != active || callback == null) return;
        if (timeout != null) handler.removeCallbacks(timeout); timeout = null;
        Callback target = callback; callback = null; active = 0;
        File wav = output;
        if (success && wav != null && wav.isFile() && wav.length() > 44 && wav.length() <= 4000000) {
            if (!cacheReplay) normalize(wav);
            storeCached(pendingText, wav); target.ready(wav, callbackToken);
        }
        else {
            if (wav != null && wav.exists()) wav.delete();
            target.failed(callbackToken);
        }
    }
    /**
     * Replies and songs must share one volume scale. TTS output level depends on the engine and
     * the voice (measured anywhere from -6 to -19 LUFS), so a fixed trim cannot hold: measure the
     * rendered PCM and scale it to a fixed RMS instead, peak-limited below full scale. With music
     * sitting near -16 LUFS the same knob then means the same loudness for speech and songs.
     */
    private static final float TARGET_RMS = 0.15f;
    private static final float PEAK_CEIL = 0.89f;
    private boolean cacheReplay;
    private static void normalize(File wav) {
        java.io.RandomAccessFile raf = null;
        try {
            raf = new java.io.RandomAccessFile(wav, "rw");
            long length = raf.length();
            if (length <= 44 || length > 4000000L) return;
            byte[] head = new byte[(int) Math.min(512, length)];
            raf.readFully(head);
            int data = -1;
            for (int i = 0; i + 8 < head.length; i++) {
                if (head[i] == 'd' && head[i + 1] == 'a' && head[i + 2] == 't' && head[i + 3] == 'a') { data = i + 8; break; }
            }
            if (data < 0) data = 44;
            int bytes = (int) (length - data);
            byte[] pcm = new byte[bytes];
            raf.seek(data);
            int filled = 0;
            while (filled < bytes) {
                int read = raf.read(pcm, filled, bytes - filled);
                if (read <= 0) break;
                filled += read;
            }
            if (filled < 2) return;
            double sum = 0; int peak = 0; int count = filled / 2;
            for (int i = 0; i + 1 < filled; i += 2) {
                int sample = (short) ((pcm[i] & 0xff) | (pcm[i + 1] << 8));
                sum += (double) sample * sample;
                int abs = sample < 0 ? -sample : sample;
                if (abs > peak) peak = abs;
            }
            double rms = Math.sqrt(sum / Math.max(1, count));
            if (rms < 1.0 || peak == 0) return;
            double gain = TARGET_RMS * 32768.0 / rms;
            double peakGain = PEAK_CEIL * 32768.0 / peak;
            if (gain > peakGain) gain = peakGain;
            if (gain < 0.02) gain = 0.02; else if (gain > 8.0) gain = 8.0;
            for (int i = 0; i + 1 < filled; i += 2) {
                int sample = (short) ((pcm[i] & 0xff) | (pcm[i + 1] << 8));
                int scaled = (int) Math.round(sample * gain);
                if (scaled > 32767) scaled = 32767; else if (scaled < -32768) scaled = -32768;
                pcm[i] = (byte) scaled; pcm[i + 1] = (byte) (scaled >> 8);
            }
            raf.seek(data);
            raf.write(pcm, 0, filled);
            Log.i(TAG, "stage=loudness rms=" + Math.round(rms) + " peak=" + peak + " gain=" + Math.round(gain * 100) / 100.0);
        } catch (Exception e) { Log.w(TAG, "normalize skipped"); }
        finally { if (raf != null) try { raf.close(); } catch (Exception ignored) { } }
    }
    private static final class Deadline implements Runnable {
        private final LocalSpeech owner; private final long token;
        Deadline(LocalSpeech owner, long token) { this.owner = owner; this.token = token; }
        @Override public void run() {
            synchronized (owner) {
                if (owner.active != token) return;
                owner.stopQuietly();
                Log.e(TAG, "stage=timeout");
                owner.finish(token, false);
            }
        }
    }
    private static final class Completion implements Runnable {
        private final LocalSpeech owner; private final long token; private final boolean ok;
        Completion(LocalSpeech owner, long token, boolean ok) { this.owner = owner; this.token = token; this.ok = ok; }
        @Override public void run() { owner.finish(token, ok); }
    }
    private static final class SpeechListener implements InvocationHandler {
        private final LocalSpeech owner; private final long token;
        SpeechListener(LocalSpeech owner, long token) { this.owner = owner; this.token = token; }
        @Override public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("hashCode".equals(name)) return Integer.valueOf(System.identityHashCode(proxy));
            if ("equals".equals(name)) return Boolean.valueOf(args != null && args.length == 1 && proxy == args[0]);
            if ("toString".equals(name)) return "LocalSpeechListener";
            if ("onCompleted".equals(name)) {
                int code = 0;
                if (args != null && args.length > 0 && args[0] != null) {
                    code = -1;
                    try { code = ((Number)args[0].getClass().getMethod("getErrorCode").invoke(args[0])).intValue(); }
                    catch (Exception | LinkageError e) { diagnostic("completion", e); }
                }
                if (code != 0) Log.e(TAG, "stage=completion code=" + code);
                owner.handler.post(new Completion(owner, token, code == 0));
            }
            return null;
        }
    }
}
