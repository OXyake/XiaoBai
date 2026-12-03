package com.xiaobai.core;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.PowerManager;
import android.os.SystemClock;
import java.io.File;
import java.util.TimeZone;

/** API19 integration. No second player, no process-wide volume writer, no polling service. */
public final class AndroidSteward implements LocalSteward.Port {
    static final String TICK="com.xiaobai.core.STEWARD_TICK";
    static final String RECOVER="com.xiaobai.core.STEWARD_RECOVER";
    static final String CHANGED="com.xiaobai.core.STEWARD_CLOCK_CHANGED";
    public interface Host {
        boolean stewardBusy();
        boolean stewardAvailable();
        void stewardSpeak(String text, boolean alarm);
        void stewardStop();
        void stewardStatus(String text);
        void stewardQuietChanged();
    }
    public interface Clock { long now(); }
    private Clock clock = new Clock() { @Override public long now() { return System.currentTimeMillis(); } };
    public void setClock(Clock c) { if (c != null) this.clock = c; }
    private final Context context;
    private final Host host;
    private final Handler main;
    private final AlarmManager alarms;
    private final PowerManager.WakeLock wake;
    private final LocalSteward engine;
    private boolean internal, closed;
    private long ringUntil;
    private int ringCount;
    private long armed;
    private final Runnable ringExpiry=new Runnable() {
        @Override public void run() {
            if (!closed && engine.ringing()) {
                engine.dismiss(); host.stewardStop(); release(); host.stewardStatus("闹钟已达到两分钟响应上限");
            }
        }
    };
    private final Runnable repeat=new Runnable() {
        @Override public void run() {
            if (closed || !engine.ringing() || SystemClock.elapsedRealtime()>=ringUntil) return;
            if (host.stewardBusy()) { main.postDelayed(this,1000L); return; }
            if (ringCount++<3 && available()) {
                speak("闹钟时间到了。可以说我醒了，或者再睡五分钟。",true);
                main.postDelayed(this,15000L);
            }
        }
    };
    public AndroidSteward(Context context, Handler main, Host host) {
        this.context=context; this.main=main; this.host=host;
        alarms=(AlarmManager)context.getSystemService(Context.ALARM_SERVICE);
        PowerManager power=(PowerManager)context.getSystemService(Context.POWER_SERVICE);
        wake=power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"xiaobai:steward-ring");
        engine=new LocalSteward(new StewardStore(new File(context.getFilesDir(),"steward-v1.json")),this);
    }
    public LocalSteward engine() { return engine; }
    private PendingIntent pending(long at) {
        Intent i=new Intent(context,CoreService.class).setAction(TICK).putExtra("steward_at",at);
        return PendingIntent.getService(context,73,i,PendingIntent.FLAG_UPDATE_CURRENT);
    }
    @Override public void schedule(long at) {
        if (closed || (at==armed && at!=0)) return;
        if (at==0) alarms.cancel(pending(0));
        else alarms.setExact(AlarmManager.RTC_WAKEUP,at,pending(at));
        armed=at;
    }
    public void start(Intent intent) {
        if (closed) return;
        long now=clock.now(); TimeZone zone=TimeZone.getDefault();
        try {
            if (intent!=null && TICK.equals(intent.getAction())) {
                armed=0;
                engine.tick(now,zone,intent.getLongExtra("steward_at",0));
            } else engine.recover(now,zone,intent!=null && CHANGED.equals(intent.getAction()));
            host.stewardQuietChanged();
        } catch (RuntimeException e) { status("管家系统调度失败，已保存设置保留，待下次启动恢复"); }
    }
    public boolean quiet() { return engine.quiet(clock.now(),TimeZone.getDefault()); }
    public String command(String text,long now) {
        String reply=engine.command(text,now,TimeZone.getDefault());
        host.stewardQuietChanged(); return reply;
    }
    @Override public boolean busy() { return host.stewardBusy(); }
    @Override public boolean available() { return !closed && host.stewardAvailable(); }
    private void speak(String text,boolean alarm) {
        internal=true;
        try { host.stewardSpeak(text,alarm); } finally { internal=false; }
    }
    @Override public void ring(String text) {
        ringUntil=SystemClock.elapsedRealtime()+120000L; ringCount=1;
        wake.acquire(130000L);
        main.removeCallbacks(repeat); main.removeCallbacks(ringExpiry);
        main.postDelayed(ringExpiry,120000L);
        speak(text,true); main.postDelayed(repeat,15000L);
    }
    @Override public void hourly(String text) { speak(text,false); }
    @Override public void status(String text) { host.stewardStatus(text); }
    /** External stop/new command/audio failure cancels every future ring callback. */
    public void cancelled() {
        if (internal) return;
        engine.dismiss(); main.removeCallbacks(repeat); main.removeCallbacks(ringExpiry); release();
    }
    private void release() { if (wake.isHeld()) wake.release(); }
    public void close() { cancelled(); closed=true; /* Keep system wakeup for persisted alarms. */ }
}
