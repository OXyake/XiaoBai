package com.xiaobai.core;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import com.xiaobai.module.BiliMusicContract;
import com.xiaobai.module.IMusicEvents;
import com.xiaobai.module.IMusicModule;
import java.util.List;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Lightweight client for BiliMusic online music resolution module.
 * Binds to com.xiaobai.module.BILI_MUSIC_V1 and queries music tracks asynchronously.
 * Strictly compatible with Android 4.4 (API 19) and Java 7.
 */
public final class MusicClient {
    public interface Listener {
        void connected();
        void unavailable(String reason);
        void result(long generation, JSONObject result);
        void failed(long generation, String reason);
    }

    private final Context context;
    private final Handler main;
    private final Listener listener;
    private Link link;
    private IMusicModule remote;
    private boolean closed;
    private String requestId;
    private long generation;
    private final Runnable requestTimeout = new RequestTimeout(this);

    private static final class RequestTimeout implements Runnable {
        final MusicClient owner;
        RequestTimeout(MusicClient owner) { this.owner = owner; }
        @Override public void run() {
            if (owner.requestId != null) {
                long old = owner.generation;
                owner.cancel();
                owner.listener.failed(old, "timeout");
            }
        }
    }

    public MusicClient(Context context, Handler main, Listener listener) {
        if (main.getLooper() != Looper.getMainLooper()) throw new IllegalArgumentException("main_handler_required");
        this.context = context.getApplicationContext();
        this.main = main;
        this.listener = listener;
    }

    private void owner() {
        if (Looper.myLooper() != main.getLooper()) throw new IllegalStateException("main_thread_required");
    }

    public boolean ready() { owner(); return !closed && remote != null; }

    public boolean connect() {
        owner();
        if (closed || link != null) return false;
        PackageManager packages = context.getPackageManager();
        try {
            List<ResolveInfo> matches = packages.queryIntentServices(new Intent(BiliMusicContract.ACTION), PackageManager.GET_META_DATA);
            ServiceInfo selected = null;
            if (matches != null) for (ResolveInfo match : matches) {
                ServiceInfo info = match.serviceInfo;
                if (info == null || !info.exported || !info.enabled || info.applicationInfo == null || !info.applicationInfo.enabled
                        || !BiliMusicContract.PERMISSION.equals(info.permission) || info.metaData == null
                        || info.metaData.getInt(BiliMusicContract.META_VERSION, 0) != BiliMusicContract.VERSION
                        || packages.checkSignatures(context.getPackageName(), info.packageName) != PackageManager.SIGNATURE_MATCH) continue;
                if (selected != null) { listener.unavailable("provider_ambiguous"); return false; }
                selected = info;
            }
            if (selected == null) { listener.unavailable("provider_missing"); return false; }
            Link current = new Link(this);
            link = current;
            Intent target = new Intent(BiliMusicContract.ACTION).setComponent(new ComponentName(selected.packageName, selected.name));
            current.bound = context.bindService(target, current, Context.BIND_AUTO_CREATE);
            if (!current.bound) { disconnect("bind_failed"); return false; }
            main.postDelayed(current.timeout, 5000);
            return true;
        } catch (RuntimeException e) { disconnect("bind_failed"); return false; }
    }

    public boolean query(String keyword, long generation) {
        owner();
        if (!ready()) { listener.failed(generation, "not_connected"); return false; }
        if (keyword == null || keyword.trim().isEmpty() || keyword.length() > 96) {
            listener.failed(generation, "invalid_keyword");
            return false;
        }
        cancel();
        this.generation = generation;
        final String id = UUID.randomUUID().toString();
        this.requestId = id;
        final Link current = link;
        IMusicEvents callback = new Callback(this, current, id);
        main.postDelayed(requestTimeout, 15000);
        try {
            if (remote.query(id, keyword, 5, callback)) return true;
            requestId = null;
            main.removeCallbacks(requestTimeout);
            listener.failed(generation, "request_rejected");
        } catch (RemoteException | RuntimeException e) {
            disconnect("transport_failed");
        }
        return false;
    }

