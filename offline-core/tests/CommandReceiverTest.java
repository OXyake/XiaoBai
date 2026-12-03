package com.xiaobai.core;

import android.content.Context;
import android.content.Intent;
import com.xiaobai.module.LocalProtocol;

/** Host-only assertions for the panel command entry gating. */
public final class CommandReceiverTest {
    static int checks;
    static void check(boolean ok, String why) { checks++; if (!ok) throw new AssertionError(why); }

    public static void main(String[] args) {
        CommandReceiver receiver = new CommandReceiver();
        Context context = new Context();
        Intent good = new Intent(LocalProtocol.CORE_COMMAND_ACTION);
        good.putExtra(LocalProtocol.EXTRA_TEXT, "小白小白播放小星星");
        receiver.onReceive(context, good);
        check(context.started != null, "valid command forwarded to the service");
        check(context.started.action == LocalProtocol.CORE_COMMAND_ACTION, "service action set");
        check("小白小白播放小星星".equals(context.started.getStringExtra(LocalProtocol.EXTRA_TEXT)),
                "text preserved");
        context.started = null;

        receiver.onReceive(context, new Intent("other.action")); check(context.started == null, "wrong action ignored");
        receiver.onReceive(context, null); check(context.started == null, "null intent ignored");
        Intent noText = new Intent(LocalProtocol.CORE_COMMAND_ACTION); receiver.onReceive(context, noText);
        check(context.started == null, "missing text ignored");
        Intent blank = new Intent(LocalProtocol.CORE_COMMAND_ACTION); blank.putExtra(LocalProtocol.EXTRA_TEXT, "   ");
        receiver.onReceive(context, blank); check(context.started == null, "blank text ignored");
        Intent longText = new Intent(LocalProtocol.CORE_COMMAND_ACTION);
        longText.putExtra(LocalProtocol.EXTRA_TEXT, repeat(513));
        receiver.onReceive(context, longText); check(context.started == null, "over-length text ignored");
        Intent edge = new Intent(LocalProtocol.CORE_COMMAND_ACTION); edge.putExtra(LocalProtocol.EXTRA_TEXT, repeat(512));
        receiver.onReceive(context, edge); check(context.started != null, "512 chars accepted");
        System.out.println("PASS checks=" + checks);
    }

    private static String repeat(int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) b.append('字');
        return b.toString();
    }
}
