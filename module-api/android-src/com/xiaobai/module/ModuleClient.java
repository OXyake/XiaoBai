package com.xiaobai.module;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.os.SystemClock;
import java.util.List;
import java.util.UUID;

/** Capability-based local Binder client; all public methods use one main owner. */
public final class ModuleClient implements ServiceConnection {
    public interface Listener { void connected(int capabilities); void unavailable(String reason); void event(Bundle event); }
    private final Context context;
    private final Handler main;
    private final Listener listener;
    /** Regenerated on every (re)connect: the module gate holds at most one id. */
    private String session = UUID.randomUUID().toString();
    private final ILocalEvents callback;
    private final Runnable connectDeadline;
    private ILocalModule remote;
    private boolean bound;
    private volatile boolean closed;
    private long sequence;
    private int capabilities;
    private int pendingEvents;
    private boolean inputService;
    private String action;
    private int retries;
    private static final int MAX_RETRIES = 30;
    private static final long RETRY_DELAY_MS = 1500L;

    public ModuleClient(Context context, Handler main, Listener listener) {
        this.context = context.getApplicationContext(); this.main = main; this.listener = listener;
        callback = new Callbacks(this); connectDeadline = new ConnectionTimeout(this);
    }
    public boolean connect(String serviceAction) {
        if (closed || bound || (!LocalProtocol.AUDIO_SERVICE.equals(serviceAction)
                && !LocalProtocol.HARDWARE_SERVICE.equals(serviceAction)
                && !LocalProtocol.INPUT_SERVICE.equals(serviceAction))) return false;
        inputService = LocalProtocol.INPUT_SERVICE.equals(serviceAction);
        action = serviceAction;
        // A rejected/ wedged peer may still hold our previous session id; a fresh
        // one plus an explicit close is what clears its command gate.
        session = UUID.randomUUID().toString();
        PackageManager packages = context.getPackageManager();
        List<ResolveInfo> matches = packages.queryIntentServices(new Intent(serviceAction), PackageManager.GET_META_DATA);
        ServiceInfo selected = null;
        for (ResolveInfo result : matches) {
            ServiceInfo info = result.serviceInfo;
            if (info == null || !info.exported || !info.enabled || !info.applicationInfo.enabled
                    || !LocalProtocol.PERMISSION.equals(info.permission) || info.metaData == null
                    || info.metaData.getInt(LocalProtocol.META_VERSION, 0) != LocalProtocol.VERSION
                    || packages.checkSignatures(context.getPackageName(), info.packageName) != PackageManager.SIGNATURE_MATCH)
                continue;
            if (selected != null) { listener.unavailable("provider_ambiguous"); return false; }
            selected = info;
        }
        if (selected == null) { listener.unavailable("provider_missing"); return false; }
        Intent target = new Intent(serviceAction).setComponent(new ComponentName(selected.packageName, selected.name));
        try {
            bound = context.bindService(target, this, Context.BIND_AUTO_CREATE);
            if (bound) main.postDelayed(connectDeadline, 5000L);
            else listener.unavailable("bind_failed");
        } catch (RuntimeException e) { bound = false; listener.unavailable("bind_failed"); }
        return bound;
    }
    @Override public void onServiceConnected(ComponentName component, IBinder binder) {
        if (closed || !bound) return;
        main.removeCallbacks(connectDeadline);
        try {
            ILocalModule value = ILocalModule.Stub.asInterface(binder);
            if (value == null || value.protocolVersion() != LocalProtocol.VERSION || !value.open(session, callback))
                throw new RemoteException();
            remote = value; capabilities = value.capabilities(); retries = 0; listener.connected(capabilities);
            if (!pending.isEmpty()) main.postDelayed(replay, 150L);
        } catch (RemoteException | RuntimeException e) { disconnect("provider_rejected"); }
    }
    @Override public void onServiceDisconnected(ComponentName component) { disconnect("provider_died"); }
    public boolean ready() { return remote != null && !closed; }
    public int capabilities() { return capabilities; }
    private final java.util.ArrayDeque<Bundle> pending = new java.util.ArrayDeque<Bundle>();
    private final Runnable replay = new Runnable() {
        @Override public void run() {
            if (closed || !ready()) return;
            while (!pending.isEmpty()) {
                Bundle parked = pending.poll();
                long deadline = parked.getLong("deadline_ms", 0L);
                if (deadline > 0L && SystemClock.elapsedRealtime() > deadline) continue;
                Bundle copy = new Bundle(parked);
                copy.putLong("sequence", ++sequence);
                copy.putString("request_id", java.util.UUID.randomUUID().toString());
                copy.putLong("deadline_ms", SystemClock.elapsedRealtime() + 5000L);
                try { remote.command(copy, null); }
                catch (RemoteException | RuntimeException e) {
                    pending.addFirst(copy);
                    disconnect("transport_failed");
                    return;
                }
            }
        }
    };
    public boolean send(Bundle fields, ParcelFileDescriptor audio) {
        if (!ready()) return false;
        Bundle request = new Bundle(fields);
        request.putInt("version", LocalProtocol.VERSION);
        request.putString("session", session);
        request.putLong("sequence", ++sequence);
        request.putString("request_id", UUID.randomUUID().toString());
        request.putLong("deadline_ms", SystemClock.elapsedRealtime() + 5000L);
        try {
            boolean queued = remote.command(request, audio);
            if (!queued) {
                // A held gate or a restart must not swallow the command: park it and
                // replay once the peer accepts sessions again (file descriptors cannot
                // be replayed, so only metadata requests are queued).
                if (audio == null && pending.size() < 8) pending.add(request);
                listener.unavailable("command_rejected"); retry();
            }
            return queued;
        } catch (RemoteException | RuntimeException e) { disconnect("transport_failed"); return false; }
    }
    /** Transient peer state (a held gate, a restart) must not mute the robot forever. */
    private void retry() {
        if (closed || retries >= MAX_RETRIES) return;
        disconnect("command_rejected");
    }
    private void disconnect(String reason) {
        main.removeCallbacks(connectDeadline);
        ILocalModule previous = remote;
        remote = null; capabilities = 0;
        if (previous != null) {
            // Release the peer's single session before it sees a new id, otherwise
            // its gate rejects the reconnect.
            try { previous.close(session); } catch (RemoteException | RuntimeException ignored) { }
        }
        if (bound) { bound = false; try { context.unbindService(this); } catch (RuntimeException ignored) { } }
        if (!closed) listener.unavailable(reason);
        if (!closed && isTransient(reason)) scheduleRetry();
    }
    private static boolean isTransient(String reason) {
        return "command_rejected".equals(reason) || "transport_failed".equals(reason)
                || "provider_died".equals(reason) || "provider_rejected".equals(reason)
                || "bind_timeout".equals(reason) || "bind_failed".equals(reason);
    }
    private void scheduleRetry() {
        if (action == null || retries++ >= MAX_RETRIES) return;
        main.postDelayed(new RetryTask(this), RETRY_DELAY_MS);
    }
    public void close() {
        if (closed) return; closed = true;
        if (remote != null) try { remote.close(session); } catch (RemoteException ignored) { }
        disconnect("closed");
    }
    private static final class Callbacks extends ILocalEvents.Stub {
        final ModuleClient owner;
        Callbacks(ModuleClient owner) { this.owner = owner; }
        @Override public void onEvent(Bundle event) {
            if (!owner.inputService) {
                // Preserve existing audio/hardware callback behavior.
                if (event == null || event.size() > 16) return;
                owner.main.post(new EventTask(owner, new Bundle(event), false));
                return;
            }
            synchronized (owner) {
                if (owner.closed || owner.pendingEvents >= 32) return;
                try {
                    if (event == null || event.size() > 16 || event.hasFileDescriptors()) return;
                    Bundle copy = new Bundle(event);
                    // Only small primitive callback fields cross onto the owner queue.
                    for (String key : copy.keySet()) {
                        Object value = copy.get(key);
                        if (!(value instanceof Integer || value instanceof Long || value instanceof Boolean
                                || value instanceof String && ((String)value).length() <= 512)) return;
                    }
                    owner.pendingEvents++;
                    if (!owner.main.post(new EventTask(owner, copy, true))) owner.pendingEvents--;
                } catch (RuntimeException ignored) { }
            }
        }
    }
    private static final class EventTask implements Runnable {
        final ModuleClient owner; final Bundle event; final boolean counted;
        EventTask(ModuleClient owner, Bundle event, boolean counted) { this.owner = owner; this.event = event; this.counted = counted; }
        @Override public void run() {
            if (counted) synchronized (owner) { owner.pendingEvents--; }
            if (!owner.closed && owner.ready() && owner.session.equals(event.getString("session"))
                    && event.getInt("version", 0) == LocalProtocol.VERSION) owner.listener.event(event);
        }
    }
    private static final class RetryTask implements Runnable {
        final ModuleClient owner;
        RetryTask(ModuleClient owner) { this.owner = owner; }
        @Override public void run() {
            if (owner.closed || owner.ready() || owner.bound || owner.action == null) return;
            owner.connect(owner.action);
        }
    }
    private static final class ConnectionTimeout implements Runnable {
        final ModuleClient owner;
        ConnectionTimeout(ModuleClient owner) { this.owner = owner; }
        @Override public void run() { if (!owner.ready()) owner.disconnect("bind_timeout"); }
    }
}