    private static final class Callback extends IMusicEvents.Stub {
        final MusicClient owner;
        final Link link;
        final String id;
        Callback(MusicClient owner, Link link, String id) { this.owner = owner; this.link = link; this.id = id; }
        @Override public void onResult(String returnedId, String raw) {
            if (!id.equals(returnedId) || raw == null || raw.length() > 24000) return;
            owner.main.post(new Delivery(owner, link, id, raw));
        }
    }

    private static final class Delivery implements Runnable {
        final MusicClient owner; final Link link; final String id; final String raw;
        Delivery(MusicClient owner, Link link, String id, String raw) {
            this.owner = owner; this.link = link; this.id = id; this.raw = raw;
        }
        @Override public void run() { owner.deliver(link, id, raw); }
    }

    private static final class BindTimeout implements Runnable {
        final MusicClient owner; final Link link;
        BindTimeout(MusicClient owner, Link link) { this.owner = owner; this.link = link; }
        @Override public void run() { if (owner.link == link && owner.remote == null) owner.disconnect("bind_timeout"); }
    }

    private void deliver(Link current, String id, String raw) {
        if (closed || link != current || requestId == null || !requestId.equals(id)) return;
        long token = generation;
        requestId = null;
        main.removeCallbacks(requestTimeout);
        JSONObject value;
        try {
            value = new JSONObject(raw);
            if (value.getInt("version") != BiliMusicContract.VERSION || !(value.get("ok") instanceof Boolean))
                throw new JSONException("result_version");
            if (value.getBoolean("ok")) {
                JSONObject track = value.getJSONObject("track");
                String title = track.getString("title");
                if (title.isEmpty() || title.length() > 200) throw new JSONException("track_title");
                String streamUrl = track.optString("playable_url", track.optString("proxy_url", track.optString("stream_url", "")));
                if (streamUrl.isEmpty() || streamUrl.length() > 4096) throw new JSONException("track_stream_url");
            }
        } catch (JSONException e) {
            listener.failed(token, "invalid_result");
            return;
        }
        listener.result(token, value);
    }

    public void cancel() {
        owner();
        String old = requestId;
        requestId = null;
        main.removeCallbacks(requestTimeout);
        if (old != null && remote != null) {
            try { remote.cancel(old); } catch (RemoteException | RuntimeException ignored) {}
        }
    }

    private void disconnect(String reason) {
        long oldGeneration = generation;
        boolean pending = requestId != null;
        cancel();
        remote = null;
        Link old = link;
        link = null;
        if (old != null) {
            main.removeCallbacks(old.timeout);
            if (old.bound) try { context.unbindService(old); } catch (RuntimeException ignored) {}
        }
        if (!closed) {
            if (pending) listener.failed(oldGeneration, reason);
            listener.unavailable(reason);
        }
    }

    public void close() {
        owner();
        if (closed) return;
        closed = true;
        disconnect("closed");
    }

    private static final class Link implements ServiceConnection {
        final MusicClient owner;
        Link(MusicClient owner) { this.owner = owner; timeout = new BindTimeout(owner, this); }
        boolean bound;
        final Runnable timeout;
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (owner.closed || owner.link != this) return;
            owner.main.removeCallbacks(timeout);
            try {
                IMusicModule candidate = IMusicModule.Stub.asInterface(binder);
                if (candidate == null || candidate.protocolVersion() != BiliMusicContract.VERSION) {
                    owner.disconnect("protocol_mismatch");
                    return;
                }
                owner.remote = candidate;
            } catch (RemoteException | RuntimeException e) {
                owner.disconnect("provider_failed");
                return;
            }
            owner.listener.connected();
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            if (owner.link == this) owner.disconnect("provider_died");
        }
    }
}
