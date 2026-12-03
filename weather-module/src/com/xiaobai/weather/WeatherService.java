package com.xiaobai.weather;

import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import com.xiaobai.module.IWeatherEvents;
import com.xiaobai.module.IWeatherModule;
import com.xiaobai.module.WeatherContract;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONException;

/** Dedicated signed Binder service. No activity, boot hook, microphone, audio or motor. */
public final class WeatherService extends Service {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Job> jobs = new HashMap<String, Job>();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<Runnable>(8));
    private WeatherBackend engine;
    private boolean destroyed;
    private final IWeatherModule.Stub endpoint = new Endpoint(this);
    private static final class Endpoint extends IWeatherModule.Stub {
        final WeatherService owner;
        Endpoint(WeatherService owner) { this.owner = owner; }
        public int protocolVersion() { owner.caller(); return WeatherContract.VERSION; }
        public boolean query(String id, String raw, IWeatherEvents callback) { owner.caller(); return owner.submit(Binder.getCallingUid(), id, raw, callback); }
        public void cancel(String id) { owner.caller(); owner.cancelJob(Binder.getCallingUid() + ":" + id); }
    }
    private static final class WallClock implements WeatherEngine.Clock {
        public long now() { return System.currentTimeMillis(); }
    }
    @Override public void onCreate() {
        super.onCreate();
        try {
            QWeatherConfig config = QWeatherConfig.load(new File(getFilesDir(), QWeatherConfig.FILE_NAME));
            engine = new QWeatherEngine(config, new QWeatherHttp(config),
                    new WeatherCache(new File(getFilesDir(), "qweather-v1")), new WallClock(), new WeatherHttp());
        } catch (IOException e) {
            engine = new Unconfigured("qweather_not_configured".equals(e.getMessage())
                    ? "qweather_not_configured" : "qweather_config_invalid");
        }
    }
    private static final class Unconfigured implements WeatherBackend {
        private final String code;
        Unconfigured(String code) { this.code = code; }
        public String query(String raw) { return WeatherEngine.error(code); }
    }
    @Override public IBinder onBind(Intent intent) {
        return intent != null && WeatherContract.ACTION.equals(intent.getAction()) ? endpoint : null;
    }
    private void caller() {
        enforceCallingOrSelfPermission(WeatherContract.PERMISSION, "Signed weather caller required");
        if (getPackageManager().checkSignatures(Binder.getCallingUid(), getApplicationInfo().uid) != PackageManager.SIGNATURE_MATCH)
            throw new SecurityException("Weather signature mismatch");
    }
    private synchronized boolean submit(int uid, String id, String raw, IWeatherEvents callback) {
        if (destroyed || engine == null || callback == null || !WeatherContract.identifier(id) || jobs.size() >= 8) return false;
        String key = uid + ":" + id;
        if (jobs.containsKey(key)) return false;
        try { QWeatherEngine.validate(raw); }
        catch (JSONException | RuntimeException e) { return false; }
        Job job = new Job(this, key, id, raw, callback);
        try { callback.asBinder().linkToDeath(job, 0); }
        catch (RemoteException e) { return false; }
        jobs.put(key, job);
        main.postDelayed(job.timeout, WeatherContract.TIMEOUT_MS - 1000);
        try { workers.execute(job.future); return true; }
        catch (RejectedExecutionException e) { cancelJob(key); return false; }
    }
    private synchronized void finish(Job job, String result) {
        if (destroyed || jobs.get(job.key) != job) return;
        detach(job);
        try { job.callback.onResult(job.id, result); } catch (RemoteException ignored) { }
    }
    private void detach(Job job) {
        jobs.remove(job.key); main.removeCallbacks(job.timeout);
        job.callback.asBinder().unlinkToDeath(job, 0);
    }
    private synchronized void cancelJob(String key) {
        Job job = jobs.get(key);
        if (job == null) return;
        detach(job); job.future.cancel(true); workers.remove(job.future);
    }
    private synchronized void timeout(Job job) {
        if (jobs.get(job.key) != job) return;
        finish(job, WeatherEngine.error("timeout")); job.future.cancel(true); workers.remove(job.future);
    }
    @Override public synchronized void onDestroy() {
        destroyed = true;
        for (String key : new ArrayList<String>(jobs.keySet())) cancelJob(key);
        workers.shutdownNow(); main.removeCallbacksAndMessages(null); super.onDestroy();
    }
    private static final class Timeout implements Runnable {
        final WeatherService owner; final Job job;
        Timeout(WeatherService owner, Job job) { this.owner = owner; this.job = job; }
        public void run() { owner.timeout(job); }
    }
    private static final class Job implements Runnable, IBinder.DeathRecipient {
        final WeatherService owner;
        final String key, id, raw;
        final IWeatherEvents callback;
        final FutureTask<Void> future;
        final Runnable timeout;
        Job(WeatherService owner, String key, String id, String raw, IWeatherEvents callback) {
            this.owner = owner;
            this.key = key; this.id = id; this.raw = raw; this.callback = callback;
            future = new FutureTask<Void>(this, null);
            timeout = new Timeout(owner, this);
        }
        public void binderDied() { owner.cancelJob(key); }
        public void run() {
            String result;
            try { result = owner.engine.query(raw); }
            catch (RuntimeException e) { result = WeatherEngine.error("module_error"); }
            owner.finish(this, result);
        }
    }
}
