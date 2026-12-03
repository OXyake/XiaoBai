package com.xiaobai.player;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import dalvik.system.DexClassLoader;
import java.io.File;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/** Factory local TTS. Every callback belongs to one utterance and service. */
public class OfflineTts {
    private static final String TAG = "XiaobaiOfflineTts";
    private static Object synthesizer;
    private static Method startSpeakingMethod;
    private static Method stopSpeakingMethod;
    private static Method pauseSpeakingMethod;
    private static Method resumeSpeakingMethod;
    private static boolean isReady = false;
    private static Context appContext;
    private static Class<?> synthListenerClass;
    private static final Handler callbackHandler = new Handler(Looper.getMainLooper());
    private static long serial = 0;
    private static long activeToken = 0;
    private static long activeGeneration = 0;
    private static boolean paused = false;
    private static WeakReference<PlayerService> ownerRef;
    private static TimeoutTask timeoutTask;

    public static synchronized void init(Context context) {
        if (isReady) return;
        appContext = context.getApplicationContext();
        try {
            File apk = new File("/data/app/com.gowild.voiceserver.man-1.apk");
            File common = new File("/data/local/tmp/tts/common.jet");
            File boy = new File("/data/local/tmp/tts/xiaocaoNeutral.jet");
            if (!apk.isFile() || !common.isFile() || common.length() == 0
                    || !boy.isFile() || boy.length() == 0) {
                Log.e(TAG, "Local TTS resources missing");
                return;
            }
            File dexOpt = context.getDir("dexopt", Context.MODE_PRIVATE);
            DexClassLoader loader = new DexClassLoader(apk.getAbsolutePath(), dexOpt.getAbsolutePath(),
                    "/data/app-lib/com.gowild.voiceserver.man-1", context.getClassLoader());
            Class<?> util = loader.loadClass("com.iflytek.cloud.SpeechUtility");
            Object utility = util.getMethod("createUtility", Context.class, String.class)
                    .invoke(null, context, "appid=561f610d,engine_mode=msc");
            if (utility == null) throw new IllegalStateException("Vendor utility rejected process");
            Class<?> synthClass = loader.loadClass("com.iflytek.cloud.SpeechSynthesizer");
            Class<?> initListener = loader.loadClass("com.iflytek.cloud.InitListener");
            synthListenerClass = loader.loadClass("com.iflytek.cloud.SynthesizerListener");
            synthesizer = synthClass.getMethod("createSynthesizer", Context.class, initListener)
                    .invoke(null, context, null);
            if (synthesizer == null) throw new IllegalStateException("No synthesizer");
            Method set = synthClass.getMethod("setParameter", String.class, String.class);
            String resources = "fo|" + common.getAbsolutePath() + "|0|" + common.length()
                    + ";fo|" + boy.getAbsolutePath() + "|0|" + boy.length();
            set.invoke(synthesizer, "tts_res_path", resources);
            set.invoke(synthesizer, "engine_type", "local");
            // The resource suffix Neutral is not a voice name. A real offline
            // probe returned 24006 for xiaocaoNeutral and PCM for xiaocao.
            set.invoke(synthesizer, "voice_name", "xiaocao");
            set.invoke(synthesizer, "emot", "neutral");
            set.invoke(synthesizer, "speed", "55");
            set.invoke(synthesizer, "pitch", "50");
            set.invoke(synthesizer, "volume", "70");
            set.invoke(synthesizer, "request_audio_focus", "false");
            startSpeakingMethod = synthClass.getMethod("startSpeaking", String.class, synthListenerClass);
            stopSpeakingMethod = synthClass.getMethod("stopSpeaking");
            pauseSpeakingMethod = synthClass.getMethod("pauseSpeaking");
            resumeSpeakingMethod = synthClass.getMethod("resumeSpeaking");
            isReady = true;
            Log.i(TAG, "Local TTS configured; playback still requires successful completion");
        } catch (Throwable e) {
            isReady = false;
            synthesizer = null;
            Log.e(TAG, "Local TTS initialization failed: " + e.getClass().getSimpleName());
        }
    }

