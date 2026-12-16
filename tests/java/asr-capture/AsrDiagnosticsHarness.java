package com.xiaobai.core;

import android.os.*;
import android.util.Log;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;

/** Numeric observations with virtual clocks; production admission/routing intact. */
public final class AsrDiagnosticsHarness {
    static void check(boolean ok, String why) { AsrCaptureHarness.check(ok, why); }
    static long[] values(String text, String key) {
        for (String item : text.split(" ")) if (item.startsWith(key + "=")) {
            String[] parts = item.substring(key.length() + 1).split(",");
            long[] result = new long[parts.length];
            for (int i = 0; i < parts.length; i++) result[i] = Long.parseLong(parts[i]);
            return result;
        }
        throw new AssertionError("missing " + key);
    }
    static long sum(String text, String key) { long n = 0; for (long v : values(text,key)) n += v; return n; }
    static void bucket(String text, String key, int index, long count) {
        check(values(text,key)[index] == count, key + " bucket=" + index + " count=" + count + ": " + text);
    }
    static AsrDiagnostics diagnostics() throws Exception { return (AsrDiagnostics)AsrCaptureHarness.get("asrDiagnostics"); }
    static String snapshot() throws Exception { return diagnostics().snapshot(); }
    static void shape(String text) {
        String[] parts = text.split(" ");
        String[] keys = {"v", "cap", "queue", "called_skipped_error", "delivered", "discarded", "cpu_missing",
                "audio_ms", "wait_ms", "decode_ms", "decode_cpu_ms", "worker_ms", "main_ms", "age_ms", "rtf_x100"};
        check(parts.length == keys.length + 1 && parts[0].equals("ASR_DIAG"), "fixed schema");
        for (int i = 0; i < keys.length; i++)
            check(parts[i+1].matches(keys[i] + "=[0-9]+(,[0-9]+)*"), "numeric allowlist " + keys[i]);
        check(text.length() < 2048, "bounded log bytes");
    }
    static void unit(String mode) throws Exception {
        final AsrDiagnostics d = new AsrDiagnostics(1000);
        if (mode.equals("buckets")) {
            long[] bounds = {10,50,100,250,500,1000,2000,4000,6000,8000,9000,10000,12000,20000,60000};
            for (long bound : bounds) d.worker(16000, bound, bound, bound, bound, AsrDiagnostics.CALLED);
            d.worker(16000, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, AsrDiagnostics.ERROR);
            for (int i = 0; i <= bounds.length; i++) bucket(d.snapshot(), "decode_ms", i, 1);
            d.worker(16000, -1, -1, -1, -1, AsrDiagnostics.SKIPPED);
            check(sum(d.snapshot(),"decode_ms") == 16 && sum(d.snapshot(),"worker_ms") == 16, "invalid and skipped excluded");
            check(AsrDiagnostics.duration(8,7) == -1 && AsrDiagnostics.duration(-1,7) == -1
                    && AsrDiagnostics.duration(0,Long.MAX_VALUE) == Long.MAX_VALUE, "clock boundary math");
            AsrDiagnostics rtf = new AsrDiagnostics(0);
            rtf.worker(16000,0,9000,6000,9000,AsrDiagnostics.CALLED);
            bucket(rtf.snapshot(),"rtf_x100",6,1);
            rtf.worker(128000,0,Long.MAX_VALUE,0,Long.MAX_VALUE,AsrDiagnostics.CALLED);
            bucket(rtf.snapshot(),"rtf_x100",7,1);
            AsrDiagnostics edges = new AsrDiagnostics(0);
            edges.worker(16000,0,1000,0,1000,AsrDiagnostics.CALLED);
            edges.worker(16000,0,1001,0,1001,AsrDiagnostics.CALLED);
            bucket(edges.snapshot(),"rtf_x100",2,1); bucket(edges.snapshot(),"rtf_x100",3,1);
            shape(d.snapshot());
        } else if (mode.equals("rate-limit")) {
            check(d.poll(60999) == null, "no early summary");
            shape(d.poll(61000));
            check(d.poll(61000) == null && d.poll(120999) == null, "one summary per minute");
            check(d.poll(500) == null, "backwards clock emits nothing");
            shape(d.poll(121000));
        } else if (mode.equals("saturation")) {
            for (Field f : AsrDiagnostics.class.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getName().equals("lastLogAt")) continue;
                f.setAccessible(true);
                if (f.getType() == long.class) f.setLong(d, AsrDiagnostics.LIMIT);
                else if (f.getType() == long[].class) Arrays.fill((long[])f.get(d), AsrDiagnostics.LIMIT);
                else if (f.getType() == long[][].class)
                    for (long[] a : (long[][])f.get(d)) Arrays.fill(a, AsrDiagnostics.LIMIT);
                else throw new AssertionError("unexpected retained type " + f.getType());
            }
            d.worker(96000,1,9000,8000,9001,AsrDiagnostics.CALLED);
            d.worker(96000,1,9000,-1,9001,AsrDiagnostics.ERROR);
            d.completion(1,10000,true); d.completion(1,10000,false);
            d.queue(Long.MAX_VALUE,Long.MAX_VALUE,Long.MAX_VALUE,Long.MAX_VALUE,Long.MAX_VALUE);
            String snapshot = d.snapshot(); shape(snapshot);
            for (String part : snapshot.substring(snapshot.indexOf("queue=")).split(" "))
                for (long n : values(snapshot,part.substring(0,part.indexOf('='))))
                    check(n == AsrDiagnostics.LIMIT, "counter saturated without wrapping");
        } else if (mode.equals("concurrent")) {
            ExecutorService pool = Executors.newFixedThreadPool(4);
            try {
                List<Future<?>> futures = new ArrayList<Future<?>>();
                for (int i = 0; i < 4; i++) futures.add(pool.submit(() -> {
                    for (int k = 0; k < 5000; k++) {
                        d.worker(16000,0,9000,6000,9000,AsrDiagnostics.CALLED);
                        d.completion(1,9001,true);
                        if (k % 100 == 0) shape(d.snapshot());
                    }
                }));
                for (Future<?> f : futures) f.get(5,TimeUnit.SECONDS);
            } finally { pool.shutdownNow(); }
            bucket(d.snapshot(),"decode_ms",10,20000);
            check(values(d.snapshot(),"delivered")[0] == 20000, "concurrent counts intact");
        } else throw new AssertionError(mode);
    }
    static void integration(String mode) throws Exception {
        CoreService s = AsrCaptureHarness.s;
        if (mode.equals("phases")) {
            CountDownLatch held = new CountDownLatch(1), release = new CountDownLatch(1);
            AsrCaptureHarness.worker.execute(() -> { held.countDown(); try {release.await();} catch (InterruptedException e) {Thread.currentThread().interrupt();} });
            check(held.await(2,TimeUnit.SECONDS), "worker parked");
            short[] pcm = new short[16000]; Arrays.fill(pcm,(short)4444); AsrCaptureHarness.seg(pcm);
            SystemClock.time += 200; release.countDown();
            NativeAsr.Call call = AsrCaptureHarness.entered();
            SystemClock.time += 9000; SystemClock.cpu += 6000;
            call.finish("公子小哥音量大一点"); AsrCaptureHarness.workerIdle();
            String a = snapshot(); bucket(a,"wait_ms",3,1); bucket(a,"decode_ms",10,1);
            bucket(a,"decode_cpu_ms",8,1); bucket(a,"worker_ms",10,1);
            bucket(a,"audio_ms",5,1); bucket(a,"rtf_x100",6,1);
            check(sum(a,"main_ms")==0 && AsrCaptureHarness.zero(pcm), "worker stats before main; PCM cleared");
            SystemClock.time += 700; Handler.drain(); AsrCaptureHarness.volume(1,1);
            a=snapshot(); bucket(a,"main_ms",5,1); bucket(a,"age_ms",11,1);
            check(values(a,"delivered")[0]==1, "delivered gate count");
        } else if (mode.equals("cancelled")) {
            NativeAsr.Call a=AsrCaptureHarness.start(); short[] pending=AsrCaptureHarness.pcm(22); AsrCaptureHarness.seg(pending);
            s.physicalStop(); SystemClock.time += 9000; SystemClock.cpu += 5000;
            check(AsrCaptureHarness.zero(pending) && !AsrCaptureHarness.zero(a.samples), "unchanged cancellation ownership");
            AsrCaptureHarness.finish(a,"公子小哥音量大一点"); AsrCaptureHarness.volume(0,0);
            bucket(snapshot(),"decode_ms",10,1); check(values(snapshot(),"discarded")[0]==1,"stale result observed, not routed");
        } else if (mode.equals("skipped")) {
            AsrCaptureHarness.staleBeforeWorker();
            bucket(snapshot(),"called_skipped_error",1,1);
            check(sum(snapshot(),"decode_ms")==0,"skipped task is not zero-ms native decode");
        } else if (mode.equals("error") || mode.equals("null") || mode.equals("cpu-failure")) {
            SystemClock.cpuError=mode.equals("cpu-failure");
            NativeAsr.Call a=AsrCaptureHarness.start();
            if(mode.equals("error")) a.error=new IllegalStateException("PRIVATE_ERROR_SENTINEL");
            SystemClock.time += 9000; AsrCaptureHarness.finish(a,null);
            bucket(snapshot(),"decode_ms",10,1);
            bucket(snapshot(),"called_skipped_error",mode.equals("error")?2:0,1);
            if(mode.equals("cpu-failure")) check(sum(snapshot(),"decode_cpu_ms")==0 && values(snapshot(),"cpu_missing")[0]==1,"CPU failure isolated");
            check(!AsrCaptureHarness.busy(),"guard released");
        } else if (mode.equals("logs")) {
            Log.first=s; Log.second=CoreLifecycleHarness.controller;
            for(int i=0;i<8;i++) {
                NativeAsr.Call a=AsrCaptureHarness.start(); SystemClock.time+=9000;
                AsrCaptureHarness.finish(a,"PRIVATE_TRANSCRIPT_SENTINEL");
            }
            int count=0;
            for(String line:Log.lines) {
                if(line.startsWith("ASR_DIAG")) {shape(line);count++;check(!line.contains("PRIVATE_TRANSCRIPT_SENTINEL"),"diagnostics do not log transcript");}
                check(!line.startsWith("ASR_QUEUE"),"old per-result log removed");
                if(line.startsWith("ASR_HEARD")||line.startsWith("ASR_STAGES"))
                    check(!line.contains("PRIVATE_TRANSCRIPT_SENTINEL"),"diagnostics do not log transcript");
            }
            check(count==1,"eight nine-second decodes produce one summary");
        } else if(mode.equals("destroyed")) {
            NativeAsr.Call a=AsrCaptureHarness.start(); s.onDestroy(); SystemClock.time+=9000;
            a.finish(null); check(AsrCaptureHarness.worker.awaitTermination(2,TimeUnit.SECONDS),"close after JNI");
            bucket(snapshot(),"decode_ms",10,1);
            check(sum(snapshot(),"main_ms")==0 && NativeAsr.closed.get()==1,"worker observation survives removed callback without changing close");
        } else throw new AssertionError(mode);
        shape(snapshot());
        check(NativeAsr.maxActive.get()<=1,"serialized native unchanged");
    }
    public static void main(String[] args) throws Exception {
        String mode=args[0];
        if(Arrays.asList("buckets","rate-limit","saturation","concurrent").contains(mode)) unit(mode);
        else {
            CoreLifecycleHarness.setup(); AsrCaptureHarness.s=CoreLifecycleHarness.service;
            AsrCaptureHarness.worker=(ExecutorService)AsrCaptureHarness.get("worker");
            try { integration(mode); }
            finally {
                AsrCaptureHarness.s.onDestroy(); AsrCaptureHarness.worker.shutdownNow();
                check(AsrCaptureHarness.worker.awaitTermination(2,TimeUnit.SECONDS),"worker exits");
            }
        }
        System.out.println("PASS " + mode);
    }
}
