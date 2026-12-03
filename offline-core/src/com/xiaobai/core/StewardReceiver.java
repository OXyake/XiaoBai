package com.xiaobai.core;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Protected system broadcasts only; no externally exported command surface. */
public final class StewardReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context,Intent intent) {
        if (intent==null) return;
        String action=intent.getAction();
        if (Intent.ACTION_TIME_CHANGED.equals(action) || Intent.ACTION_TIMEZONE_CHANGED.equals(action))
            context.startService(new Intent(context,CoreService.class).setAction(AndroidSteward.CHANGED));
        else if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(action))
            context.startService(new Intent(context,CoreService.class).setAction(AndroidSteward.RECOVER));
    }
}
