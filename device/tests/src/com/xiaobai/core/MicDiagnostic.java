package com.xiaobai.core;

import android.app.Instrumentation;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.SystemClock;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Bounded on-device amplitude statistics only: no recordings or transcripts. */
public final class MicDiagnostic extends Instrumentation implements ServiceConnection {
    private final CountDownLatch connected = new CountDownLatch(1);
    private volatile CoreService service;
    private boolean bound;
    private boolean priorListening;
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        service = ((CoreService.LocalBinder)binder).service();
        priorListening = service.listening(); connected.countDown();
    }
    @Override public void onServiceDisconnected(ComponentName name) { service = null; }
    @Override public void onStart() {
        Bundle result = new Bundle(); int code = 1;
        AudioRecord recorder = null; short[] frame = new short[512];
        try {
            runOnMainSync(new Setup(this));
            if (!connected.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("bind timeout");
            long readyDeadline = SystemClock.elapsedRealtime() + 45000;
            while (service != null && !service.ready() && SystemClock.elapsedRealtime() < readyDeadline) SystemClock.sleep(100);
            if (service == null || !service.ready()) throw new IllegalStateException("core not ready");
            runOnMainSync(new Suspend(this));
            SystemClock.sleep(700);
            int size = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (size <= 0) throw new IllegalStateException("bad buffer size");
            recorder = new AudioRecord(MediaRecorder.AudioSource.MIC, 16000, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(8192, size * 4));
            if (recorder.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("recorder init");
            recorder.startRecording();
            long deadline = SystemClock.elapsedRealtime() + 12000;
            long count = 0, clips = 0, sum = 0; double energy = 0, maxAc = 0, minAc = Double.MAX_VALUE, acSum = 0;
            int peak = 0, frames = 0, errors = 0, warmup = 5;
            while (count < 128000 && SystemClock.elapsedRealtime() < deadline) {
                int n = recorder.read(frame, 0, frame.length);
                if (n <= 0) { if (++errors > 5) throw new IllegalStateException("read error " + n); continue; }
                if (warmup-- > 0) continue;
                long localSum = 0; double localEnergy = 0;
                for (int i = 0; i < n; i++) {
                    int value = frame[i]; localSum += value; localEnergy += (double)value * value;
                    if (value >= 32760 || value <= -32760) clips++;
                    peak = Math.max(peak, Math.abs(value));
                }
                double mean = localSum / (double)n;
                double ac = Math.sqrt(Math.max(0, localEnergy / n - mean * mean));
                minAc = Math.min(minAc, ac); maxAc = Math.max(maxAc, ac); acSum += ac; frames++;
                sum += localSum; energy += localEnergy; count += n;
                java.util.Arrays.fill(frame, (short)0);
            }
            if (count < 120000) throw new IllegalStateException("short capture " + count);
            result.putString("statistics", "samples=" + count + " dc=" + (sum / (double)count)
                + " raw_rms=" + Math.sqrt(energy / count) + " ac_mean=" + (acSum / frames)
                + " ac_min=" + minAc + " ac_max=" + maxAc + " peak=" + peak
                + " clipped=" + clips + " clip_fraction=" + (clips / (double)count));
            result.putString("scope", "8-second physical microphone aggregate; no audio saved; room speech not labelled");
            result.putString("execution", "finished"); code = 0;
        } catch (Exception e) { result.putString("failure", e.getClass().getSimpleName() + ": " + e.getMessage()); }
        finally {
            java.util.Arrays.fill(frame, (short)0);
            if (recorder != null) { try { recorder.stop(); } catch (RuntimeException ignored) { } recorder.release(); }
            try { runOnMainSync(new Cleanup(this)); }
            catch (Exception e) { result.putString("cleanup_failure", e.toString()); code = 1; }
        }
        finish(code, result);
    }
    private static final class Setup implements Runnable {
        final MicDiagnostic owner; Setup(MicDiagnostic o) { owner=o; }
        @Override public void run() { Context c=owner.getTargetContext(); Intent i=new Intent(c,CoreService.class);
            c.startService(i); owner.bound=c.bindService(i,owner,Context.BIND_AUTO_CREATE); }
    }
    private static final class Suspend implements Runnable {
        final MicDiagnostic owner; Suspend(MicDiagnostic o) { owner=o; }
        @Override public void run() { owner.service.setListening(false); }
    }
    private static final class Cleanup implements Runnable {
        final MicDiagnostic owner; Cleanup(MicDiagnostic o) { owner=o; }
        @Override public void run() {
            try { if(owner.service != null) owner.service.setListening(owner.priorListening); }
            finally { if(owner.bound) owner.getTargetContext().unbindService(owner); }
        }
    }
}
