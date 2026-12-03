package com.xiaobai.core;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import com.xiaobai.module.IVoiceModule;
import com.xiaobai.module.LocalProtocol;

/** Optional robot-local ASR gateway. Binding is not proof of cloud readiness. */
public final class VoiceClient implements ServiceConnection, Runnable {
    private static final String TAG = "XiaobaiVoiceClient";
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile IVoiceModule remote;
    private volatile boolean closed;
    private boolean binding;
    private int attempts;

    public VoiceClient(Context context) {
        this.context = context.getApplicationContext();
        bind();
    }
    public boolean ready() { return !closed && remote != null; }
    public void bind() {
        if (closed || binding) return;
        try {
            Intent intent = new Intent(LocalProtocol.VOICE_SERVICE);
            intent.setComponent(new ComponentName("com.xiaobai.voice", "com.xiaobai.voice.VoiceService"));
            binding = context.bindService(intent, this, Context.BIND_AUTO_CREATE);
        } catch (RuntimeException failure) { binding = false; }
        if (!binding) scheduleRetry();
    }
    private void scheduleRetry() {
        if (closed || attempts >= 5) return;
        main.removeCallbacks(this);
        main.postDelayed(this, Math.min(30000L, 1000L << attempts++));
    }
    @Override public void run() {
        if (closed) return;
        if (binding && remote == null) {
            try { context.unbindService(this); } catch (RuntimeException ignored) { }
            binding = false;
        }
        bind();
    }
    @Override public void onServiceConnected(ComponentName name, IBinder service) {
        if (closed) return;
        remote = IVoiceModule.Stub.asInterface(service);
        attempts = 0; main.removeCallbacks(this);
        Log.i(TAG, "VoiceService bound; cloud availability checked per request");
    }
    @Override public void onServiceDisconnected(ComponentName name) {
        remote = null;
        scheduleRetry();
        Log.w(TAG, "VoiceService disconnected; offline ASR remains available");
    }
    public void close() {
        closed = true; remote = null; main.removeCallbacks(this);
        if (binding) {
            try { context.unbindService(this); } catch (RuntimeException ignored) { }
            binding = false;
        }
    }
    public String transcribe(short[] samples, int count) {
        IVoiceModule client = remote;
        if (closed || client == null || samples == null || count < 1000
                || count > samples.length || count > PcmVad.MAX_SAMPLES) return "";
        byte[] pcm = new byte[count * 2];
        try {
            for (int i = 0; i < count; i++) {
                pcm[i * 2] = (byte)(samples[i] & 0xff);
                pcm[i * 2 + 1] = (byte)((samples[i] >> 8) & 0xff);
            }
            long began = SystemClock.elapsedRealtime();
            String result = client.transcribe(pcm, pcm.length);
            if (!closed && result != null && !result.trim().isEmpty()) {
                Log.i(TAG, "ASR_FINAL provider=xfyun elapsed_ms="
                        + (SystemClock.elapsedRealtime() - began) + " chars=" + result.trim().length());
                return result.trim();
            }
        } catch (Exception failure) {
            Log.w(TAG, "Remote ASR unavailable: " + failure.getClass().getSimpleName());
        } finally { java.util.Arrays.fill(pcm, (byte)0); }
        return "";
    }
    /** 开一条流式会话（用户刚开始说话时调用；模块后台建连，不阻塞采集）。 */
    public boolean beginStream() {
        IVoiceModule client = remote;
        if (closed || client == null) return false;
        try { return client.streamBegin().isEmpty(); }
        catch (Exception failure) {
            Log.w(TAG, "Remote ASR stream unavailable: " + failure.getClass().getSimpleName());
            return false;
        }
    }
    /** 边说边传：喂一帧采集音频，返回当前增量文本。 */
    public String feedStream(short[] samples, int count) {
        IVoiceModule client = remote;
        if (closed || client == null || samples == null || count <= 0 || count > samples.length) return "";
        byte[] pcm = new byte[count * 2];
        try {
            for (int i = 0; i < count; i++) {
                pcm[i * 2] = (byte)(samples[i] & 0xff);
                pcm[i * 2 + 1] = (byte)((samples[i] >> 8) & 0xff);
            }
            return client.streamFeed(pcm, pcm.length);
        } catch (Exception failure) {
            return "";
        }
    }
    /** 结束流式会话并取最终文本；返回 "" 表示失败，调用方回退一次性识别。 */
    public String finishStream() {
        IVoiceModule client = remote;
        if (closed || client == null) return "";
        try {
            long began = SystemClock.elapsedRealtime();
            String result = client.streamFinish();
            if (result != null && !result.trim().isEmpty()) {
                Log.i(TAG, "ASR_STREAM_FINAL provider=xfyun elapsed_ms="
                        + (SystemClock.elapsedRealtime() - began) + " chars=" + result.trim().length());
                return result.trim();
            }
        } catch (Exception failure) {
            Log.w(TAG, "Remote ASR stream finish failed: " + failure.getClass().getSimpleName());
        }
        return "";
    }
}
