package com.xiaobai.core;

import android.os.*;
import android.media.AudioRecord;
import com.xiaobai.module.*;
import java.lang.reflect.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Framework transport is doubled; every orchestration/state method is production. */
public final class CoreLifecycleHarness {
    static CoreService service;
    static CoreState state;
    static CoreController controller;
    static ModuleClient audio;
    static void check(boolean ok, String reason) { if (!ok) throw new AssertionError(reason); }
    static Field field(String name) throws Exception {
        Field f = CoreService.class.getDeclaredField(name); f.setAccessible(true); return f;
    }
    static void set(String name, Object value) throws Exception { field(name).set(service, value); }
    static Object get(String name) throws Exception { return field(name).get(service); }
    static Object construct(String name, Class<?>[] types, Object... args) throws Exception {
        Constructor<?> c = Class.forName("com.xiaobai.core.CoreService$" + name).getDeclaredConstructor(types);
        c.setAccessible(true); return c.newInstance(args);
    }
    static Runnable task(String name, Class<?>[] types, Object... args) throws Exception {
        return (Runnable)construct(name, types, args);
    }
    static void connectModules() throws Exception {
        Method method = CoreService.class.getDeclaredMethod("connectModules");
        method.setAccessible(true); method.invoke(service);
        audio = (ModuleClient)get("audio");
    }
    static void setup() throws Exception {
        service = new CoreService(); state = (CoreState)get("state");
        LocalRouter router = (LocalRouter)get("router");
        router.setMusicTitles(new String[]{"小星星", "两只老虎"}, new String[]{"music/twinkle.mp3", "music/two_tigers.mp3"});
        controller = new CoreController(router, state, service); set("controller", controller);
        set("mic", new MicCapture(service));
        // Use production connection setup so callback epochs match the owner.
        // Keep initialization/JNI out of this focused host harness.
        connectModules();
        set("ready", true); set("audioReady", true); set("enabled", true);
        set("wakeLock", new PowerManager.WakeLock());
        set("asr", new NativeAsr("fixture"));
        AssetStore store = new AssetStore(new java.io.File(service.getFilesDir(), "content")); set("content", store);
        java.io.File prompt = store.resolve("prompts/voice_unavailable.mp3"); prompt.getParentFile().mkdirs();
        java.nio.file.Files.write(prompt.toPath(), new byte[]{1,2,3,4});
    }
    static long begin(boolean media) throws Exception {
        long token = state.begin(SystemClock.time, true);
        Method m = CoreService.class.getDeclaredMethod("expectOutput", long.class, boolean.class, long.class);
        m.setAccessible(true); m.invoke(service, token, media, 10000L); return token;
    }
    static final int AUDIO_CAPS = LocalProtocol.CAP_PLAY | LocalProtocol.CAP_SPEAK;
    static void event(ModuleClient client, long token, int kind) {
        Bundle b = new Bundle(); b.putLong("generation", token); b.putInt("state", kind); b.putInt("op", LocalProtocol.SPEAK);
        client.listener.event(b);
    }
    static void event(long token, int kind) { event(audio, token, kind); }
    static void disconnect() {
        audio.connected = false; audio.listener.unavailable("provider_died"); Handler.drain();
    }
    static void connectionCase(String mode) throws Exception {
        if (mode.equals("core-stale-connected")) {
            ModuleClient old = audio; ModuleClient oldHardware = (ModuleClient)get("hardware");
            connectModules(); set("enabled", false); set("reconnectAttempts", 3);
            String status = (String)get("lastStatus");
            check(old.closed && oldHardware.closed, "replacement closes both previous transports");
            old.listener.connected(AUDIO_CAPS);
            check(!service.ready() && (Integer)get("reconnectAttempts") == 3, "old connected cannot revive readiness or reset retry budget");
            check(status.equals(get("lastStatus")), "old connected leaves status unchanged");
            audio.listener.connected(AUDIO_CAPS);
            check(service.ready() && (Integer)get("reconnectAttempts") == 0, "current connected restores readiness and resets budget");
        } else if (mode.equals("core-stale-event")) {
            ModuleClient old = audio; connectModules(); set("audioReady", true);
            long token = begin(false); Object deadline = get("outputDeadline");
            ModuleClient hardware = (ModuleClient)get("hardware");
            event(old, token, LocalProtocol.STARTED); event(old, token, LocalProtocol.FAILED);
            event(old, token, LocalProtocol.REJECTED); event(old, token, LocalProtocol.COMPLETED);
            check(state.generation() == token && (Boolean)get("outputPending"), "old events leave current output pending");
            check(get("outputDeadline") == deadline && audio.sent.isEmpty() && hardware.sent.isEmpty(), "old events produce no deadline, audio or scene effects");
            event(token, LocalProtocol.STARTED);
            check(!(Boolean)get("outputPending") && get("outputDeadline") == null && !hardware.sent.isEmpty(), "current start still consumes the deadline and sends scene");
            event(token, LocalProtocol.COMPLETED);
            check((Long)get("outputToken") == 0L, "current completion still terminates output");
        } else if (mode.equals("core-stale-loss")) {
            audio.connected = false; audio.listener.unavailable("old_provider_died");
            connectModules(); audio.connected = false; set("audioReady", true);
            PowerManager.WakeLock lock = (PowerManager.WakeLock)get("wakeLock"); lock.acquire();
            long revision = controller.revision(); String status = (String)get("lastStatus");
            Handler.drain();
            check(lock.isHeld() && controller.revision() == revision && service.ready(), "queued old loss leaves current lifecycle intact even if transport is not ready");
            check(get("reconnectTask") == null && status.equals(get("lastStatus")), "queued old loss schedules nothing and leaves status unchanged");
            audio.listener.unavailable("current_provider_died"); Handler.drain();
            check(!lock.isHeld() && controller.revision() > revision && !service.ready(), "current loss still stops capture and invalidates decode");
            check(get("reconnectTask") != null, "current loss starts recovery");
        } else if (mode.equals("core-reconnect-backoff")) {
            long[] delays = {1000, 2000, 4000, 8000, 16000};
            for (int i = 0; i < delays.length; i++) {
                ModuleClient old = audio; ModuleClient oldHardware = (ModuleClient)get("hardware");
                int epoch = (Integer)get("connectionEpoch"); disconnect();
                Object pending = get("reconnectTask");
                check(pending != null && (Integer)get("reconnectAttempts") == i + 1, "one retry scheduled per failed connection");
                audio.listener.unavailable("duplicate_loss"); Handler.drain();
                check(get("reconnectTask") == pending && (Integer)get("reconnectAttempts") == i + 1, "duplicate loss preserves retry task and budget");
                Handler.advance(delays[i] - 1);
                check(get("audio") == old && !old.closed, "retry respects full backoff delay");
                Handler.advance(1); audio = (ModuleClient)get("audio");
                check(audio != old && old.closed && oldHardware.closed, "retry replaces and closes both old transports");
                check((Integer)get("connectionEpoch") == epoch + 1 && get("reconnectTask") == null, "retry advances epoch once and clears slot");
            }
            disconnect(); ModuleClient last = audio; int epoch = (Integer)get("connectionEpoch");
            check(get("reconnectTask") == null && (Integer)get("reconnectAttempts") == 5, "five-attempt budget exhausted");
            Handler.advance(60000);
            check(get("audio") == last && (Integer)get("connectionEpoch") == epoch, "no unbounded retry after budget exhaustion");
        } else if (mode.equals("core-reconnect-success")) {
            set("enabled", false); disconnect(); Handler.advance(1000); audio = (ModuleClient)get("audio");
            set("reconnectAttempts", 4); audio.listener.connected(AUDIO_CAPS);
            check(service.ready() && (Integer)get("reconnectAttempts") == 0, "successful connection resets retry budget");
            check(!service.listening() && !((PowerManager.WakeLock)get("wakeLock")).isHeld() && AudioRecord.created.get() == 0, "reconnect preserves disabled listening and does not open recorder");
            disconnect(); ModuleClient old = audio;
            Handler.advance(999); check(get("audio") == old, "fresh retry starts at one second");
            Handler.advance(1); audio = (ModuleClient)get("audio");
            check(audio != old && (Integer)get("reconnectAttempts") == 1, "reset budget is reusable");
        } else if (mode.equals("core-reconnect-destroy")) {
            disconnect(); Runnable pending = (Runnable)get("reconnectTask");
            check(pending != null, "destroy scenario starts with a scheduled retry");
            int epoch = (Integer)get("connectionEpoch"); ModuleClient old = audio;
            service.onDestroy(); service.onDestroy(); Handler.advance(60000);
            // Also exercise a task/callback already dequeued when shutdown began.
            pending.run(); old.listener.connected(AUDIO_CAPS);
            old.listener.unavailable("late_loss"); event(old, state.generation(), LocalProtocol.STARTED); Handler.drain();
            check(get("audio") == old && old.closed && (Integer)get("connectionEpoch") == epoch, "destroy prevents delayed task and callback reconnection");
            check(!service.ready() && !service.listening() && get("reconnectTask") == null, "destroyed service stays stopped");
            check(!((PowerManager.WakeLock)get("wakeLock")).isHeld() && AudioRecord.created.get() == 0, "late callbacks acquire no wake lock or microphone");
        } else if (mode.equals("core-connected-capabilities")) {
            set("enabled", false);
            for (int caps : new int[]{0, LocalProtocol.CAP_PLAY, LocalProtocol.CAP_SPEAK}) {
                audio.listener.connected(caps); check(!service.ready(), "partial audio capabilities keep service unready");
            }
            audio.listener.connected(AUDIO_CAPS); check(service.ready(), "both playback and speech capabilities required");
            check(AudioRecord.created.get() == 0 && !service.listening(), "capability notification respects listening setting");
        } else throw new AssertionError("unknown connection case " + mode);
    }
    static void micRestart() throws Exception {
        MicCapture mic = new MicCapture(new MicCapture.Listener() {
            public boolean suppressMic(){return true;} public boolean mediaPlaying(){return false;}
            public void segment(short[] s){throw new AssertionError("stale segment");}
            public void duck(boolean value){} public void micStatus(boolean available){}
        });
        mic.start(); check(AudioRecord.entered.await(2, TimeUnit.SECONDS), "first recorder blocked in read");
        mic.stop(); mic.start();
        AudioRecord.releaseRead.countDown();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (AudioRecord.created.get() < 2 && System.nanoTime() < deadline) Thread.yield();
        mic.stop();
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (AudioRecord.live.get() != 0 && System.nanoTime() < deadline) Thread.yield();
        check(AudioRecord.created.get() == 2, "restart after old worker termination");
        check(AudioRecord.maxLive.get() == 1, "exclusive recorder across rapid stop/start");
        check(AudioRecord.live.get() == 0, "final recorder released");
    }
    static final class Ports implements CoreController.Port {
        String file; long token; int plays;
        public void cancelOutput(){} public void cancelOutput(boolean keepMedia){} public void play(String f,boolean media,long t){file=f;token=t;plays++;}
        public void synthesize(String text,long t){token=t;} public void pause(){} public void resume(){}
        public void volume(int d,long r){} public void volumeSet(int target,long r){} public void show(int f,String s){} public void motion(int f,String c,String s){}
    }
    public static void main(String[] args) throws Exception {
        String mode = args[0];
        if (mode.equals("mic-restart")) { micRestart(); System.out.println("PASS " + mode); return; }
        setup();
        try {
            if (mode.equals("core-stale-connected") || mode.equals("core-stale-event")
                    || mode.equals("core-stale-loss") || mode.startsWith("core-reconnect-")
                    || mode.equals("core-connected-capabilities")) {
                connectionCase(mode);
            } else if (mode.equals("core-pause") || mode.equals("core-duplicate-start")) {
                long token = begin(false); event(token, LocalProtocol.STARTED);
                controller.accept("公子小哥暂停", controller.revision(), SystemClock.time, 0, 50);
                Handler.advance(300);
                if (mode.equals("core-duplicate-start")) event(token, LocalProtocol.STARTED);
                check(state.paused(), "duplicate start preserves pause");
                check(!service.suppressMic(), "paused speech releases mic after echo cooldown");
            } else if (mode.equals("core-destroy")) {
                begin(true); ((PowerManager.WakeLock)get("wakeLock")).acquire();
                service.onDestroy(); service.onDestroy();
                check(audio.order.indexOf("send:" + LocalProtocol.STOP) >= 0, "destroy sends remote stop");
                check(audio.order.indexOf("send:" + LocalProtocol.STOP) < audio.order.indexOf("close"), "stop precedes transport close");
                check(!((PowerManager.WakeLock)get("wakeLock")).isHeld(), "destroy releases wake lock");
            } else if (mode.equals("core-disconnect")) {
                long rev = controller.revision(); ((PowerManager.WakeLock)get("wakeLock")).acquire();
                audio.connected = false; audio.listener.unavailable("provider_died"); Handler.drain();
                check(!((PowerManager.WakeLock)get("wakeLock")).isHeld(), "disconnect releases idle wake lock");
                check(controller.revision() > rev, "disconnect invalidates in-flight decode even without output");
            } else if (mode.equals("core-stale-duck")) {
                begin(true); service.duck(true); begin(true); Handler.drain();
                check(audio.sent.isEmpty(), "queued old duck never touches new output");
            } else if (mode.equals("core-decode-rejection")) {
                ((ExecutorService)get("worker")).shutdown(); short[] samples = {12, 34};
                service.segment(samples);
                check(samples[0] == 0 && samples[1] == 0, "rejected PCM wiped");
                check(!((AtomicBoolean)get("decoding")).get(), "rejected submit releases decode guard");
            } else if (mode.equals("core-null-decode")) {
                short[] samples = {12, 34}; ((AtomicBoolean)get("decoding")).set(true);
                task("DecodeTask", new Class<?>[]{CoreService.class, short[].class, long.class}, service, samples, controller.revision()).run();
                Handler.drain(); check(samples[0] == 0 && !((AtomicBoolean)get("decoding")).get(), "null native result cleans up");
            } else if (mode.equals("core-terminal")) {
                long token = state.begin(1000, true); check(state.complete(token, true, 1001), "first terminal");
                check(!state.complete(token, false, 1002), "duplicate terminal ignored");
                check(!state.prepared(token, true, 1003), "late start after terminal ignored");
                token = state.stop(1004); check(!state.prepared(token, true, 1005), "stop token has no output");
            } else if (mode.equals("core-named-next")) {
                LocalRouter router = new LocalRouter();
                router.setMusicTitles(new String[]{"小星星","两只老虎"}, new String[]{"music/twinkle.mp3","music/two_tigers.mp3"});
                Ports p = new Ports(); CoreController c = new CoreController(router, new CoreState(), p);
                c.accept("公子小哥播放小星星", c.revision(), 1000, 0, 50);
                c.accept("公子小哥下一首", c.revision(), 1001, 0, 50);
                check("music/two_tigers.mp3".equals(p.file), "next follows named music selection");
                c.accept("公子小哥讲三只小猪", c.revision(), 1002, 0, 50);
                c.accept("公子小哥下一个", c.revision(), 1003, 0, 50);
                check("stories/story_xiaohongmao.mp3".equals(p.file), "next follows named story selection");
            } else if (mode.equals("core-failure-once")) {
                long token = begin(false); event(token, LocalProtocol.FAILED);
                check(state.generation() == token && state.failed(), "error remains terminal without a spoken reminder");
                check(!(Boolean)get("outputPending") && (Long)get("outputToken") == 0L, "failed audio is cancelled");
                for (Bundle sentRequest : audio.sent)
                    check(sentRequest.getInt("op") != LocalProtocol.PLAY && sentRequest.getInt("op") != LocalProtocol.SPEAK,
                          "failure sends no new audio");
                int sent = audio.sent.size(); event(token, LocalProtocol.FAILED); event(token, LocalProtocol.COMPLETED);
                check(audio.sent.size() == sent && state.failed(), "late terminal callbacks remain silent");
                token = begin(false); event(token, LocalProtocol.FAILED);
                check(state.failed(), "next request failure stays terminal");
                for (Bundle sentRequest : audio.sent)
                    check(sentRequest.getInt("op") != LocalProtocol.PLAY && sentRequest.getInt("op") != LocalProtocol.SPEAK,
                          "repeated failures never replay a reminder");
            } else throw new AssertionError("unknown mode " + mode);
        } finally {
            // Rejected-executor test deliberately shuts the worker first.
            if (!mode.equals("core-decode-rejection")) service.onDestroy();
            ExecutorService worker = (ExecutorService)get("worker"); worker.shutdownNow();
            check(worker.awaitTermination(2, TimeUnit.SECONDS), "worker terminated");
        }
        System.out.println("PASS " + mode);
    }
}
