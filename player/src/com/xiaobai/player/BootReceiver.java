package com.xiaobai.player;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "XiaobaiPlayer";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? "" : intent.getAction();
        Log.i(TAG, "BootReceiver received action: " + action);
        try {
            Intent svc = new Intent(context, PlayerService.class);
            context.startService(svc);
            Log.i(TAG, "PlayerService auto-started on boot.");
        } catch (Exception e) {
            Log.e(TAG, "Failed to start PlayerService: " + e.getMessage());
        }
    }
}
