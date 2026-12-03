package com.xiaobai.probe;

import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.HandlerThread;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** MediaPlayer is created, used, and released only on its own running Looper. */
public final class LocalPrompt implements MediaPlayer.OnCompletionListener, MediaPlayer.OnErrorListener {
    private final WakeGate gate;
    private final HandlerThread thread=new HandlerThread("local-prompt");
    private Handler handler;
    private MediaPlayer player;
    private volatile Throwable failure;
    private long callback;
    private boolean playing;
    public LocalPrompt(WakeGate gate) { this.gate=gate; }
    private static long now() { return System.nanoTime()/1000000L; }
    public void prepare(final String path) throws Exception {
        thread.start(); handler=new Handler(thread.getLooper());
        final CountDownLatch ready=new CountDownLatch(1);
        handler.post(new Runnable() { public void run() {
            try {
                player=new MediaPlayer();
                player.setAudioStreamType(AudioManager.STREAM_MUSIC);
                player.setDataSource(path); // Caller validates a local absolute file + hash.
                player.setOnCompletionListener(LocalPrompt.this);
                player.setOnErrorListener(LocalPrompt.this);
                player.prepare();
                System.out.println("prompt_ready=1 duration_ms="+player.getDuration());
            } catch(Throwable e) { failure=e; gate.close(); }
            finally { ready.countDown(); }
        }});
        if(!ready.await(3,TimeUnit.SECONDS)) throw new IllegalStateException("prompt prepare timeout");
        check();
    }
    public void play(final long callbackMs) {
        if(gate.isClosed()) return;
        if(!handler.post(new Runnable() { public void run() {
            if(gate.isClosed()) return;
            try {
                callback=callbackMs;
                System.out.println("prompt_dispatch_ms="+now()+" callback_to_dispatch_ms="+(now()-callback));
                player.start(); playing=true;
                System.out.println("prompt_start_return_ms="+now()+" callback_to_start_return_ms="+(now()-callback));
                handler.postDelayed(timeout,4000);
            } catch(Throwable e) { failure=e; gate.close(); }
        }})) { failure=new IllegalStateException("prompt handler stopped"); gate.close(); }
    }
    private final Runnable timeout=new Runnable() { public void run() {
        if(playing) { failure=new IllegalStateException("prompt completion timeout"); gate.close(); }
    }};
    public void onCompletion(MediaPlayer p) { finish(); }
    public boolean onError(MediaPlayer p,int what,int extra) {
        failure=new IllegalStateException("media error="+what+":"+extra);
        gate.close(); playing=false; return true;
    }
    private void finish() {
        if(!playing || gate.isClosed()) return;
        playing=false; handler.removeCallbacks(timeout);
        long end=now(); gate.completed(end);
        System.out.println("prompt_completed_ms="+end+" callback_to_completion_ms="+(end-callback));
    }
    public void check() {
        if(failure!=null) throw new IllegalStateException("local playback failed",failure);
    }
    public void close() throws Exception {
        gate.close();
        if(handler==null) return;
        final CountDownLatch released=new CountDownLatch(1);
        handler.removeCallbacksAndMessages(null);
        handler.post(new Runnable() { public void run() {
            try { if(player!=null) { player.release(); player=null; } }
            catch(Throwable e) { failure=e; }
            finally { playing=false; released.countDown(); thread.quit(); }
        }});
        if(!released.await(1,TimeUnit.SECONDS)) throw new IllegalStateException("prompt release timeout");
        thread.join(300);
        if(thread.isAlive()) throw new IllegalStateException("prompt thread still alive");
        handler=null;
        check();
        System.out.println("prompt_released=1");
    }
}
