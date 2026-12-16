package com.xiaobai.core;

import android.os.*;
import android.media.AudioRecord;
import com.xiaobai.module.*;
import java.lang.reflect.*;
import java.util.concurrent.*;

/** Latches/virtual time drive production code; no copied state transitions. */
public final class AsrTimingHarness {
    static CoreService s;
    static void check(boolean ok, String why) { AsrCaptureHarness.check(ok, why); }
    static long epoch() throws Exception {
        try { return (Long)CoreService.class.getMethod("captureEpoch").invoke(s); }
        catch (NoSuchMethodException e) { return 0; } // Old implementation's untagged entry.
    }
    static void submit(short[] pcm, long epoch, long at) throws Exception {
        try { CoreService.class.getMethod("segment", short[].class, long.class, long.class).invoke(s, pcm, epoch, at); }
        catch (NoSuchMethodException e) { AsrCaptureHarness.seg(pcm); }
    }
    static void late() throws Exception {
        final CountDownLatch held = new CountDownLatch(1), release = new CountDownLatch(1);
        final long captured = epoch();
        MicCapture mic = new MicCapture(new MicCapture.EpochListener() {
            public long captureEpoch() { return s.captureEpoch(); }
            public void duck(boolean b, long epoch) { s.duck(b, epoch); }
            public boolean suppressMic() { return s.suppressMic(); }
            public boolean mediaPlaying() { return s.mediaPlaying(); }
            public void segment(short[] pcm) { throw new AssertionError("physical capture used untagged entry"); }
            public void segment(short[] pcm, long captured, long at) {
                held.countDown();
                try { check(release.await(2, TimeUnit.SECONDS), "release late segment"); submit(pcm, captured, at); }
                catch(Exception e) { throw new AssertionError(e); }
            }
            public void duck(boolean b) { s.duck(b); }
            public void micStatus(boolean b) { }
        });
        mic.start();
        try {
            AsrCaptureHarness.utterance(6000, true);
            check(held.await(2, TimeUnit.SECONDS), "real VAD completion held before enqueue");
            s.physicalStop(); Handler.advance(251); release.countDown();
            NativeAsr.Call call = NativeAsr.entered.poll(200, TimeUnit.MILLISECONDS);
            if (call != null) call.finish(null);
            mic.stop(); AsrCaptureHarness.await(() -> AudioRecord.live.get() == 0, "late capture stopped");
            AsrCaptureHarness.workerIdle(); Handler.drain();
            check(NativeAsr.calls.get() == 0, "pre-stop VAD segment rejected after cooldown");
        } finally { release.countDown(); mic.stop(); }
    }
    static void weather() throws Exception {
        LocalRouter router = (LocalRouter)AsrCaptureHarness.get("router"); router.setWeatherModuleEnabled(true);
        s.text("公子小哥上海明天天气"); Handler.advance(251);
        long token = CoreLifecycleHarness.state.generation();
        check(CoreLifecycleHarness.controller.waitingForWeather(token), "weather waits before first speech");
        NativeAsr.Call a = AsrCaptureHarness.start(); short[] b = AsrCaptureHarness.pcm(22); AsrCaptureHarness.seg(b);
        CoreLifecycleHarness.controller.weatherResult(token, "上海明天晴。", 104);
        check(AsrCaptureHarness.zero(b), "first weather speech immediately wipes waiting PCM");
        check(!AsrCaptureHarness.zero(a.samples), "native owns active PCM until return");
        AsrCaptureHarness.finish(a, "公子小哥音量大一点"); AsrCaptureHarness.volume(0, 0);
        check(NativeAsr.calls.get() == 1, "weather speech blocks prior pending decode");
    }
    static void expiry() throws Exception {
        NativeAsr.Call a = AsrCaptureHarness.start(); short[] b = AsrCaptureHarness.pcm(22); AsrCaptureHarness.seg(b);
        Handler.advance(11999); check(!AsrCaptureHarness.zero(b), "pending retained before 12s limit");
        Handler.advance(1);
        check(AsrCaptureHarness.zero(b) && AsrCaptureHarness.get("pendingDecode") == null, "waiting PCM expires while native remains blocked");
        check(AsrCaptureHarness.busy() && !AsrCaptureHarness.zero(a.samples), "expiry preserves native ownership and slot");
        Handler.advance(8000); AsrCaptureHarness.finish(a, "公子小哥音量大一点"); AsrCaptureHarness.volume(0, 0);
    }
    static void fairness() throws Exception {
        NativeAsr.Call a = AsrCaptureHarness.start(); AsrCaptureHarness.seg(AsrCaptureHarness.pcm(22));
        AsrCaptureHarness.finish(a, "公子小哥音量大一点"); AsrCaptureHarness.volume(1, 1);
        check(NativeAsr.calls.get() == 1, "revision-changing valid result invalidates older pending input");
    }
    static void duck() throws Exception {
        long token = CoreLifecycleHarness.begin(true); CoreLifecycleHarness.event(token, LocalProtocol.STARTED);
        NativeAsr.Call a = AsrCaptureHarness.start(); s.duck(true); Handler.drain();
        AsrCaptureHarness.finish(a, null);
        Bundle last = CoreLifecycleHarness.audio.sent.get(CoreLifecycleHarness.audio.sent.size()-1);
        check(last.getInt("op") == LocalProtocol.DUCK && last.getBoolean("duck"), "next VAD utterance holds duck after previous ASR completes");
        s.duck(false); Handler.drain(); last = CoreLifecycleHarness.audio.sent.get(CoreLifecycleHarness.audio.sent.size()-1);
        check(!last.getBoolean("duck"), "final VAD owner releases idle duck");
    }
    static void readCancel() throws Exception {
        MicCapture mic = (MicCapture)AsrCaptureHarness.get("mic");
        AudioRecord.holdRead = 25; mic.start(); AsrCaptureHarness.utterance(6000, true);
        check(AudioRecord.holdEntered.await(2,TimeUnit.SECONDS), "read held with partial VAD speech");
        s.physicalStop(); Handler.advance(251); AudioRecord.holdRelease.countDown();
        AsrCaptureHarness.await(() -> AudioRecord.reads.get() >= 44, "remaining pre-stop tail drained");
        NativeAsr.Call stale = NativeAsr.entered.poll(100,TimeUnit.MILLISECONDS);
        if(stale != null) stale.finish(null);
        check(stale == null, "cross-epoch partial VAD is reset before old tail");
        AsrCaptureHarness.utterance(7000, true);
        NativeAsr.Call fresh = AsrCaptureHarness.entered(); AsrCaptureHarness.finish(fresh, "公子小哥音量小一点");
        AsrCaptureHarness.volume(1,-1); mic.stop();
        AsrCaptureHarness.await(() -> AudioRecord.live.get()==0, "recorder released");
    }
    static void age(String mode) throws Exception {
        if(mode.equals("worker-age")) {
            CountDownLatch held=new CountDownLatch(1), release=new CountDownLatch(1);
            AsrCaptureHarness.worker.execute(() -> {held.countDown();try{release.await();}catch(InterruptedException e){}});
            check(held.await(2,TimeUnit.SECONDS), "worker parked"); short[] a=AsrCaptureHarness.pcm(11); AsrCaptureHarness.seg(a);
            Handler.advance(12000); release.countDown();
            NativeAsr.Call expired=NativeAsr.entered.poll(100,TimeUnit.MILLISECONDS); if(expired!=null) expired.finish(null);
            AsrCaptureHarness.workerIdle(); Handler.drain();
            check(NativeAsr.calls.get()==0 && AsrCaptureHarness.zero(a) && !AsrCaptureHarness.busy(), "worker rechecks full queue age");
        } else if(mode.equals("handoff-age")) {
            NativeAsr.Call a=AsrCaptureHarness.start(); a.finish(null); AsrCaptureHarness.workerIdle();
            short[] b=AsrCaptureHarness.pcm(22); AsrCaptureHarness.seg(b);
            SystemClock.time+=12000; Handler.drain(); AsrCaptureHarness.workerIdle(); Handler.drain();
            check(NativeAsr.calls.get()==1 && AsrCaptureHarness.zero(b), "handoff rejects expired PCM even ahead of expiry callback");
        } else if(mode.equals("pending-replacement-age")) {
            NativeAsr.Call a=AsrCaptureHarness.start(); short[] b=AsrCaptureHarness.pcm(22); AsrCaptureHarness.seg(b);
            Handler.advance(11000); short[] c=AsrCaptureHarness.pcm(33); AsrCaptureHarness.seg(c);
            Handler.advance(1000); check(AsrCaptureHarness.zero(b) && !AsrCaptureHarness.zero(c), "old timer leaves replacement intact");
            Handler.advance(11000); check(AsrCaptureHarness.zero(c), "replacement has its own finite deadline");
            AsrCaptureHarness.finish(a,null);
        } else if(mode.equals("input-age")) {
            short[] old=AsrCaptureHarness.pcm(22), future=AsrCaptureHarness.pcm(33);
            SystemClock.time+=13000; submit(old,epoch(),SystemClock.time-12000); submit(future,epoch(),SystemClock.time+1);
            check(AsrCaptureHarness.zero(old) && AsrCaptureHarness.zero(future) && NativeAsr.calls.get()==0, "ingress rejects old and future timestamps");
        } else {
            NativeAsr.Call a=AsrCaptureHarness.start(); a.finish("公子小哥音量大一点"); AsrCaptureHarness.workerIdle();
            SystemClock.time+=mode.equals("result-age-boundary")?19999:20000; Handler.drain();
            AsrCaptureHarness.volume(mode.equals("result-age-boundary")?1:0,1);
            check(!AsrCaptureHarness.busy(), "result expiry releases completed slot");
        }
    }
    static void progress(String mode) throws Exception {
        if(mode.equals("continuous-results")) {
            for(int i=0;i<12;i++) {
                NativeAsr.Call a=AsrCaptureHarness.start(); AsrCaptureHarness.seg(AsrCaptureHarness.pcm(22));
                AsrCaptureHarness.finish(a,"公子小哥音量大一点");
                if(i<5) AsrCaptureHarness.volume(i+1,1);
                else {
                    AsrCaptureHarness.volume(5,0);
                    check(((Integer)AsrCaptureHarness.get("volumeEstimate"))==15,"volume clamps at 15 without extra hardware request");
                }
            }
            check(NativeAsr.calls.get()==12,"continuous pending never starves completed valid commands");
        } else if(mode.equals("ignored-result-handoff")) {
            NativeAsr.Call a=AsrCaptureHarness.start(); short[] b=AsrCaptureHarness.pcm(22); AsrCaptureHarness.seg(b);
            AsrCaptureHarness.finish(a,"无意义背景词"); NativeAsr.Call next=AsrCaptureHarness.entered();
            check(java.util.Arrays.equals(next.samples,b),"ignored nonempty result still hands off waiting speech"); AsrCaptureHarness.finish(next,"公子小哥音量小一点");
            AsrCaptureHarness.volume(1,-1);
        } else {
            java.io.File f=new java.io.File(s.getFilesDir(),"content/prompts/zaine.mp3"); f.getParentFile().mkdirs();
            java.nio.file.Files.write(f.toPath(),new byte[]{1,2});
            NativeAsr.Call a=AsrCaptureHarness.start(); short[] b=AsrCaptureHarness.pcm(22); AsrCaptureHarness.seg(b);
            long rev=CoreLifecycleHarness.controller.revision();
            AsrCaptureHarness.finish(a,mode.equals("stop-fairness")?"公子小哥停止":"公子小哥");
            check(CoreLifecycleHarness.controller.revision()>rev && AsrCaptureHarness.zero(b),"stop/wake routed before unrecognized pending noise");
            if(mode.equals("wake-fairness")) {
                boolean played=false; for(Bundle request:CoreLifecycleHarness.audio.sent) if(request.getInt("op")==LocalProtocol.PLAY) played=true;
                check(played,"wake starts cached response");
            }
        }
    }
    static void realDuck() throws Exception {
        long token=CoreLifecycleHarness.begin(true); CoreLifecycleHarness.event(token,LocalProtocol.STARTED);
        NativeAsr.Call a=AsrCaptureHarness.start(); MicCapture mic=(MicCapture)AsrCaptureHarness.get("mic");
        AudioRecord.holdRead=21; mic.start(); AsrCaptureHarness.feed(200,10); AsrCaptureHarness.feed(6000,10); AsrCaptureHarness.feed(200,1);
        check(AudioRecord.holdEntered.await(2,TimeUnit.SECONDS),"B talking in real VAD"); Handler.drain();
        AsrCaptureHarness.finish(a,null);
        Bundle last=CoreLifecycleHarness.audio.sent.get(CoreLifecycleHarness.audio.sent.size()-1);
        check(last.getBoolean("duck"),"real partial B keeps duck after A empty result");
        AsrCaptureHarness.feed(200,23); AudioRecord.holdRelease.countDown(); NativeAsr.Call b=AsrCaptureHarness.entered();
        AsrCaptureHarness.finish(b,null); mic.stop(); AsrCaptureHarness.await(()->AudioRecord.live.get()==0,"mic exit"); Handler.drain();
        last=CoreLifecycleHarness.audio.sent.get(CoreLifecycleHarness.audio.sent.size()-1);
        check(!last.getBoolean("duck"),"B completion and VAD release restore media");
    }
    static void oldDuck() throws Exception {
        long token=CoreLifecycleHarness.begin(true); CoreLifecycleHarness.event(token,LocalProtocol.STARTED);
        long old=epoch(); s.duck(true,old); s.physicalStop(); Handler.advance(251);
        token=CoreLifecycleHarness.begin(true); CoreLifecycleHarness.event(token,LocalProtocol.STARTED);
        s.duck(true,epoch()); Handler.drain(); s.duck(false,old); Handler.drain();
        Bundle last=CoreLifecycleHarness.audio.sent.get(CoreLifecycleHarness.audio.sent.size()-1);
        check(last.getBoolean("duck"),"old epoch release leaves new media duck owner intact");
        s.duck(false,epoch()); Handler.drain();
    }
    static void weatherLate() throws Exception {
        LocalRouter router=(LocalRouter)AsrCaptureHarness.get("router"); router.setWeatherModuleEnabled(true);
        s.text("公子小哥上海明天天气"); Handler.advance(251);
        long token=CoreLifecycleHarness.state.generation(), old=epoch();
        NativeAsr.Call a=AsrCaptureHarness.start(); short[] b=AsrCaptureHarness.pcm(22); AsrCaptureHarness.seg(b);
        CoreLifecycleHarness.controller.weatherResult(token,"上海明天晴。",104);
        CoreLifecycleHarness.event(token,LocalProtocol.STARTED); CoreLifecycleHarness.event(token,LocalProtocol.COMPLETED); Handler.advance(251);
        AsrCaptureHarness.finish(a,"公子小哥音量大一点"); AsrCaptureHarness.volume(0,0);
        check(AsrCaptureHarness.zero(b) && epoch()!=old,"speech epoch survives cooldown after output completion");
        Handler.advance(650); // step past the 900 ms self-audio tail before the next spoken command
        NativeAsr.Call next=AsrCaptureHarness.start(); AsrCaptureHarness.finish(next,"公子小哥音量小一点"); AsrCaptureHarness.volume(1,-1);
    }
    static void lockOrder() throws Exception {
        NativeAsr.Call a=AsrCaptureHarness.start(); a.finish(null); AsrCaptureHarness.workerIdle();
        Field f=Handler.class.getDeclaredField("ITEMS"); f.setAccessible(true);
        Runnable completion=null;
        for(Object item:(java.util.List<?>)f.get(null)) {
            Field r=item.getClass().getDeclaredField("r"); r.setAccessible(true); Runnable candidate=(Runnable)r.get(item);
            if(candidate.getClass().getName().endsWith("$Decoded")) completion=candidate;
        }
        check(completion!=null,"queued real completion located"); final Runnable callback=completion;
        CountDownLatch holding=new CountDownLatch(1),cancel=new CountDownLatch(1),done=new CountDownLatch(1);
        Thread controllerThread=new Thread(()->{synchronized(CoreLifecycleHarness.controller){holding.countDown();try{cancel.await();}catch(InterruptedException e){}s.cancelOutput();}done.countDown();});
        Thread mainThread=new Thread(()->callback.run()); controllerThread.setDaemon(true); mainThread.setDaemon(true);
        controllerThread.start(); check(holding.await(2,TimeUnit.SECONDS),"controller lock held"); mainThread.start();
        AsrCaptureHarness.await(()->mainThread.getState()==Thread.State.BLOCKED,"completion awaiting controller");
        cancel.countDown(); boolean finished=done.await(1,TimeUnit.SECONDS); mainThread.join(1000);
        if(!finished || mainThread.isAlive()) { System.err.println("ASSERT lock-order controller-service deadlock"); System.exit(3); }
        ((Handler)AsrCaptureHarness.get("main")).removeCallbacks(callback);
    }
    public static void main(String[] args) throws Exception {
        CoreLifecycleHarness.setup(); s = CoreLifecycleHarness.service; AsrCaptureHarness.s = s;
        AsrCaptureHarness.worker = (ExecutorService)AsrCaptureHarness.get("worker");
        try {
            if(args[0].equals("late-pre-stop")) late();
            else if(args[0].equals("weather-first-speech")) weather();
            else if(args[0].equals("pending-expiry")) expiry();
            else if(args[0].equals("result-fairness")) fairness();
            else if(args[0].equals("vad-duck-owner")) duck();
            else if(args[0].equals("weather-after-cooldown")) weatherLate();
            else if(args[0].equals("lock-order")) lockOrder();
            else if(args[0].equals("read-cancel")) readCancel();
            else if(args[0].contains("age")) age(args[0]);
            else if(args[0].equals("real-vad-duck")) realDuck();
            else if(args[0].equals("old-epoch-duck")) oldDuck();
            else progress(args[0]);
            check(NativeAsr.maxActive.get()<=1,"single native decode");
        } finally {
            for(NativeAsr.Call c : NativeAsr.entered) c.finish(null);
            AudioRecord.holdRelease.countDown();
            ((MicCapture)AsrCaptureHarness.get("mic")).stop();
            s.onDestroy(); AsrCaptureHarness.worker.shutdownNow();
            check(AsrCaptureHarness.worker.awaitTermination(2,TimeUnit.SECONDS), "worker cleanup");
        }
        System.out.println("PASS " + args[0]);
    }
}
