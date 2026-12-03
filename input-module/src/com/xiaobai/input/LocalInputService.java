package com.xiaobai.input;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Log;
import com.xiaobai.module.InputGate;
import com.xiaobai.module.LocalModuleService;
import com.xiaobai.module.LocalProtocol;

/** System-power release and signed wake only. No text, audio, capture or motor IO. */
public final class LocalInputService extends LocalModuleService {
    static final String LEGACY_RELEASE = "com.gowild.action.clickUp_action";
    private final InputGate gate = new InputGate();
    private final BroadcastReceiver stopReceiver = new Release(this, false);
    private final BroadcastReceiver wakeReceiver = new Release(this, true);
    private boolean stopRegistered, wakeRegistered, closed;
    private long sequence;

    @Override public void onCreate() {
        super.onCreate();
        try {
            registerReceiver(stopReceiver, new IntentFilter(LEGACY_RELEASE), "android.permission.DEVICE_POWER", main);
            stopRegistered = true;
        } catch (RuntimeException e) { Log.w("XiaobaiInput", "stop_registration_failed"); }
        try {
            registerReceiver(wakeReceiver, new IntentFilter(LocalProtocol.INPUT_WAKE_ACTION),
                    LocalProtocol.PERMISSION, main);
            wakeRegistered = true;
        } catch (RuntimeException e) { Log.w("XiaobaiInput", "wake_registration_failed"); }
    }
    @Override protected String serviceAction() { return LocalProtocol.INPUT_SERVICE; }
    @Override protected int moduleCapabilities() { return LocalProtocol.CAP_INPUT; }
    @Override protected boolean validate(Bundle request, ParcelFileDescriptor audio) { return false; }
    @Override protected void execute(Bundle request, ParcelFileDescriptor audio) { }
    @Override protected void resetOutput() { }

    private void release(Intent intent, boolean signed, boolean sticky) {
        if (closed || sticky || intent == null || sequence == Long.MAX_VALUE) return;
        // Do not unmarshal extras: event kind, timestamp and serial are locally generated.
        String expected = signed ? LocalProtocol.INPUT_WAKE_ACTION : LEGACY_RELEASE;
        if (!expected.equals(intent.getAction())) return;
        int kind = signed ? LocalProtocol.INPUT_WAKE : LocalProtocol.INPUT_PRESS;
        long now = SystemClock.elapsedRealtime(), serial = ++sequence;
        if (gate.accept(kind, serial, now, now)) publishInput(kind, serial, now);
    }
    @Override public void onDestroy() {
        if (closed) return;
        closed = true; gate.close();
        if (stopRegistered) { stopRegistered = false; unregister(stopReceiver); }
        if (wakeRegistered) { wakeRegistered = false; unregister(wakeReceiver); }
        super.onDestroy();
    }
    private void unregister(BroadcastReceiver receiver) {
        try { unregisterReceiver(receiver); }
        catch (RuntimeException e) { Log.w("XiaobaiInput", "receiver_cleanup_failed"); }
    }
    private static final class Release extends BroadcastReceiver {
        final LocalInputService owner; final boolean signed;
        Release(LocalInputService owner, boolean signed) { this.owner = owner; this.signed = signed; }
        @Override public void onReceive(Context context, Intent intent) {
            owner.release(intent, signed, isInitialStickyBroadcast());
        }
    }
}
