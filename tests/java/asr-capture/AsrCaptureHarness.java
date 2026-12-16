package com.xiaobai.core;

import android.media.AudioRecord;
import android.os.*;
import com.xiaobai.module.*;
import java.util.Arrays;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** Production pipeline, synthetic PCM and a latch-controlled native boundary. */
public final class AsrCaptureHarness {
    static CoreService s;
    static ExecutorService worker;
    static void check(boolean ok, String why) { if (!ok) throw new AssertionError(why); }
    static Object get(String name) throws Exception {
        synchronized (CoreLifecycleHarness.service) { return CoreLifecycleHarness.get(name); }
    }
    static void set(String name, Object value) throws Exception { CoreLifecycleHarness.set(name, value); }
    static boolean busy() throws Exception { return ((AtomicBoolean)get("decoding")).get(); }
    static boolean zero(short[] pcm) { for (short v : pcm) if (v != 0) return false; return true; }
    static short[] pcm(int value) { short[] p = new short[512]; Arrays.fill(p, (short)value); return p; }
    /** Fill with speech-level PCM so the segment passes the decode gate. */
    static void speech(short[] p) { for (int i = 0; i < p.length; i++) p[i] = (short)((i % 2 == 0) ? 3000 : -3000); }
    static void await(BooleanSupplier done, String why) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (!done.getAsBoolean() && System.nanoTime() < until) Thread.sleep(1);
        check(done.getAsBoolean(), why);
    }
    static NativeAsr.Call entered() throws Exception {
        NativeAsr.Call c = NativeAsr.entered.poll(2, TimeUnit.SECONDS);
        if (c == null) Handler.drain();
        check(c != null, "next segment reached native decode; reads=" + AudioRecord.reads.get()
                + " live=" + AudioRecord.live.get() + " busy=" + busy() + " suppressed=" + s.suppressMic()); return c;
    }
    /** Inject a segment inside an open wake window; virtual clocks in tests outrun the 12 s turn. */
    static void seg(short[] pcm) throws Exception {
        long now = SystemClock.elapsedRealtime();
        set("wakeAt", now); set("talkUntil", 0L); set("quietUntil", 0L);
        s.segment(pcm);
    }
    static NativeAsr.Call start() throws Exception {
        seg(pcm(11)); return entered();
    }
    static void workerIdle() throws Exception { worker.submit(new Runnable(){public void run(){}}).get(2, TimeUnit.SECONDS); }
    static void finish(NativeAsr.Call c, String text) throws Exception {
        c.finish(text); workerIdle(); Handler.drain(); check(zero(c.samples), "completed PCM erased");
    }
    static ModuleClient hardware() throws Exception { return (ModuleClient)get("hardware"); }
    static int lastVolumeTarget = 6;
    static void volume(int count, int delta) throws Exception {
        int found = 0, last = -1;
        for (Bundle b : hardware().sent) if (b.getInt("op") == LocalProtocol.VOLUME) {
            int target = b.getInt("target", -999);
            if (target == -1) continue; // read-only probe
            found++; check(target >= 3 && target <= 15, "bounded absolute volume target " + target);
            last = target;
        }
        check(found == count, "volume side effect count " + count + ", actual " + found);
        if (count > 0 && delta != 0 && last >= 0) {
            if (delta > 0) check(last > lastVolumeTarget, "spoken volume up increases target");
            else check(last < lastVolumeTarget, "spoken volume down decreases target");
            lastVolumeTarget = last;
        }
    }
    static void pending(short[] expected) throws Exception {
        Object task = get("pendingDecode"); check(task != null, "one waiting segment retained");
        java.lang.reflect.Field f = task.getClass().getDeclaredField("samples"); f.setAccessible(true);
        check(f.get(task) == expected && !zero(expected), "waiting PCM ownership retained");
    }
    static void feed(int amplitude, int frames) {
        for (int k = 0; k < frames; k++) {
            short[] pcm = new short[512];
            for (int i = 0; i < pcm.length; i++) pcm[i] = (short)((i & 1) == 0 ? amplitude : -amplitude);
            AudioRecord.frames.add(pcm);
        }
    }
    static void utterance(int amplitude, boolean warmup) {
        if (warmup) feed(200, 10);
        feed(amplitude, 10); feed(200, 24);
    }
    static void capture() throws Exception {
        MicCapture mic = (MicCapture)get("mic"); mic.start();
        utterance(5000, true); NativeAsr.Call a = entered();
        check(!s.suppressMic(), "active ASR keeps the real capture/VAD gate open");
        int before = AudioRecord.reads.get(); utterance(6500, false);
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (get("pendingDecode") == null && System.nanoTime() < until) Thread.sleep(1);
        check(get("pendingDecode") != null, "second utterance traversed production capture and VAD while decode blocked");
        check(AudioRecord.reads.get() > before && NativeAsr.calls.get() == 1, "capture progresses without concurrent native calls");
        finish(a, null); NativeAsr.Call b = entered();
        check(b.samples.length >= 5120 && b.samples.length <= 96000, "bounded second VAD utterance");
        boolean hasSpeech = false; for (short sample : b.samples) if (Math.abs((int)sample) == 6500) hasSpeech = true;
        check(hasSpeech, "second utterance PCM preserved, not a duplicate of first");
        finish(b, "公子小哥音量小一点"); volume(1, -1);
        check(!busy(), "pipeline returns idle"); mic.stop();
        await(() -> AudioRecord.live.get() == 0, "capture thread releases recorder");
        check(AudioRecord.maxLive.get() == 1, "exclusive recorder");
    }
    static void latest() throws Exception {
        long token = CoreLifecycleHarness.begin(true); CoreLifecycleHarness.event(token, LocalProtocol.STARTED);
        s.duck(true); Handler.drain(); NativeAsr.Call a = start();
        short[] b = pcm(22); seg(b); pending(b);
        for (int i = 0; i < 64; i++) {
            short[] c = pcm(30 + i); seg(c); check(zero(b), "replaced pending PCM erased immediately"); b = c;
        }
        pending(b); check(NativeAsr.calls.get() == 1 && !zero(a.samples), "native PCM untouched by pending replacement");
        s.duck(false); finish(a, null); NativeAsr.Call c = entered();
        check(Arrays.equals(c.samples, b) && NativeAsr.calls.get() == 2, "bounded latest-wins handoff"); volume(0, 0);
        for (Bundle event : CoreLifecycleHarness.audio.sent)
            if (event.getInt("op") == LocalProtocol.DUCK) check(event.getBoolean("duck"), "handoff holds media duck");
        finish(c, "公子小哥音量小一点"); volume(1, -1);
        Bundle last = CoreLifecycleHarness.audio.sent.get(CoreLifecycleHarness.audio.sent.size() - 1);
        check(last.getInt("op") == LocalProtocol.DUCK && !last.getBoolean("duck"), "idle completion releases duck");
        check(!busy() && get("pendingDecode") == null, "both slots released");
    }
    static void slowMain() throws Exception {
        NativeAsr.Call a = start(); a.finish(null); workerIdle();
        check(busy() && !s.suppressMic(), "main completion latency does not close capture gate");
        short[] b = pcm(22), c = pcm(33); seg(b); seg(c);
        check(zero(b), "replacement also bounded while main is stalled"); pending(c);
        check(NativeAsr.calls.get() == 1, "only one result awaits main ownership");
        Handler.drain(); NativeAsr.Call next = entered(); check(Arrays.equals(next.samples, c), "main drains latest retained segment");
        finish(next, "公子小哥音量小一点"); volume(1, -1);
    }
    static void gates() throws Exception {
        NativeAsr.Call a = start(); check(!s.suppressMic(), "decode alone is not echo");
        for (String field : new String[]{"enabled", "ready", "audioReady", "destroyed"}) {
            set(field, field.equals("destroyed")); check(s.suppressMic(), "capture gate retained for " + field);
            set(field, !field.equals("destroyed"));
        }
        long speech = CoreLifecycleHarness.begin(false); check(s.suppressMic(), "pending speech gates capture");
        CoreLifecycleHarness.event(speech, LocalProtocol.STARTED); check(s.suppressMic(), "playing speech gates capture");
        CoreLifecycleHarness.event(speech, LocalProtocol.COMPLETED); check(s.suppressMic(), "speech cooldown retained");
        Handler.advance(251); check(!s.suppressMic(), "echo cooldown opens even during decode");
        long media = CoreLifecycleHarness.begin(true); CoreLifecycleHarness.event(media, LocalProtocol.STARTED);
        check(s.mediaPlaying() && !s.suppressMic(), "media continues permitting barge-in"); finish(a, null);
    }
    static void invalidate(String mode) throws Exception {
        NativeAsr.Call a = start(); short[] b = pcm(22); seg(b); pending(b);
        if (mode.equals("stop-pending")) s.physicalStop();
        else if (mode.equals("disable-pending")) s.setListening(false);
        else if (mode.equals("disconnect-pending")) CoreLifecycleHarness.disconnect();
        else s.onDestroy();
        check(zero(b) && get("pendingDecode") == null, "lifecycle cancellation wipes waiting PCM immediately");
        check(!zero(a.samples) && NativeAsr.active.get() == 1, "active native input stays owned until decode returns");
        if (mode.equals("destroy-pending")) {
            check(NativeAsr.closed.get() == 0, "native close waits for decoder"); a.finish("公子小哥音量大一点");
            check(worker.awaitTermination(2, TimeUnit.SECONDS), "destroy drains active decode and closes worker");
            Handler.drain(); check(NativeAsr.closed.get() == 1, "native closed once after decode");
        } else finish(a, "公子小哥音量大一点");
        volume(0, 0); check(zero(a.samples) && !busy(), "stale result releases resources without routing");
        check(NativeAsr.calls.get() == 1, "cancelled pending segment never decoded");
    }
    static void staleBeforeWorker() throws Exception {
        CountDownLatch held = new CountDownLatch(1), release = new CountDownLatch(1);
        worker.execute(() -> {held.countDown(); try{release.await();}catch(InterruptedException e){Thread.currentThread().interrupt();}});
        check(held.await(2, TimeUnit.SECONDS), "worker fixture held");
        short[] a = pcm(11), b = pcm(22); seg(a); seg(b); s.physicalStop(); release.countDown();
        workerIdle(); Handler.drain();
        check(NativeAsr.calls.get() == 0 && zero(a) && zero(b) && !busy(), "stale queued task skips native and wipes buffers");
    }
    static void failure(String mode) throws Exception {
        NativeAsr.Call a = start(); short[] b = pcm(22); seg(b);
        if (mode.equals("decode-exception")) a.error = new IllegalStateException("fixture");
        if (mode.equals("decode-linkage")) a.error = new UnsatisfiedLinkError("fixture");
        finish(a, null); NativeAsr.Call next = entered(); check(Arrays.equals(next.samples, b), "error/null advances pending work");
        finish(next, "公子小哥音量小一点"); volume(1, -1); check(!busy(), "failure does not strand guard");
    }
    static void rejected() throws Exception {
        NativeAsr.Call a = start(); short[] b = pcm(22); seg(b);
        a.finish(null); workerIdle(); worker.shutdown(); Handler.drain();
        check(zero(a.samples) && zero(b) && !busy() && get("pendingDecode") == null, "rejected handoff clears PCM and guard");
        short[] c = pcm(33); seg(c); check(zero(c) && !busy(), "rejected fresh submit also cleans up");
    }
    static void bounded() throws Exception {
        seg(null); seg(new short[0]); short[] oversized = new short[96001]; Arrays.fill(oversized, (short)9);
        seg(oversized); check(zero(oversized) && !busy() && NativeAsr.calls.get() == 0, "input segment sample bound enforced");
        NativeAsr.Call a = start(); short[] b = new short[96000]; speech(b); seg(b); pending(b);
        Arrays.fill(oversized, (short)9); seg(oversized); check(zero(oversized), "oversize erased while busy"); pending(b);
        finish(a, null); NativeAsr.Call next = entered(); check(Arrays.equals(next.samples, b), "max-size pending segment admitted"); finish(next, null);
    }
    static void destroyPosted() throws Exception {
        NativeAsr.Call a = start(); short[] b = pcm(22); seg(b); a.finish(null); workerIdle();
        s.onDestroy(); check(worker.awaitTermination(2, TimeUnit.SECONDS), "worker closed with completion still queued");
        Handler.drain(); check(zero(b) && get("pendingDecode") == null && !busy(), "destroy with posted completion releases both slots");
        check(NativeAsr.closed.get() == 1 && NativeAsr.calls.get() == 1, "posted completion never starts another decode");
    }
    static void freshAfterStop() throws Exception {
        NativeAsr.Call a = start(); short[] b = pcm(22); seg(b); s.physicalStop();
        check(zero(b), "pre-stop waiting audio wiped"); Handler.advance(251);
        short[] c = pcm(33); seg(c); pending(c); finish(a, "公子小哥音量大一点");
        NativeAsr.Call next = entered(); check(Arrays.equals(next.samples, c), "fresh post-stop input survives old in-flight completion");
        finish(next, "公子小哥音量小一点"); volume(1, -1);
    }
    public static void main(String[] args) throws Exception {
        String mode = args[0]; CoreLifecycleHarness.setup(); s = CoreLifecycleHarness.service;
        worker = (ExecutorService)get("worker");
        try {
            if (mode.equals("capture-during-decode")) capture();
            else if (mode.equals("latest-pending")) latest();
            else if (mode.equals("slow-main")) slowMain();
            else if (mode.equals("echo-gates")) gates();
            else if (mode.equals("stop-pending") || mode.equals("disable-pending")
                    || mode.equals("disconnect-pending") || mode.equals("destroy-pending")) invalidate(mode);
            else if (mode.equals("stale-before-worker")) staleBeforeWorker();
            else if (mode.startsWith("decode-")) failure(mode);
            else if (mode.equals("pending-rejection")) rejected();
            else if (mode.equals("bounded-pcm")) bounded();
            else if (mode.equals("destroy-posted")) destroyPosted();
            else if (mode.equals("fresh-after-stop")) freshAfterStop();
            else throw new AssertionError(mode);
            check(NativeAsr.maxActive.get() <= 1, "native decode remains serialized");
        } finally {
            if (!mode.equals("pending-rejection")) s.onDestroy();
            else for (String pool : new String[]{"cloudPool", "decodePool", "sleepTimer"}) {
                Object executor = get(pool);
                if (executor instanceof ExecutorService) ((ExecutorService)executor).shutdownNow();
            }
            ((MicCapture)get("mic")).stop(); worker.shutdownNow();
            check(worker.awaitTermination(2, TimeUnit.SECONDS), "worker terminated");
            await(() -> AudioRecord.live.get() == 0, "all synthetic recorders released");
        }
        System.out.println("PASS " + mode);
    }
}
