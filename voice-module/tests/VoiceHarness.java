package com.xiaobai.voice;

import com.neovisionaries.ws.client.*;
import com.xiaobai.module.IVoiceModule;
import org.json.*;
import java.io.*;
import java.lang.reflect.Field;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;

public final class VoiceHarness {
    static void check(boolean ok, String label) { if (!ok) throw new AssertionError(label); }
    static final class LocalFactory extends WebSocketFactory {
        final String endpoint;
        volatile int connects;
        String signed;
        LocalFactory(String endpoint) { this.endpoint = endpoint; }
        @Override public WebSocket createSocket(String url) throws IOException {
            connects++; signed = url;
            check(getVerifyHostname(), "hostname verification enabled");
            check(Arrays.equals(getServerNames(), new String[]{"iat-api.xfyun.cn"}), "explicit API19 SNI host");
            check(getSSLSocketFactory() != null, "verified TLS installed");
            check(getConnectionTimeout() == 3000, "connect timeout");
            return super.createSocket(endpoint);
        }
    }
    static String response(int status, int sn, String text, String pgs, int... range) throws Exception {
        JSONObject result = new JSONObject().put("sn", sn).put("pgs", pgs)
            .put("ws", new JSONArray().put(new JSONObject().put("cw", new JSONArray()
                .put(new JSONObject().put("w", text)).put(new JSONObject().put("w", "NOT_BEST")))));
        if (range.length > 0) result.put("rg", new JSONArray().put(range[0]).put(range[1]));
        return new JSONObject().put("code", 0).put("data", new JSONObject().put("status", status).put("result", result)).toString();
    }
    static void sessions(String mode) throws Exception {
        XfyunEngine.Session s = new XfyunEngine.Session();
        if (mode.equals("merge")) {
            s.onTextMessage(null, response(1, 2, "旧二", "apd"));
            s.onTextMessage(null, response(1, 0, "前", "apd"));
            s.onTextMessage(null, response(1, 1, "旧一", "apd"));
            s.onTextMessage(null, response(1, 3, "新", "rpl", 1, 2));
            s.onTextMessage(null, response(1, 3, "重复", "rpl", 1, 2));
            s.onTextMessage(null, response(1, 1, "延迟", "apd"));
            s.onTextMessage(null, response(2, 4, "后", "apd"));
            s.onTextMessage(null, response(2, 5, "终态后", "apd"));
            check(s.result().equals("前新后"), "ordered / inclusive replacement / duplicate / best candidate / late final");
        } else if (mode.equals("reordered")) {
            s.onTextMessage(null, response(1, 3, "新", "rpl", 1, 2));
            s.onTextMessage(null, response(1, 1, "过时", "apd"));
            s.onTextMessage(null, response(1, 2, "过时", "apd"));
            s.onTextMessage(null, response(2, 0, "前", "apd"));
            check(s.result().equals("前新"), "replacement tombstones");
        } else {
            s.onTextMessage(null, response(1, 0, "不得返回", "apd"));
            if (mode.equals("provider")) s.onTextMessage(null, "{\"code\":10105,\"message\":\"SECRET\"}");
            else if (mode.equals("close")) s.onDisconnected(null, null, null, true);
            else if (mode.equals("malformed")) s.onTextMessage(null, "not json SECRET");
            else if (mode.equals("missing_status")) s.onTextMessage(null, "{\"code\":0,\"data\":{}}");
            else if (mode.equals("bad_range")) s.onTextMessage(null, response(2, 1, "坏", "rpl", 1, 2));
            else if (mode.equals("error")) s.onError(null, null);
            else if (mode.equals("cancel")) s.cancel();
            s.onTextMessage(null, response(2, 2, "晚到", "apd"));
            check(s.done() && s.result().isEmpty(), "failure/cancel must discard partials");
        }
        check(s.latch.getCount() == 0, "terminal latch");
        System.out.println("PASS|session|" + mode);
    }
    static void reclaim(String configPath) throws Exception {
        WebSocketFactory refused = new WebSocketFactory() {
            @Override public WebSocket createSocket(String url) throws IOException {
                throw new IOException("refused");
            }
        };
        XfyunEngine e = new XfyunEngine(new File(configPath), new File(configPath), refused, 2000, 60000);
        check(e.beginStream().isEmpty(), "first begin accepted");
        long until = System.currentTimeMillis() + 4000;
        while (e.streaming() && System.currentTimeMillis() < until) Thread.sleep(50);
        String second = e.beginStream();
        check(!"already_open".equals(second), "dead stream reclaimed, got " + second);
        check(!"busy".equals(second), "busy cleared after failed connect, got " + second);
        System.out.println("PASS|reclaim|" + second);
    }

