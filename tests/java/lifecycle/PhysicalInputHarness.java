package com.xiaobai.core;

import android.os.*;
import android.media.AudioRecord;
import com.xiaobai.module.*;
import java.lang.reflect.Method;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/** Production service/controller/state; framework, audio and ASR are host doubles. */
public final class PhysicalInputHarness {
    static void check(boolean ok, String why) { if (!ok) throw new AssertionError(why); }
    static ModuleClient connect() throws Exception {
        Method m = CoreService.class.getDeclaredMethod("connectInput"); m.setAccessible(true);
        m.invoke(CoreLifecycleHarness.service);
        ModuleClient input = (ModuleClient)CoreLifecycleHarness.get("input");
        input.listener.connected(LocalProtocol.CAP_INPUT); return input;
    }
    static Bundle input(int kind, long seq, long time) {
        Bundle b = new Bundle(); b.putInt("version", 1); b.putString("session", "signed-session");
        b.putInt("op", LocalProtocol.INPUT); b.putInt("kind", kind);
        b.putLong("sequence", seq); b.putLong("elapsed_ms", time); return b;
    }
    public static void main(String[] args) throws Exception {
        String mode = args[0]; CoreLifecycleHarness.setup();
        CoreService s = CoreLifecycleHarness.service; CoreController c = CoreLifecycleHarness.controller;
        CoreState state = CoreLifecycleHarness.state;
        AssetStore assets = (AssetStore)CoreLifecycleHarness.get("content");
        java.io.File wakeFile = assets.resolve("prompts/zaine.mp3");
        wakeFile.getParentFile().mkdirs();
        java.nio.file.Files.write(wakeFile.toPath(), new byte[]{1,2,3,4});
        ModuleClient in = connect();
        try {
            if (mode.equals("input-press")) {
                in.listener.event(input(LocalProtocol.INPUT_PRESS, 1, SystemClock.time));
                check(state.active(SystemClock.time), "idle physical release wakes");
                long rev = c.revision();
                in.listener.event(input(LocalProtocol.INPUT_PRESS, 2, SystemClock.time));
                check(rev == c.revision(), "bounce does not undo wake");
                SystemClock.time += 300;
                in.listener.event(input(LocalProtocol.INPUT_PRESS, 3, SystemClock.time));
                check(!state.active(SystemClock.time), "second deliberate press stops interaction");
                SystemClock.time += 300; CoreLifecycleHarness.begin(true);
                CoreLifecycleHarness.set("enabled", false); CoreLifecycleHarness.set("ready", false);
                in.listener.event(input(LocalProtocol.INPUT_PRESS, 4, SystemClock.time));
                check(!state.hasOutput() && !s.listening(), "busy press stops even unready and disabled");
                SystemClock.time += 2600; rev = c.revision();
                in.listener.event(input(LocalProtocol.INPUT_PRESS, 5, SystemClock.time));
                check(rev == c.revision() && !s.listening(), "idle press never enables listening");
            } else if (mode.equals("input-stop")) {
                long output = CoreLifecycleHarness.begin(false); long rev = c.revision();
                in.listener.event(input(LocalProtocol.INPUT_STOP, 1, SystemClock.time));
                check(c.revision() > rev && !state.active(SystemClock.time), "stop invalidates revision and wake");
                int n = CoreLifecycleHarness.audio.sent.size();
                c.accept("公子小哥你好", rev, SystemClock.time, 0, 50);
                CoreLifecycleHarness.event(output, LocalProtocol.STARTED);
                CoreLifecycleHarness.event(output, LocalProtocol.COMPLETED);
                check(n == CoreLifecycleHarness.audio.sent.size(), "stale ASR and output stay inert");
                check(CoreLifecycleHarness.audio.sent.get(n-1).getInt("op") == LocalProtocol.STOP, "stop reaches audio module");
            } else if (mode.equals("input-wake")) {
                long revision = c.revision(); long output = CoreLifecycleHarness.begin(true);
                in.listener.event(input(LocalProtocol.INPUT_WAKE, 1, SystemClock.time));
                check(c.revision() > revision && state.active(SystemClock.time), "explicit cached wake");
                check(!state.active(SystemClock.time + 18001), "wake window bounded");
                check(!state.media() && !c.prepared(output, true, SystemClock.time), "old media stays cancelled");
                int plays = 0;
                for (Bundle b : CoreLifecycleHarness.audio.sent) {
                    check(b.getInt("op") != LocalProtocol.SPEAK, "physical wake uses no dynamic TTS");
                    if (b.getInt("op") == LocalProtocol.PLAY) { plays++; check(b.getBoolean("speech"), "wake is speech gated"); }
                }
                check(plays == 1, "exactly one cached acknowledgement");
            } else if (mode.equals("input-privacy")) {
                for (String field : new String[]{"enabled", "ready", "audioReady"}) {
                    CoreLifecycleHarness.set(field, false); long revision = c.revision();
                    in.listener.event(input(LocalProtocol.INPUT_WAKE, SystemClock.time, SystemClock.time));
                    check(c.revision() == revision && !state.active(SystemClock.time), "wake respects " + field);
                    CoreLifecycleHarness.set(field, true); SystemClock.time += 400;
                }
                CoreLifecycleHarness.audio.connected = false; long revision = c.revision();
                in.listener.event(input(LocalProtocol.INPUT_WAKE, SystemClock.time, SystemClock.time));
                check(revision == c.revision(), "actual transport readiness required");
                CoreLifecycleHarness.set("enabled", false);
                in.listener.event(input(LocalProtocol.INPUT_STOP, SystemClock.time+1, SystemClock.time));
                check(c.revision() > revision && !s.listening(), "stop independent of readiness/listening");
            } else if (mode.equals("input-validation")) {
                long rev = c.revision();
                in.listener.event(null);
                Bundle b = input(LocalProtocol.INPUT_WAKE, 1, SystemClock.time); b.putString("text", "extra"); in.listener.event(b);
                b = input(LocalProtocol.INPUT_WAKE, 2, SystemClock.time); b.putString("sequence", "2"); in.listener.event(b);
                b = input(LocalProtocol.INPUT_WAKE, 3, SystemClock.time); b.putInt("version", 9); in.listener.event(b);
                b = input(LocalProtocol.INPUT_WAKE, 4, SystemClock.time); b.putInt("op", LocalProtocol.SPEAK); in.listener.event(b);
                in.listener.event(input(999, 5, SystemClock.time));
                in.listener.event(input(LocalProtocol.INPUT_WAKE, 6, SystemClock.time-751));
                in.listener.event(input(LocalProtocol.INPUT_WAKE, 7, SystemClock.time+1));
                in.listener.event(input(LocalProtocol.INPUT_WAKE, 0, SystemClock.time));
                check(c.revision() == rev, "invalid envelope has no effects");
                in.listener.event(input(LocalProtocol.INPUT_WAKE, 8, SystemClock.time));
                check(c.revision() > rev, "valid envelope still accepted");
            } else if (mode.equals("input-debounce")) {
                in.listener.event(input(LocalProtocol.INPUT_WAKE, 1, SystemClock.time)); long rev = c.revision();
                in.listener.event(input(LocalProtocol.INPUT_WAKE, 2, SystemClock.time));
                check(c.revision() == rev, "wake burst coalesced");
                in.listener.event(input(LocalProtocol.INPUT_STOP, 3, SystemClock.time));
                check(c.revision() == rev+1 && !state.active(SystemClock.time), "stop not starved by wake debounce");
                in.listener.event(input(LocalProtocol.INPUT_WAKE, 4, SystemClock.time));
                check(c.revision() == rev+1, "stop suppresses adjacent wake");
                SystemClock.time += 400;
                in.listener.event(input(LocalProtocol.INPUT_WAKE, 4, SystemClock.time));
                check(c.revision() == rev+1, "consumed burst serial not replayed");
            } else if (mode.equals("input-epoch")) {
                ModuleClient old = in; in = connect(); long revision = c.revision();
                old.listener.event(input(LocalProtocol.INPUT_WAKE, 1, SystemClock.time));
                old.listener.unavailable("late"); old.listener.connected(LocalProtocol.CAP_INPUT);
                check(c.revision() == revision && CoreLifecycleHarness.get("inputReconnect") == null, "old callbacks inert");
                in.listener.event(input(LocalProtocol.INPUT_WAKE, 1, SystemClock.time));
                check(c.revision() > revision, "new session serial restarts");
                in.listener.unavailable("died"); Object retry = CoreLifecycleHarness.get("inputReconnect");
                revision = c.revision(); in.listener.connected(LocalProtocol.CAP_INPUT);
                SystemClock.time += 400; in.listener.event(input(LocalProtocol.INPUT_WAKE, 2, SystemClock.time));
                check(c.revision() == revision && retry == CoreLifecycleHarness.get("inputReconnect"), "retired connection never revives");
            } else if (mode.equals("input-retry")) {
                for (int i=0;i<5;i++) {
                    in.listener.unavailable("died"); Object task = CoreLifecycleHarness.get("inputReconnect");
                    in.listener.unavailable("duplicate");
                    check(task != null && task == CoreLifecycleHarness.get("inputReconnect"), "one reconnect slot");
                    int epoch = (Integer)CoreLifecycleHarness.get("inputEpoch");
                    Handler.advance((1000L << i)-1); check((Integer)CoreLifecycleHarness.get("inputEpoch") == epoch, "backoff");
                    Handler.advance(1); check((Integer)CoreLifecycleHarness.get("inputEpoch") == epoch+1 && in.closed, "replace old transport");
                    in = (ModuleClient)CoreLifecycleHarness.get("input");
                }
                in.listener.unavailable("died"); check(CoreLifecycleHarness.get("inputReconnect") == null, "bounded retries");
                check(CoreLifecycleHarness.audio == CoreLifecycleHarness.get("audio") && !CoreLifecycleHarness.audio.closed, "audio unaffected by input retries");
            } else if (mode.equals("input-destroy")) {
                in.listener.unavailable("died"); Runnable task = (Runnable)CoreLifecycleHarness.get("inputReconnect");
                s.onDestroy(); long rev = c.revision(); task.run();
                in.listener.connected(LocalProtocol.CAP_INPUT); in.listener.event(input(LocalProtocol.INPUT_WAKE, 1, SystemClock.time));
                s.physicalStop(); Handler.advance(60000);
                check(c.revision() == rev && in.closed && CoreLifecycleHarness.get("inputReconnect") == null, "destroy cancels input and queued work");
            } else if (mode.equals("input-weather")) {
                ((LocalRouter)CoreLifecycleHarness.get("router")).setWeatherModuleEnabled(true);
                c.accept("公子小哥上海明天天气", c.revision(), SystemClock.time, System.currentTimeMillis(), 50);
                long token = state.generation(); check(c.waitingForWeather(token), "weather pending fixture");
                WeatherClient weather = WeatherClient.latest;
                in.listener.event(input(LocalProtocol.INPUT_STOP, 1, SystemClock.time));
                int sent = CoreLifecycleHarness.audio.sent.size(); c.weatherResult(token, "旧天气", 104);
                check(!c.waitingForWeather(token) && weather.cancels > 0 && sent == CoreLifecycleHarness.audio.sent.size(), "stop cancels weather and late result");
            } else if (mode.equals("input-capability")) {
                in = connect(); in.listener.connected(0); long rev = c.revision();
                in.listener.event(input(LocalProtocol.INPUT_WAKE, 1, SystemClock.time));
                check(c.revision() == rev && CoreLifecycleHarness.get("inputReconnect") != null, "missing capability retries without execution");
            } else throw new AssertionError(mode);
            check(AudioRecord.created.get() == 0, "input never opens recorder");
            check(!((PowerManager.WakeLock)CoreLifecycleHarness.get("wakeLock")).isHeld(), "input acquires no wake lock");
        } finally {
            s.onDestroy(); ExecutorService worker = (ExecutorService)CoreLifecycleHarness.get("worker");
            worker.shutdownNow(); check(worker.awaitTermination(2, TimeUnit.SECONDS), "worker stopped");
        }
        System.out.println("PASS " + mode);
    }
}
