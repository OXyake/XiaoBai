package com.xiaobai.core;

import android.content.Context;
import android.os.Process;
import android.util.Log;

import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.KeywordSpotter;
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig;
import com.k2fsa.sherpa.onnx.OnlineModelConfig;
import com.k2fsa.sherpa.onnx.OnlineNeMoCtcModelConfig;
import com.k2fsa.sherpa.onnx.OnlineParaformerModelConfig;
import com.k2fsa.sherpa.onnx.OnlineStream;
import com.k2fsa.sherpa.onnx.OnlineToneCtcModelConfig;
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig;
import com.k2fsa.sherpa.onnx.OnlineZipformer2CtcModelConfig;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Offline wake-word detector. Runs sherpa-onnx keyword spotting on the mic stream
 * the capture thread already produces, so no second recorder competes for the mic.
 * Model loading takes seconds on this hardware, so everything happens on one
 * background thread and frames simply accumulate then drop until it is ready.
 */
public final class KwsDetector implements Runnable {
    public interface Listener { void onKeyword(String keyword); }

    private static final String TAG = "XiaobaiCore";
    private static final String[] ASSETS = {
        "kws/encoder.int8.onnx", "kws/decoder.int8.onnx", "kws/joiner.int8.onnx",
        "kws/tokens.txt", "kws/keywords.txt"
    };
    private static final int QUEUE_FRAMES = 96;
    private static final long COOLDOWN_MS = 2000L;

    private final Context context;
    private final Listener listener;
    private final ArrayBlockingQueue<short[]> queue = new ArrayBlockingQueue<short[]>(QUEUE_FRAMES);
    private volatile boolean running;
    private volatile boolean ready;
    /** The one long-lived worker that owns the native recognizer. */
    private Thread worker;
    private long dropped;

    public KwsDetector(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        ready = false;
        queue.clear();
        // One long-lived worker owns the native recognizer for the life of the service.
        // The old code built and released a spotter per start()/stop() cycle, but
        // release() can block in native code on this device, so every toggle left a
        // CoreKws thread holding its own spotter. Those stale spotters split the mic
        // frames and the wake word stopped firing entirely. Never tear the engine down
        // on stop(): just pause decoding below.
        if (worker == null) {
            worker = new Thread(this, "CoreKws");
            worker.setDaemon(true);
            worker.start();
        }
    }

    public synchronized void stop() {
        running = false;
        ready = false;
        queue.clear();
    }

    public boolean ready() { return ready; }

    /**
     * Root-only self-test: decode a 16 kHz mono PCM16 WAV through a private spotter and
     * report whether the wake word fires. Runs without the speaker or a human present,
     * so the wake model and the DC-removal path can be verified on demand.
     */
    public synchronized String probe(String path) {
        File file = new File(path);
        if (!file.isFile()) return "KWSPROBE missing " + path;
        KeywordSpotter spotter = null;
        OnlineStream stream = null;
        try {
            File dir = ensureAssets();
            if (dir == null) return "KWSPROBE asset_fail";
            short[] pcm = readWav16(file);
            if (pcm == null || pcm.length == 0) return "KWSPROBE bad_wav";
            long started = System.currentTimeMillis();
            spotter = new KeywordSpotter(config(dir));
            stream = spotter.createStream();
            long loadMs = System.currentTimeMillis() - started;
            int hits = 0;
            String last = "";
            final int frame = 512;
            for (int offset = 0; offset < pcm.length; offset += frame) {
                int n = Math.min(frame, pcm.length - offset);
                // Same per-frame DC removal the live path applies; this mic carries ~-2300.
                long total = 0;
                for (int i = 0; i < n; i++) total += pcm[offset + i];
                int dc = (int)(total / n);
                float[] samples = new float[n];
                for (int i = 0; i < n; i++) samples[i] = (pcm[offset + i] - dc) / 32768.0f;
                stream.acceptWaveform(samples, 16000);
                while (spotter.isReady(stream)) {
                    spotter.decode(stream);
                    String keyword = spotter.result(stream);
                    if (keyword != null && keyword.length() > 0) { hits++; last = keyword; }
                }
            }
            return "KWSPROBE path=" + path + " samples=" + pcm.length + " load_ms=" + loadMs
                    + " hits=" + hits + " last=" + last;
        } catch (RuntimeException | UnsatisfiedLinkError e) {
            return "KWSPROBE fail " + e;
        } finally {
            if (stream != null) try { stream.release(); } catch (RuntimeException ignored) { }
            if (spotter != null) try { spotter.release(); } catch (RuntimeException ignored) { }
        }
    }