    public static void main(String[] args) throws Exception {
        String mode = args[0];
        if (mode.equals("reclaim")) { reclaim(args[1]); return; }
        if (mode.equals("session")) { sessions(args[1]); return; }
        if (mode.equals("sign")) { System.out.println(XfyunEngine.signedUrl("test-key", "test-secret", new Date(0))); return; }
        if (mode.equals("tls")) {
            SSLSocketFactory before = HttpsURLConnection.getDefaultSSLSocketFactory();
            HostnameVerifier host = HttpsURLConnection.getDefaultHostnameVerifier();
            SSLSocketFactory factory = VoiceTls.socketFactory();
            check(factory == VoiceTls.socketFactory(), "cached factory");
            check(before == HttpsURLConnection.getDefaultSSLSocketFactory() && host == HttpsURLConnection.getDefaultHostnameVerifier(), "global defaults unchanged");
            check(VoiceTls.additionalTrustManager().getAcceptedIssuers().length == 3, "three validated public roots");
            check(Arrays.equals(VoiceTls.modernProtocols(new String[]{"SSLv3", "TLSv1", "TLSv1.2"}), new String[]{"TLSv1.2"}), "legacy protocols disabled");
            try { VoiceTls.modernProtocols(new String[]{"TLSv1"}); throw new AssertionError("must fail"); } catch (IOException expected) { }
            try (SSLSocket socket = (SSLSocket) factory.createSocket()) {
                for (String p : socket.getEnabledProtocols()) check(p.equals("TLSv1.2") || p.equals("TLSv1.3"), "modern protocol");
            }
            System.out.println("PASS|TLS roots/protocols/global defaults"); return;
        }
        File config = new File(args[1]);
        if (mode.equals("config")) {
            XfyunEngine e = new XfyunEngine(config, new File(args[2]), new WebSocketFactory(), 300, 0);
            check(e.ready() == Boolean.parseBoolean(args[3]), "config readiness");
            if (args.length > 4) { Files.write(config.toPath(), "{}".getBytes("UTF-8")); e.reload(); check(!e.ready(), "reload clears stale credentials"); }
            System.out.println("PASS|config"); return;
        }
        LocalFactory factory = new LocalFactory(args[2]);
        int timeout = mode.equals("cooldown") ? 160 : 600;
        XfyunEngine e = new XfyunEngine(config, new File(config + ".missing"), factory, timeout, mode.equals("cooldown") ? 250 : 0);
        int length = Integer.parseInt(args[3]);
        byte[] pcm = new byte[Math.max(0, length)];
        for (int i = 0; i < pcm.length; i++) pcm[i] = (byte)(i % 251);
        long start = System.nanoTime();
        String result = "";
        if (mode.equals("service")) {
            VoiceService service = new VoiceService();
            Field field = VoiceService.class.getDeclaredField("engine"); field.setAccessible(true); field.set(service, e);
            IVoiceModule binder = (IVoiceModule) service.onBind(null);
            android.net.ConnectivityManager manager = new android.net.ConnectivityManager();
            service.manager = manager;
            String state = args[4];
            if (state.equals("null_manager")) service.manager = null;
            else if (state.equals("exception")) manager.broken = true;
            else if (!state.equals("null_network")) manager.network = new android.net.NetworkInfo(state.equals("connected"));
            result = binder.transcribe(pcm, pcm.length);
            if (!state.equals("connected")) { check(factory.connects == 0, "offline service never creates socket"); check(System.nanoTime() - start < 100000000L, "offline fast skip"); }
            service.onDestroy();
            check(binder.transcribe(pcm, pcm.length).isEmpty() && !e.ready(), "destroy disables service");
        } else if (mode.equals("cancel") || mode.equals("close") || mode.equals("busy")) {
            final String[] outcome = new String[1];
            final boolean[] interrupted = new boolean[1];
            Thread worker = new Thread(() -> { outcome[0] = e.transcribe(pcm, pcm.length); interrupted[0] = Thread.currentThread().isInterrupted(); });
            worker.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (factory.connects == 0 && System.nanoTime() < deadline) Thread.sleep(5);
            Thread.sleep(100);
            if (mode.equals("cancel")) worker.interrupt();
            if (mode.equals("close")) e.close();
            if (mode.equals("busy")) { long t = System.nanoTime(); check(e.transcribe(pcm, pcm.length).isEmpty(), "busy fast return"); check(System.nanoTime()-t < 100000000, "busy bounded"); worker.interrupt(); }
            worker.join(2000);
            check(!worker.isAlive() && "".equals(outcome[0]), "cancel/close worker terminates without text");
            if (!mode.equals("close")) check(interrupted[0], "interrupt flag preserved");
        } else if (mode.equals("cooldown")) {
            check(e.transcribe(pcm, pcm.length).isEmpty(), "first failure");
            int connections = factory.connects;
            long t = System.nanoTime();
            check(e.transcribe(pcm, pcm.length).isEmpty(), "cooldown result");
            check(factory.connects == connections && System.nanoTime()-t < 100000000L, "cooldown no TLS");
            Thread.sleep(300);
            e.transcribe(pcm, pcm.length);
            check(factory.connects == connections + 1, "cooldown expires");
        } else if (mode.equals("stream")) {
            // 流式：按真实时间喂帧（模拟说话），再取最终文本；测量最后一帧之后的等待。
            check(e.beginStream().isEmpty(), "stream begin");
            int chunk = 640; // 20ms @16k mono PCM16
            for (int offset = 0; offset < pcm.length; offset += chunk) {
                int size = Math.min(chunk, pcm.length - offset);
                byte[] part = Arrays.copyOfRange(pcm, offset, offset + size);
                e.feedStream(part, part.length);
                Thread.sleep(20);
            }
            long lastFrame = System.nanoTime();
            result = e.finishStream();
            long afterLastFrameMs = (System.nanoTime() - lastFrame) / 1000000;
            System.out.println(new JSONObject().put("result", result).put("connections", factory.connects)
                .put("elapsed_ms", (System.nanoTime()-start)/1000000)
                .put("audio_ms", pcm.length / 32)
                .put("after_last_frame_ms", afterLastFrameMs).toString());
            e.close();
            return;
        } else {
            if (mode.equals("preinterrupt")) Thread.currentThread().interrupt();
            result = e.transcribe(mode.equals("null") ? null : pcm, Integer.parseInt(args[4]));
            if (mode.equals("preinterrupt")) { check(Thread.currentThread().isInterrupted(), "preserved"); Thread.interrupted(); }
        }
        System.out.println(new JSONObject().put("result", result).put("connections", factory.connects).put("elapsed_ms", (System.nanoTime()-start)/1000000).toString());
        e.close();
    }
}