    private static class SpeechListener implements InvocationHandler {
        private final long token;
        SpeechListener(long token) { this.token = token; }
        @Override public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("hashCode".equals(name)) return Integer.valueOf(System.identityHashCode(proxy));
            if ("equals".equals(name)) return Boolean.valueOf(args != null && proxy == args[0]);
            if ("toString".equals(name)) return "LocalSpeechListener";
            if ("onCompleted".equals(name)) {
                int error = 0;
                if (args != null && args.length > 0 && args[0] != null) {
                    try { error = ((Number)args[0].getClass().getMethod("getErrorCode").invoke(args[0])).intValue(); }
                    catch (Exception ignored) { error = -1; }
                }
                callbackHandler.post(new FinishTask(token, error == 0, error));
            }
            return null;
        }
    }

    private static class FinishTask implements Runnable {
        final long token;
        final boolean success;
        final int error;
        FinishTask(long token, boolean success, int error) {
            this.token = token; this.success = success; this.error = error;
        }
        @Override public void run() { finish(token, success, error); }
    }

    private static class TimeoutTask implements Runnable {
        final long token;
        TimeoutTask(long token) { this.token = token; }
        @Override public void run() {
            synchronized (OfflineTts.class) {
                if (token != activeToken) return;
                try { stopSpeakingMethod.invoke(synthesizer); } catch (Exception ignored) {}
                finish(token, false, -2);
            }
        }
    }

    private static synchronized void finish(long token, boolean success, int error) {
        if (token == 0 || token != activeToken) return;
        PlayerService owner = ownerRef == null ? null : ownerRef.get();
        long generation = activeGeneration;
        activeToken = 0;
        paused = false;
        if (timeoutTask != null) callbackHandler.removeCallbacks(timeoutTask);
        timeoutTask = null;
        ownerRef = null;
        if (owner != null) owner.nativeSpeechFinished(token, generation, success);
        else { PlayerService.finishSpeech(); EarManager.setPlaying(false); }
        Log.i(TAG, "Local TTS finished success=" + success + " error_code=" + error);
    }

    public static synchronized boolean speak(String text) {
        if (!isReady || synthesizer == null || startSpeakingMethod == null
                || text == null || text.trim().length() == 0) return false;
        stop();
        final long token = ++serial;
        activeToken = token;
        activeGeneration = PlayerService.interactionGeneration();
        PlayerService owner = appContext instanceof PlayerService ? (PlayerService)appContext : PlayerService.currentInstance();
        ownerRef = new WeakReference<PlayerService>(owner);
        PlayerService.isTTS = true;
        EarManager.setPlaying(true);
        if (owner != null) owner.nativeSpeechStarted(token, activeGeneration);
        try {
            Object listener = Proxy.newProxyInstance(synthListenerClass.getClassLoader(),
                    new Class<?>[]{synthListenerClass}, new SpeechListener(token));
            Object code = startSpeakingMethod.invoke(synthesizer, text, listener);
            if (!(code instanceof Number) || ((Number)code).intValue() != 0) {
                int error = code instanceof Number ? ((Number)code).intValue() : -1;
                finish(token, false, error);
                return false;
            }
            if (activeToken == token) {
                timeoutTask = new TimeoutTask(token);
                long deadline = Math.min(60000L, Math.max(8000L, text.length() * 350L + 4000L));
                callbackHandler.postDelayed(timeoutTask, deadline);
            }
            Log.i(TAG, "Local TTS accepted chars=" + text.length() + " token=" + token);
            return true;
        } catch (Throwable e) {
            finish(token, false, -1);
            return false;
        }
    }

    public static synchronized void stop() {
        long token = activeToken;
        if (token == 0) return;
        activeToken = 0;
        if (timeoutTask != null) callbackHandler.removeCallbacks(timeoutTask);
        timeoutTask = null;
        PlayerService owner = ownerRef == null ? null : ownerRef.get();
        long generation = activeGeneration;
        ownerRef = null;
        paused = false;
        try { if (stopSpeakingMethod != null) stopSpeakingMethod.invoke(synthesizer); } catch (Exception ignored) {}
        if (owner != null) owner.nativeSpeechFinished(token, generation, false);
        else { PlayerService.finishSpeech(); EarManager.setPlaying(false); }
    }

    public static synchronized boolean pause() {
        if (activeToken == 0 || pauseSpeakingMethod == null) return false;
        try {
            pauseSpeakingMethod.invoke(synthesizer);
            paused = true;
            PlayerService.finishSpeech();
            EarManager.setPlaying(false);
            return true;
        } catch (Exception ignored) { return false; }
    }

    public static synchronized boolean resume() {
        if (activeToken == 0 || !paused || resumeSpeakingMethod == null) return false;
        try {
            resumeSpeakingMethod.invoke(synthesizer);
            paused = false;
            PlayerService.isTTS = true;
            EarManager.setPlaying(true);
            return true;
        } catch (Exception ignored) { return false; }
    }

    public static synchronized boolean isSpeaking() { return activeToken != 0 && !paused; }
    public static synchronized boolean isAvailable() { return isReady; }
}
