package com.xiaobai.module;

import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

/** Signed local Binder boundary: bounded commands, one owner, death cleanup. */
public abstract class LocalModuleService extends Service {
    protected final Handler main = new Handler(Looper.getMainLooper());
    private final CommandGate gate = new CommandGate();
    private final Set<CommandTask> pending = new HashSet<CommandTask>();
    private final Endpoint endpoint = new Endpoint(this);
    private ILocalEvents callback;
    private IBinder.DeathRecipient death;
    private String session;
    private int ownerUid = -1;
    private long epoch;
    private boolean destroyed;
    private boolean resetting;

    protected abstract String serviceAction();
    protected abstract int moduleCapabilities();
    protected abstract boolean validate(Bundle request, ParcelFileDescriptor audio);
    protected abstract void execute(Bundle request, ParcelFileDescriptor audio);
    protected abstract void resetOutput();
    /** Authenticated command boundary, before main-queue dispatch. Default is inert. */
    protected void commandBoundary(Bundle request) { }
    /** Binder loss/close must fence asynchronous hardware before queued cleanup. */
    protected void sessionInvalidated() { }
    protected void sessionOpened() { }

    @Override public IBinder onBind(Intent intent) {
        return intent != null && serviceAction().equals(intent.getAction()) ? endpoint : null;
    }
    private void caller() {
        enforceCallingOrSelfPermission(LocalProtocol.PERMISSION, "Signed local module caller required");
        if (getPackageManager().checkSignatures(Binder.getCallingUid(), getApplicationInfo().uid)
                != PackageManager.SIGNATURE_MATCH) throw new SecurityException("Module signature mismatch");
    }
    private synchronized boolean openSession(String id, ILocalEvents events) {
        caller();
        if (destroyed || resetting || events == null || !gate.open(id)) return false;
        session = id; ownerUid = Binder.getCallingUid(); callback = events;
        long currentEpoch = ++epoch;
        death = new ClientDeath(this, currentEpoch);
        try { events.asBinder().linkToDeath(death, 0); }
        catch (RemoteException e) { clearSession(); return false; }
        sessionOpened();
        return true;
    }
    private static boolean primitives(Bundle value) {
        if (value == null || value.size() < 7 || value.size() > 16 || value.hasFileDescriptors()) return false;
        for (String key : value.keySet()) {
            Object field = value.get(key);
            switch (key) {
                case "version": case "op": case "face": case "delta": case "target":
                    if (!(field instanceof Integer)) return false; break;
                case "generation": case "sequence": case "deadline_ms": case "bytes":
                    if (!(field instanceof Long)) return false; break;
                case "url":
                    if (!(field instanceof String) || ((String)field).length() > 4096) return false; break;
                case "scene_mode":
                    if (value.getInt("op", 0) != LocalProtocol.SCENE || !(field instanceof String)
                            || !("music".equals(field) || "speech".equals(field)
                            || "paused".equals(field) || "idle".equals(field))) return false; break;
                case "session": case "request_id": case "text": case "motion_cue": case "resume_key":
                    if (!(field instanceof String) || ((String)field).length() > 512) return false; break;
                case "speech": case "duck": case "resume":
                    if (!(field instanceof Boolean)) return false; break;
                default: return false;
            }
        }
        return value.getInt("version", 0) == LocalProtocol.VERSION;
    }
    /** The caller only sees a boolean, so record why the command was refused. */
    private boolean reject(Bundle request, String where) {
        if (request == null) { Log.i("XiaobaiModule", "REJECT " + where + " null"); return false; }
        Log.i("XiaobaiModule", "REJECT " + where + " op=" + request.getInt("op", 0)
                + " token=" + request.getLong("generation", 0)
                + " seq=" + request.getLong("sequence", 0)
                + " gateGen=" + gate.generation()
                + " cb=" + (callback != null)
                + " sameUid=" + (Binder.getCallingUid() == ownerUid)
                + " pending=" + pending.size());
        return false;
    }
    private synchronized boolean enqueue(Bundle request, ParcelFileDescriptor audio) {
        ParcelFileDescriptor owned = null;
        try {
            caller();
            if (destroyed || callback == null || Binder.getCallingUid() != ownerUid || pending.size() >= 32
                    || !primitives(request) || !validate(request, audio)) return reject(request, "enqueue");
            Bundle copy = new Bundle(request);
            if (!gate.accept(copy.getString("session"), copy.getLong("generation", 0),
                    copy.getLong("sequence", 0), copy.getString("request_id"), SystemClock.elapsedRealtime(),
                    copy.getLong("deadline_ms", -1))) return reject(copy, "gate");
            commandBoundary(copy);
            if (audio != null) owned = audio.dup();
            CommandTask task = new CommandTask(this, copy, owned, epoch);
            pending.add(task);
            if (!main.post(task)) { task.dispose(); return false; }
            return true;
        } catch (SecurityException e) { closeFd(owned); throw e; }
        catch (IOException | RuntimeException e) { closeFd(owned); return false; }
        finally { closeFd(audio); }
    }
    private synchronized void closeSession(String id) {
        caller();
        if (Binder.getCallingUid() != ownerUid || session == null || !session.equals(id)) return;
        resetting = true;
        long resetEpoch = ++epoch; clearSession(); main.post(new ResetTask(this, resetEpoch));
    }
    private void clearSession() {
        sessionInvalidated();
        if (callback != null && death != null) callback.asBinder().unlinkToDeath(death, 0);
        callback = null; death = null; session = null; ownerUid = -1; gate.close();
    }
    private synchronized void clientDied(long oldEpoch) {
        if (oldEpoch != epoch) return;
        resetting = true;
        long resetEpoch = ++epoch; clearSession(); main.post(new ResetTask(this, resetEpoch));
    }
    protected final void publish(Bundle request, int state, String reason) {
        ILocalEvents target;
        long targetEpoch;
        synchronized (this) {
            if (destroyed || callback == null || request == null || !session.equals(request.getString("session"))
                    || request.getLong("generation", 0) < gate.generation()) return;
            target = callback; targetEpoch = epoch;
        }
        Bundle event = new Bundle();
        event.putInt("version", LocalProtocol.VERSION); event.putString("session", request.getString("session"));
        event.putString("request_id", request.getString("request_id"));
        event.putLong("generation", request.getLong("generation")); event.putInt("state", state);
        event.putInt("op", request.getInt("op")); event.putBoolean("speech", request.getBoolean("speech", false));
        // Live media state must survive the whitelist: the core decides duck-resume vs next-track from it.
        event.putBoolean("media_alive", request.getBoolean("media_alive", true));
        event.putString("reason", reason == null ? "" : reason.substring(0, Math.min(64, reason.length())));
        try { target.onEvent(event); } catch (RemoteException e) { clientDied(targetEpoch); }
    }
    /** Unsolicited input is confined to the current signed session; never buffered. */
    protected final synchronized boolean publishInput(int kind, long sequence, long elapsedMs) {
        if (destroyed || resetting || callback == null || (moduleCapabilities() & LocalProtocol.CAP_INPUT) == 0
                || (kind != LocalProtocol.INPUT_STOP && kind != LocalProtocol.INPUT_WAKE && kind != LocalProtocol.INPUT_PRESS)
                || sequence < 1 || elapsedMs < 0) return false;
        Bundle event = new Bundle();
        event.putInt("version", LocalProtocol.VERSION); event.putString("session", session);
        event.putInt("op", LocalProtocol.INPUT); event.putInt("kind", kind);
        event.putLong("sequence", sequence); event.putLong("elapsed_ms", elapsedMs);
        try { callback.onEvent(event); return true; }
        catch (RemoteException e) { clientDied(epoch); return false; }
    }
    private static void closeFd(ParcelFileDescriptor fd) {
        if (fd != null) try { fd.close(); } catch (IOException ignored) { }
    }
    @Override public void onDestroy() {
        synchronized (this) {
            destroyed = true; epoch++; clearSession();
            for (CommandTask task : new ArrayList<CommandTask>(pending)) task.dispose();
        }
        main.removeCallbacksAndMessages(null); resetOutput(); super.onDestroy();
    }
    private static final class Endpoint extends ILocalModule.Stub {
        final LocalModuleService owner;
        Endpoint(LocalModuleService owner) { this.owner = owner; }
        @Override public int protocolVersion() { owner.caller(); return LocalProtocol.VERSION; }
        @Override public int capabilities() { owner.caller(); return owner.moduleCapabilities(); }
        @Override public boolean open(String session, ILocalEvents events) { return owner.openSession(session, events); }
        @Override public boolean command(Bundle request, ParcelFileDescriptor audio) { return owner.enqueue(request, audio); }
        @Override public void close(String session) { owner.closeSession(session); }
    }
    private static final class ClientDeath implements IBinder.DeathRecipient {
        final LocalModuleService owner; final long epoch;
        ClientDeath(LocalModuleService owner, long epoch) { this.owner = owner; this.epoch = epoch; }
        @Override public void binderDied() { owner.clientDied(epoch); }
    }
    private static final class ResetTask implements Runnable {
        final LocalModuleService owner; final long epoch;
        ResetTask(LocalModuleService owner, long epoch) { this.owner = owner; this.epoch = epoch; }
        @Override public void run() {
            synchronized (owner) { if (owner.destroyed || owner.epoch != epoch) return; }
            try { owner.resetOutput(); }
            finally { synchronized (owner) { if (owner.epoch == epoch) owner.resetting = false; } }
        }
    }
    private static final class CommandTask implements Runnable {
        final LocalModuleService owner; final Bundle request; final long epoch;
        ParcelFileDescriptor audio;
        CommandTask(LocalModuleService owner, Bundle request, ParcelFileDescriptor audio, long epoch) {
            this.owner = owner; this.request = request; this.audio = audio; this.epoch = epoch;
        }
        void dispose() { closeFd(audio); audio = null; owner.pending.remove(this); }
        @Override public void run() {
            try {
                synchronized (owner) {
                    if (owner.destroyed || owner.epoch != epoch || request.getLong("generation") < owner.gate.generation()
                            || SystemClock.elapsedRealtime() > request.getLong("deadline_ms")) return;
                }
                owner.publish(request, LocalProtocol.ACCEPTED, "queued");
                owner.execute(request, audio);
            } catch (RuntimeException e) { owner.publish(request, LocalProtocol.FAILED, "module_error"); }
            finally { synchronized (owner) { dispose(); } }
        }
    }
}
