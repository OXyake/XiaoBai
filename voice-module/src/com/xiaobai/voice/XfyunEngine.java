package com.xiaobai.voice;

import android.util.Base64;
import android.util.Log;
import com.neovisionaries.ws.client.WebSocket;
import com.neovisionaries.ws.client.WebSocketAdapter;
import com.neovisionaries.ws.client.WebSocketException;
import com.neovisionaries.ws.client.WebSocketFactory;
import com.neovisionaries.ws.client.WebSocketFrame;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.TimeZone;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** One bounded synchronous Binder request, one isolated WebSocket session. */
public final class XfyunEngine {
    private static final String TAG = "XiaobaiXfyun";
    private static final int FRAME_BYTES = 1280; // 40 ms, mono PCM16 LE @ 16 kHz
    /** 每帧至少间隔 40ms（讯飞的按帧节奏，验收测试锁定为 ≥25ms）。 */
    static final int FRAME_PACE_MS = 40;
    private static final int MAX_PCM_BYTES = 60 * 32000;
    private static final int MAX_CONFIG_BYTES = 64 * 1024;
    private static final long FAILURE_COOLDOWN_MS = 10000;
    private final File privateConfig;
    private final File fallbackConfig;
    private final WebSocketFactory factory;
    private final int finalTimeoutMs;
    private final long cooldownMs;
    private final AtomicBoolean busy = new AtomicBoolean();
    private volatile Credentials credentials;
    private volatile long retryAfterNanos;
    private volatile boolean closed;
    private Session active;
    private WebSocket activeSocket;

    public XfyunEngine() {
        this(new File("/data/data/com.xiaobai.voice/files/config.json"));
    }

    XfyunEngine(File config) {
        this(config, new File("/data/local/tmp/xiaobai-config.json"),
                new WebSocketFactory(), 5000, FAILURE_COOLDOWN_MS);
    }

    // Package-private seam: tests use the real nv-websocket transport on loopback.
    XfyunEngine(File config, File fallback, WebSocketFactory sockets, int timeoutMs, long backoffMs) {
        privateConfig = config;
        fallbackConfig = fallback;
        factory = sockets;
        finalTimeoutMs = timeoutMs;
        cooldownMs = backoffMs;
        reload();
    }

    public boolean ready() { return !closed && credentials != null; }

    public synchronized void reload() {
        credentials = null;
        if (closed) return;
        // An existing invalid private config must not silently fall back to old credentials.
        File file = privateConfig.exists() ? privateConfig : fallbackConfig;
        if (!file.canRead()) return;
        try (FileInputStream input = new FileInputStream(file)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int n;
            while ((n = input.read(buffer)) != -1) {
                if (bytes.size() + n > MAX_CONFIG_BYTES) throw new IllegalArgumentException("config size");
                bytes.write(buffer, 0, n);
            }
            JSONObject json = new JSONObject(bytes.toString("UTF-8"));
            JSONObject nested = json.optJSONObject("xfyun");
            String app, key, secret;
            if (json.has("xfyun_appid") || json.has("xfyun_api_key") || json.has("xfyun_api_secret")) {
                app = configString(json, "xfyun_appid");
                key = configString(json, "xfyun_api_key");
                secret = configString(json, "xfyun_api_secret");
            } else {
                JSONObject source = nested == null ? json : nested;
                app = configString(source, "appid");
                key = configString(source, "api_key");
                secret = configString(source, "api_secret");
            }
            if (!app.isEmpty() && !key.isEmpty() && !secret.isEmpty()) {
                credentials = new Credentials(app, key, secret);
            }
        } catch (Exception e) {
            // JSON and TLS exception messages can contain credentials / signed URLs.
            Log.w(TAG, "ASR config unavailable: " + e.getClass().getSimpleName());
        }
    }

    private static String configString(JSONObject json, String name) {
        Object value = json.opt(name);
        if (!(value instanceof String)) return "";
        String text = ((String) value).trim();
        if (text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0 || text.indexOf('"') >= 0) return "";
        return text;
    }

    private static final class Credentials {
        final String app, key, secret;
        Credentials(String app, String key, String secret) { this.app = app; this.key = key; this.secret = secret; }
    }