    static short[] readWav16(File file) {
        try {
            byte[] all = new byte[(int) file.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(file);
            try {
                int read = 0;
                while (read < all.length) {
                    int n = in.read(all, read, all.length - read);
                    if (n <= 0) break;
                    read += n;
                }
            } finally { in.close(); }
            // Find the "data" chunk instead of assuming a 44-byte header.
            int at = -1;
            for (int i = 12; i + 8 <= all.length; i++) {
                if (all[i] == 'd' && all[i+1] == 'a' && all[i+2] == 't' && all[i+3] == 'a') { at = i + 8; break; }
            }
            if (at < 0) return null;
            int count = (all.length - at) / 2;
            short[] out = new short[count];
            for (int i = 0; i < count; i++) {
                int lo = all[at + i * 2] & 0xFF, hi = all[at + i * 2 + 1];
                out[i] = (short)((hi << 8) | lo);
            }
            return out;
        } catch (Exception e) { return null; }
    }

    /** Called from the capture thread; never blocks and never touches the engine. */
    public void feed(short[] buffer, int count) {
        if (!running || count <= 0) return;
        short[] copy = new short[count];
        System.arraycopy(buffer, 0, copy, 0, count);
        if (!queue.offer(copy)) {
            queue.poll();
            if (!queue.offer(copy)) { dropped++; }
        }
    }

    @Override public void run() {
        // The wake model runs continuously on one emulated CPU core, side by side with
        // VAD/ASR on the same 4-core SoC. Drop the worker (and the native onnxruntime
        // threads it spawns, which inherit its nice value) to background priority so
        // decoding yields to speech/UI when the device is busy; no model or threshold
        // change, so the wake vocabulary and hit rate stay identical.
        try { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); }
        catch (RuntimeException ignored) { }
        Log.i(TAG, "KWS_PRIORITY nice=" + Process.getThreadPriority(Process.myTid()));
        KeywordSpotter spotter = null;
        OnlineStream stream = null;
        try {
            File dir = ensureAssets();
            if (dir == null) { Log.e(TAG, "KWS_ASSET_FAIL"); return; }
            long started = System.currentTimeMillis();
            spotter = new KeywordSpotter(config(dir));
            stream = spotter.createStream();
            Log.i(TAG, "KWS_READY load_ms=" + (System.currentTimeMillis() - started));
            long lastHit = 0L;
            // Stay alive for the whole service lifetime. stop() only pauses decoding;
            // the spotter is never released here, so a start/stop cycle cannot strand a
            // half-released native recognizer like it used to.
            while (true) {
                if (!running) {
                    ready = false;
                    try { Thread.sleep(100L); } catch (InterruptedException e) { return; }
                    continue;
                }
                short[] frame = queue.poll(200L, TimeUnit.MILLISECONDS);
                if (frame == null) continue;
                ready = true;
                float[] samples = new float[frame.length];
                for (int i = 0; i < frame.length; i++) samples[i] = frame[i] / 32768.0f;
                stream.acceptWaveform(samples, 16000);
                while (spotter.isReady(stream)) {
                    spotter.decode(stream);
                    String keyword = spotter.result(stream);
                    if (keyword != null && keyword.length() > 0) {
                        long now = System.currentTimeMillis();
                        if (now - lastHit >= COOLDOWN_MS) {
                            lastHit = now;
                            Log.i(TAG, "KWS_HIT kw=" + keyword + " dropped=" + dropped);
                            queue.clear();
                            try { spotter.reset(stream); } catch (RuntimeException ignored) { }
                            try { listener.onKeyword(keyword); }
                            catch (RuntimeException e) { Log.e(TAG, "KWS_LISTENER " + e); }
                            break;
                        }
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException | UnsatisfiedLinkError e) {
            Log.e(TAG, "KWS_FAIL " + e, e);
            synchronized (this) { running = false; ready = false; worker = null; }
        }
    }

    private KeywordSpotterConfig config(File dir) {
        OnlineTransducerModelConfig transducer = new OnlineTransducerModelConfig(
                new File(dir, "encoder.int8.onnx").getAbsolutePath(),
                new File(dir, "decoder.int8.onnx").getAbsolutePath(),
                new File(dir, "joiner.int8.onnx").getAbsolutePath());
        OnlineModelConfig model = new OnlineModelConfig(transducer,
                new OnlineParaformerModelConfig("", ""),
                new OnlineZipformer2CtcModelConfig(""),
                new OnlineNeMoCtcModelConfig(""),
                new OnlineToneCtcModelConfig(""),
                new File(dir, "tokens.txt").getAbsolutePath(), 1, false, "cpu", "zipformer2",
                "cjkchar", "");
        return new KeywordSpotterConfig(new FeatureConfig(16000, 80, 0.0f), model, 4,
                new File(dir, "keywords.txt").getAbsolutePath(), 1.3f, 0.25f, 2);
    }

    /** Copies the bundled model out of the APK once; the engine needs real file paths. */
    private File ensureAssets() {
        File dir = new File(context.getFilesDir(), "kws");
        if (!dir.isDirectory() && !dir.mkdirs()) return null;
        for (String asset : ASSETS) {
            File target = new File(dir, asset.substring(asset.indexOf('/') + 1));
            try {
                long expected = assetSize(asset);
                if (target.isFile() && target.length() == expected) continue;
                copy(asset, target);
            } catch (IOException e) {
                Log.e(TAG, "KWS_ASSET " + asset + " " + e);
                return null;
            }
        }
        return dir;
    }

    private long assetSize(String asset) throws IOException {
        InputStream in = context.getAssets().open(asset);
        try { return in.available(); } finally { close(in); }
    }

    private void copy(String asset, File target) throws IOException {
        InputStream in = context.getAssets().open(asset);
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(target);
            byte[] buffer = new byte[65536];
            int read;
            while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
            out.flush();
        } finally {
            close(in);
            if (out != null) try { out.close(); } catch (IOException ignored) { }
        }
    }

    private static void close(InputStream in) {
        try { in.close(); } catch (IOException ignored) { }
    }
}
