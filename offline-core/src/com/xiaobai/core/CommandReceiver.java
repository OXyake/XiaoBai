package com.xiaobai.core;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import com.xiaobai.module.LocalProtocol;

/**
 * Signature-protected text-command entry for the local operator panel.
 * Commands re-enter through controller.accept() — the exact same routing,
 * wake rules and safety gates as voice. Senders must hold
 * com.xiaobai.permission.LOCAL_MODULE (signature), so only this suite's
 * signed apps and the operator console can reach it.
 */
public final class CommandReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !LocalProtocol.CORE_COMMAND_ACTION.equals(intent.getAction())) return;
        String text = intent.getStringExtra(LocalProtocol.EXTRA_TEXT);
        if (text == null) return;
        text = text.trim();
        if (text.isEmpty() || text.length() > 512) return;
        context.startService(new Intent(context, CoreService.class)
                .setAction(LocalProtocol.CORE_COMMAND_ACTION)
                .putExtra(LocalProtocol.EXTRA_TEXT, text));
    }
}