    static String signedUrl(String key, String secret, Date now) throws Exception {
        String host = "iat-api.xfyun.cn";
        String path = "/v2/iat";
        SimpleDateFormat format = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("GMT"));
        String date = format.format(now);
        String origin = "host: " + host + "\ndate: " + date + "\nGET " + path + " HTTP/1.1";
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes("UTF-8"), "HmacSHA256"));
        String signature = Base64.encodeToString(mac.doFinal(origin.getBytes("UTF-8")), Base64.NO_WRAP);
        String auth = "api_key=\"" + key + "\", algorithm=\"hmac-sha256\", headers=\"host date request-line\", signature=\"" + signature + "\"";
        return "wss://" + host + path + "?authorization="
                + URLEncoder.encode(Base64.encodeToString(auth.getBytes("UTF-8"), Base64.NO_WRAP), "UTF-8")
                + "&date=" + URLEncoder.encode(date, "UTF-8") + "&host=" + host;
    }

    public String transcribe(byte[] pcm, int count) {
        Credentials config = credentials; // A reload cannot mix key/secret/app across a request.
        if (closed || config == null || pcm == null || count <= 0 || Thread.currentThread().isInterrupted()) return "";
        int length = Math.min(count, pcm.length);
        if (length < 2 || (length & 1) != 0 || length > MAX_PCM_BYTES) return "";
        long retryAt = retryAfterNanos;
        if ((retryAt != 0 && System.nanoTime() - retryAt < 0) || !busy.compareAndSet(false, true)) return "";
        Session session = new Session();
        WebSocket socket = null;
        try {
            if (closed || Thread.currentThread().isInterrupted()) return "";
            factory.setConnectionTimeout(3000);
            factory.setSocketTimeout(finalTimeoutMs);
            factory.setVerifyHostname(true);
            // API19 connects an unbound TLS socket to an IP; supply SNI explicitly.
            factory.setServerName("iat-api.xfyun.cn");
            factory.setSSLSocketFactory(VoiceTls.socketFactory());
            socket = factory.createSocket(signedUrl(config.key, config.secret, new Date()));
            socket.addListener(session);
            synchronized (this) {
                if (closed) return "";
                active = session;
                activeSocket = socket;
            }
            socket.connect();
            for (int offset = 0; offset < length && !session.done(); ) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                int size = Math.min(FRAME_BYTES, length - offset);
                byte[] chunk = new byte[size];
                System.arraycopy(pcm, offset, chunk, 0, size);
                socket.sendText(frame(config.app, offset == 0 ? 0 : 1, chunk).toString());
                offset += size;
                // Interruptible pacing; errors/early server final stop upload immediately.
                if (session.latch.await(FRAME_PACE_MS, TimeUnit.MILLISECONDS)) break;
            }
            if (!session.done()) socket.sendText(frame(config.app, 2, new byte[0]).toString());
            if (!session.latch.await(finalTimeoutMs, TimeUnit.MILLISECONDS)) session.fail("final_timeout");
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            return session.result();
        } catch (InterruptedException e) {
            session.cancel();
            Thread.currentThread().interrupt();
            return "";
        } catch (Exception e) {
            session.fail("transport_" + e.getClass().getSimpleName());
            return "";
        } finally {
            // Seal before close: late callbacks cannot mutate returned results.
            session.cancel();
            if (session.failed()) retryAfterNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(cooldownMs);
            synchronized (this) { active = null; activeSocket = null; }
            if (socket != null) {
                // nv-websocket disconnect() races its reader's close timer (thread leak).
                // Queue a normal close without requestStop(), then close the raw socket.
                try {
                    socket.sendClose(1000);
                    session.closeSent.await(100, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                catch (Exception ignored) { }
                try { socket.getSocket().close(); } catch (Exception ignored) { }
            }
            busy.set(false);
        }
    }

    static JSONObject frame(String app, int status, byte[] chunk) throws Exception {
        JSONObject frame = new JSONObject();
        if (status == 0) {
            frame.put("common", new JSONObject().put("app_id", app));
            frame.put("business", new JSONObject().put("language", "zh_cn").put("domain", "iat")
                    .put("accent", "mandarin").put("vad_eos", 2000).put("dwa", "wpgs"));
        }
        frame.put("data", new JSONObject().put("status", status).put("format", "audio/L16;rate=16000")
                .put("encoding", "raw").put("audio", Base64.encodeToString(chunk, Base64.NO_WRAP)));
        return frame;
    }

    public synchronized void close() {
        closed = true;
        credentials = null;
        Stream current = stream;
        stream = null;
        if (current != null) current.abort();
        if (active != null) active.cancel();
        if (activeSocket != null) {
            try { activeSocket.getSocket().close(); } catch (Exception ignored) { }
        }
    }

    static final class Session extends WebSocketAdapter {
        final CountDownLatch latch = new CountDownLatch(1);
        final CountDownLatch closeSent = new CountDownLatch(1);
        @Override public void onFrameSent(WebSocket socket, WebSocketFrame frame) {
            if (frame.isCloseFrame()) closeSent.countDown();
        }
        private final TreeMap<Integer, String> parts = new TreeMap<Integer, String>();
        private final HashSet<Integer> seen = new HashSet<Integer>();
        private final ArrayList<int[]> replaced = new ArrayList<int[]>();
        private boolean terminal, success, failure;

        synchronized boolean done() { return terminal; }
        synchronized boolean failed() { return failure; }
        synchronized void cancel() { if (!terminal) { terminal = true; latch.countDown(); } }
        synchronized void fail(String reason) {
            if (terminal) return;
            terminal = true;
            failure = true;
            parts.clear();
            Log.w(TAG, "ASR failed: " + reason);
            latch.countDown();
        }
        synchronized String result() {
            if (!success) return "";
            return partial();
        }
        /** 已到达的增量文本（流式会话用；不等最终结果）。 */
        synchronized String partial() {
            StringBuilder result = new StringBuilder();
            for (String part : parts.values()) result.append(part);
            return result.toString().trim();
        }
        @Override public synchronized void onTextMessage(WebSocket socket, String text) {
            if (terminal) return;
            try {
                JSONObject response = new JSONObject(text);
                int code = response.getInt("code");
                if (code != 0) { fail("provider_code_" + code); return; }
                JSONObject data = response.getJSONObject("data");
                int status = data.getInt("status");
                if (status < 0 || status > 2) throw new IllegalArgumentException("status");
                JSONObject result = data.optJSONObject("result");
                if (result != null) merge(result);
                else if (data.has("result") && !data.isNull("result")) throw new IllegalArgumentException("result");
                if (status == 2) { success = true; terminal = true; latch.countDown(); }
            } catch (Exception e) { fail("invalid_response"); }
        }
        private void merge(JSONObject result) throws Exception {
            int sn = result.getInt("sn");
            if (sn < 0 || sn > 10000) throw new IllegalArgumentException("sn");
            if (seen.contains(sn)) return;
            String pgs = result.optString("pgs", "apd");
            if (!"apd".equals(pgs) && !"rpl".equals(pgs)) throw new IllegalArgumentException("pgs");
            JSONArray words = result.getJSONArray("ws");
            StringBuilder text = new StringBuilder();
            for (int i = 0; i < words.length(); i++) {
                JSONArray candidates = words.getJSONObject(i).getJSONArray("cw");
                // cw entries are alternatives, not consecutive words.
                if (candidates.length() > 0) text.append(candidates.getJSONObject(0).getString("w"));
            }
            if ("rpl".equals(pgs)) {
                JSONArray range = result.getJSONArray("rg");
                int start = range.getInt(0), end = range.getInt(1);
                if (range.length() != 2 || start < 0 || end < start || end >= sn) throw new IllegalArgumentException("rg");
                parts.subMap(start, end + 1).clear(); // Inclusive provider range.
                replaced.add(new int[]{start, end});
            }
            seen.add(sn);
            for (int[] range : replaced) if (sn >= range[0] && sn <= range[1]) return;
            parts.put(sn, text.toString());
        }
        @Override public void onError(WebSocket socket, WebSocketException cause) { fail("websocket_error"); }
        @Override public void onDisconnected(WebSocket socket, WebSocketFrame server, WebSocketFrame client, boolean byServer) { fail("closed_before_final"); }
        @Override public void onFrameUnsent(WebSocket socket, WebSocketFrame frame) { if (frame.isTextFrame()) fail("frame_unsent"); }
        @Override public void onSendError(WebSocket socket, WebSocketException cause, WebSocketFrame frame) { fail("send_error"); }
    }

    // ---- 流式会话：边说边传 ----------------------------------------------------
    private volatile Stream stream;
    private static final long STREAM_IDLE_NANOS = 20000000000L; // 20 秒无音频即自释放
    /**
     * 流式会话的读超时必须放宽：用户说话期间服务器可能长时间没有下行数据，
     * 用一次性路径的短超时会把会话误判成故障。会话健康由空闲守卫负责。
     */
    static final int STREAM_SOCKET_TIMEOUT_MS = 30000;

    /** 打开流式会话（后台建连，立即返回）。返回 "" 表示已开始；非空为失败原因。 */
    public String beginStream() {
        if (closed) return "closed";
        if (stream != null) {
            // A stream that never connected (TLS/DNS/timeout) used to stay here
            // forever: every later begin returned "already_open", the caller fell
            // back to local ASR, and commands like "播放音乐" were misheard until
            // the whole voice process was killed.  Reclaim a dead stream instead.
            Stream stale = stream;
            if (!stale.stale()) return "already_open";
            stale.abort();
            releaseStream(stale);
        }
        if (!busy.compareAndSet(false, true)) return "busy";
        long retryAt = retryAfterNanos;
        if (retryAt != 0 && System.nanoTime() - retryAt < 0) { busy.set(false); return "cooldown"; }
        Credentials config = credentials;
        if (config == null) { reload(); config = credentials; }
        if (config == null) { busy.set(false); return "no_config"; }
        Stream opened = new Stream(config);
        stream = opened;
        opened.start();
        return "";
    }

    /** 追加采集到的一帧音频（会话未开时自动开启）；返回当前增量文本。 */
    public String feedStream(byte[] pcm, int count) {
        Stream current = stream;
        if (current == null) {
            if (!beginStream().isEmpty()) return "";
            current = stream;
        }
        return current == null ? "" : current.append(pcm, count);
    }

    /** 结束会话并返回最终文本；返回 "" 表示失败，调用方回退一次性识别。 */
    public String finishStream() {
        Stream current = stream;
        stream = null;
        if (current == null) { busy.set(false); return ""; }
        try { return current.finish(); }
        finally { busy.set(false); }
    }

    public boolean streaming() { return stream != null; }

    private void releaseStream(Stream value) {
        if (stream == value) stream = null;
        busy.set(false);
    }

    /**
     * 一次流式识别会话：后台建连，边采集边喂帧（帧间隔 ≥ FRAME_PACE_MS）。
     * 建连与说话重叠，因此用户说完时通常只剩末帧与最终结果。
     */
    private final class Stream {
        private static final int MAX_QUEUED_FRAMES = 500; // ≈20 秒，防积压
        private final Credentials config;
        private final Session session = new Session();
        private final java.util.ArrayDeque<byte[]> queue = new java.util.ArrayDeque<byte[]>();
        private final Object lock = new Object();
        private byte[] partial = new byte[FRAME_BYTES];
        private int partialLength;
        private WebSocket socket;
        private Thread worker;
        private boolean first = true, finishing, aborted, connected, tailSent;
        private final long startedNanos = System.nanoTime();
        private long lastSentNanos, lastFeedNanos = System.nanoTime();
        private volatile String failure = "";

        Stream(Credentials config) { this.config = config; }
        String reason() { return failure; }

        /** 建连超过 8 秒仍未连通（或已中止）的会话视为死会话，可被下一次 begin 回收。 */
        boolean stale() {
            if (aborted) return true;
            if (connected) return false;
            return System.nanoTime() - startedNanos > 8000000000L;
        }

        void start() {
            worker = new Thread(new Runnable() { @Override public void run() { connectThenPump(); } }, "XfyunStream");
            worker.setDaemon(true);
            worker.start();
        }

        private void connectThenPump() {
            try {
                factory.setConnectionTimeout(3000);
                factory.setSocketTimeout(STREAM_SOCKET_TIMEOUT_MS);
                factory.setVerifyHostname(true);
                factory.setServerName("iat-api.xfyun.cn");
                factory.setSSLSocketFactory(VoiceTls.socketFactory());
                socket = factory.createSocket(signedUrl(config.key, config.secret, new Date()));
                socket.addListener(session);
                synchronized (XfyunEngine.this) { active = session; activeSocket = socket; }
                socket.connect();
                synchronized (lock) { connected = true; lastSentNanos = System.nanoTime(); lock.notifyAll(); }
                Log.i(TAG, "ASR_STREAM connected");
                pump();
                if (session.failed()) releaseStream(this);
            } catch (Exception e) {
                failure = "stream_connect_" + e.getClass().getSimpleName();
                session.fail(failure);
                releaseStream(this);
                synchronized (lock) { lock.notifyAll(); }
            }
        }

        String append(byte[] pcm, int count) {
            if (aborted) return "";
            if (pcm == null || count <= 0) return session.partial();
            int length = Math.min(count, pcm.length);
            synchronized (lock) {
                if (finishing) return session.partial();
                lastFeedNanos = System.nanoTime();
                for (int offset = 0; offset < length; ) {
                    int size = Math.min(FRAME_BYTES - partialLength, length - offset);
                    System.arraycopy(pcm, offset, partial, partialLength, size);
                    partialLength += size;
                    offset += size;
                    if (partialLength == FRAME_BYTES) {
                        queue.add(partial);
                        partial = new byte[FRAME_BYTES];
                        partialLength = 0;
                        while (queue.size() > MAX_QUEUED_FRAMES) queue.poll();
                    }
                }
                lock.notifyAll();
            }
            return session.partial();
        }

        private void pump() {
            try {
                while (!aborted) {
                    byte[] frame;
                    synchronized (lock) {
                        while (queue.isEmpty() && !finishing && !aborted) {
                            long idle = System.nanoTime() - lastFeedNanos;
                            if (idle > STREAM_IDLE_NANOS) {
                                failure = "stream_idle";
                                session.fail(failure);
                                releaseStream(this);
                                abort();
                                return;
                            }
                            lock.wait(200);
                        }
                        if (aborted) return;
                        frame = queue.poll();
                    }
                    if (frame == null) {
                        byte[] tail;
                        synchronized (lock) {
                            tail = new byte[partialLength];
                            System.arraycopy(partial, 0, tail, 0, partialLength);
                        }
                        // 末帧同样遵守 40ms 帧距，避免与上一帧挤在一起。
                        long tailWait = FRAME_PACE_MS - (System.nanoTime() - lastSentNanos) / 1000000L;
                        if (tailWait > 0) Thread.sleep(tailWait);
                        socket.sendText(frame(config.app, 2, tail).toString());
                        tailSent = true;
                        return;
                    }
                    long wait = FRAME_PACE_MS - (System.nanoTime() - lastSentNanos) / 1000000L;
                    if (wait > 0) Thread.sleep(wait);
                    socket.sendText(frame(config.app, first ? 0 : 1, frame).toString());
                    first = false;
                    lastSentNanos = System.nanoTime();
                    if (session.done()) return;
                }
            } catch (Exception e) {
                failure = "stream_upload_" + e.getClass().getSimpleName();
                session.fail(failure);
            }
        }

        String finish() {
            synchronized (lock) { finishing = true; lock.notifyAll(); }
            try { if (worker != null) worker.join(finalTimeoutMs); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            if (!session.done() && !tailSent && socket != null) {
                try { socket.sendText(frame(config.app, 2, new byte[0]).toString()); } catch (Exception ignored) { }
            }
            try {
                if (!session.latch.await(1000, TimeUnit.MILLISECONDS)) session.fail("stream_final_timeout");
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            String text = session.result();
            Log.i(TAG, "ASR_STREAM finish connected=" + connected + " failure=" + failure + " chars=" + text.length());
            abort();
            return text;
        }

        void abort() {
            aborted = true;
            synchronized (lock) { lock.notifyAll(); }
            session.cancel();
            synchronized (XfyunEngine.this) { if (active == session) { active = null; activeSocket = null; } }
            if (socket != null) {
                try { socket.sendClose(1000); } catch (Exception ignored) { }
                try { socket.getSocket().close(); } catch (Exception ignored) { }
            }
            if (worker != null) worker.interrupt();
        }
    }
}
