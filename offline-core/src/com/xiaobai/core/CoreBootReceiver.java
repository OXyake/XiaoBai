package com.xiaobai.core;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Boot is silent; listening persists only after the user enables it. */
public final class CoreBootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        // Restore persisted alarms even when microphone listening is disabled.
        context.startService(new Intent(context, CoreService.class).setAction(AndroidSteward.RECOVER));
        if (context.getSharedPreferences("core", Context.MODE_PRIVATE).getBoolean("enabled", false)) {
            // The boot entry uses the display module's quiet face home, never the text console.
            if (startDisplayModule(context)) return;
            context.startActivity(new Intent(context, CoreActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
    }
    /** Bring up the display module's face panel; fall back to the local console if it is absent. */
    private static boolean startDisplayModule(Context context) {
        try {
            Intent intent = new Intent();
            intent.setClassName("com.xiaobai.hardware", "com.xiaobai.hardware.SceneActivity");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.putExtra("face", 102);
            intent.putExtra("scene_mode", "idle");
            context.startActivity(intent);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
