package com.xiaobai.core;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Local, bounded long-term memory. Facts stay on the device: no network, no transcript
 * storage. Text rules live in MemoryFacts so they can be tested without a Context.
 */
public final class MemoryStore implements LocalRouter.Extension {
    private final SharedPreferences prefs;
    private final LocalRouter.Extension next;

    public MemoryStore(Context context, LocalRouter.Extension next) {
        this.prefs = context.getSharedPreferences("memory", Context.MODE_PRIVATE);
        this.next = next;
        migrateLegacyName();
    }

    /** Earlier builds stored "记住我叫X" as a generic note; promote it once. */
    private void migrateLegacyName() {
        if (!prefs.getString(MemoryFacts.NAME, "").isEmpty()) return;
        String note = MemoryFacts.clean(prefs.getString(MemoryFacts.NOTE, ""));
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^我叫([一-龥A-Za-z0-9]{1,10})$").matcher(note);
        if (m.matches()) prefs.edit().putString(MemoryFacts.NAME, m.group(1)).apply();
    }

    @Override public Decision route(String text, boolean admitted, boolean woke, long wallMs) {
        String key = MemoryFacts.keyOf(text);
        if (key != null) {
            String value = MemoryFacts.valueOf(text);
            if (value != null && !value.isEmpty()) {
                prefs.edit().putString(key, value).apply();
                return new Decision("reply", "记住啦，" + MemoryFacts.confirm(key, value), "", 0, woke);
            }
        }
        String ask = MemoryFacts.questionKey(text);
        if (ask != null) {
            if ("*".equals(ask)) return new Decision("reply", summarise(), "", 0, woke);
            return new Decision("reply", MemoryFacts.answer(ask, prefs.getString(ask, "")), "", 0, woke);
        }
        return next == null ? null : next.route(text, admitted, woke, wallMs);
    }

    private String summarise() {
        StringBuilder sb = new StringBuilder();
        add(sb, "你叫", MemoryFacts.NAME);
        add(sb, "你喜欢", MemoryFacts.LIKE);
        add(sb, "你不喜欢", MemoryFacts.DISLIKE);
        add(sb, "你住在", MemoryFacts.HOME);
        add(sb, "你的生日是", MemoryFacts.BIRTHDAY);
        add(sb, "你让我记住", MemoryFacts.NOTE);
        if (sb.length() == 0) return "我还没记住你的事情，告诉我一句我就记下来。";
        return "我记得：" + sb + "。";
    }

    private void add(StringBuilder out, String label, String key) {
        String value = prefs.getString(key, "");
        if (value.isEmpty()) return;
        if (out.length() > 0) out.append("，");
        out.append(label).append(value);
    }
}
