package com.xiaobai.core;

import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Anchored, bounded voice grammar. Quoted/negated/background text never creates alarms. */
public final class StewardCommand {
    public final String kind;
    public long at, id;
    public int hour, minute, start, end;
    public boolean daily;
    public String label = "";
    public String error = "";
    private StewardCommand(String kind) { this.kind = kind; }
    private static final String N = "([0-9]{1,3}|[零〇一二两三四五六七八九十]{1,3})";
    private static final String TIME = "(凌晨|早上|上午|中午|下午|晚上)?" + N + "(?:点|:|：)(半|一刻|三刻|" + N + "分?)?";
    private static final Pattern CREATE = Pattern.compile("^(?:帮我|给我)?(?:设置|设定|设|定|定个|设个)?(?:一个|个)?(今天|明天|后天|每天)?"
            + TIME + "(?:的)?(?:闹钟|叫我起床|叫醒我|叫一下我|叫我|喊我|提醒我)?(.{0,20})$");
    private static final Pattern RELATIVE = Pattern.compile("^(?:帮我|给我)?" + N + "分钟后(?:提醒我|叫我|设闹钟|设个闹钟)(.{0,40})$");
    private static final Pattern DELETE = Pattern.compile("^(?:取消|删除)(?:第)?" + N + "(?:号|个)?闹钟$");
    private static final Pattern WINDOW = Pattern.compile("^夜间勿扰(?:设为|设置为|从)?" + N + "点到" + N + "点$");
    // "设置七点闹钟然后删除所有闹钟" — a second command must never be folded into the
    // alarm label; the whole sentence is refused so nothing is created unseen.
    private static final Pattern COMPOUND = Pattern.compile(
            "(?:然后|之后|接着|顺便|顺手|并且|同时|还要|另外)[^，,。]{0,8}?"
            + "(?:删除|删掉|删了|删|取消|关闭|关掉|停止|查询|查看|看看|设置|设定|设个|新建|建立|打开|开启)");
    public static int number(String s) {
        if (s == null) return 0;
        if (s.matches("[0-9]+")) return Integer.parseInt(s);
        s = s.replace('两', '二').replace('〇', '零');
        String digits = "零一二三四五六七八九";
        if (s.length() == 1 && digits.indexOf(s) >= 0) return digits.indexOf(s);
        if (s.matches("[一二三四五六七八九]?十[一二三四五六七八九]?")) {
            int p = s.indexOf('十');
            return (p == 0 ? 1 : digits.indexOf(s.charAt(0))) * 10
                    + (p == s.length() - 1 ? 0 : digits.indexOf(s.charAt(p + 1)));
        }
        if (s.matches("零[一二三四五六七八九]")) return digits.indexOf(s.charAt(1));
        throw new IllegalArgumentException("invalid_number");
    }
    public static StewardCommand parse(String raw, long now, TimeZone zone) {
        if (raw == null || raw.length() > 128) return null;
        String t = raw.trim().replaceAll("[ \t]+", "")
                .replaceFirst("^(?:请你|请|麻烦你)*(?:" + LocalRouter.WAKE_NAMES + ")?(?:请你|请|麻烦你)*", "")
                .replaceFirst("(?:" + LocalRouter.WAKE_NAMES + ")[呀啊吧哦了]*$", "")
                .replaceFirst("[呀啊吧哦了]+$", "");
        // "提醒我明天早上七点开会" — the reminder verb may lead the sentence.
        boolean remindLead = t.matches("^(?:请)?(?:记得|提醒我|提醒一下我).*");
        t = t.replaceFirst("^(?:请)?(?:记得|提醒我|提醒一下我)", "");
        if (t.matches("查询闹钟|查看闹钟|有哪些闹钟|我的闹钟|闹钟列表|闹钟|闹钟呢|闹钟几点|闹钟有几个|有几个闹钟|有闹钟吗|看看闹钟|闹钟还有几个")) return new StewardCommand("list");
        if (t.matches("取消所有闹钟|删除所有闹钟")) return new StewardCommand("clear");
        if (t.matches("停止闹钟|关闭闹钟|关掉闹钟|停止响铃|我醒了?|起床了?")) return new StewardCommand("dismiss");
        if (t.matches("稍后提醒|再睡五分钟|再睡5分钟|五分钟后再叫我|5分钟后再叫我")) return new StewardCommand("snooze");
        if (t.matches("开启整点报时|打开整点报时")) return new StewardCommand("hourly_on");
        if (t.matches("关闭整点报时|取消整点报时")) return new StewardCommand("hourly_off");
        if (t.matches("开启夜间勿扰|打开夜间勿扰")) return new StewardCommand("dnd_on");
        if (t.matches("关闭夜间勿扰|取消夜间勿扰|关闭勿扰|退出勿扰")) return new StewardCommand("dnd_off");
        if (t.matches("开启勿扰|打开勿扰|晚安|我要睡觉了")) return new StewardCommand("quiet_now");
        if (t.matches("查询勿扰|勿扰状态|查询管家设置")) return new StewardCommand("settings");
        // One sentence, one action: refuse compound requests instead of silently dropping the
        // second half (that lost "然后删除所有闹钟" and created an alarm labelled with it).
        if (COMPOUND.matcher(t).find()) return null;
        StewardCommand c;
        Matcher m = DELETE.matcher(t);
        if (m.matches()) {
            c = new StewardCommand("delete");
            try { c.id = number(m.group(1)); } catch (IllegalArgumentException e) { c.error = "请说有效的闹钟编号。"; }
            return c;
        }
        m = WINDOW.matcher(t);
        if (m.matches()) {
            c = new StewardCommand("window");
            try {
                c.start = number(m.group(1)) * 60; c.end = number(m.group(2)) * 60;
                StewardTime.quiet(now, zone, c.start, c.end);
            } catch (IllegalArgumentException e) { c.error = "勿扰时间请使用不同的零到二十三点。"; }
            return c;
        }
        m = RELATIVE.matcher(t);
        if (m.matches()) {
            c = new StewardCommand("create");
            c.label = m.group(2).trim();
            try {
                int minutes = number(m.group(1));
                if (minutes < 1 || minutes > 120) throw new IllegalArgumentException();
                c.at = now + minutes * 60000L; c.hour = -1;
            } catch (IllegalArgumentException e) { c.error = "定时提醒支持一到一百二十分钟，请用数字或简单中文数字。"; }
            return c;
        }
        m = CREATE.matcher(t);
        if (!m.matches()) return null;
        // A bare "三点了" is a statement, not a request; the alarm must be explicit.
        boolean explicit = t.matches(".*(?:闹钟|叫我|喊我|提醒我|叫醒我|叫我起床).*");
        String extra = m.group(6) == null ? "" : m.group(6).replaceFirst("[呀啊吧哦了呢]+$", "").trim();
        if (extra.isEmpty() && !explicit) return null;
        c = new StewardCommand("create");
        try {
            String day = m.group(1), period = m.group(2), tail = m.group(4);
            c.label = extra.replaceFirst("^(?:然后|再|之后|接着|顺便)[，,、\\s]*", "").trim();
            c.hour = number(m.group(3));
            c.minute = "半".equals(tail) ? 30 : "一刻".equals(tail) ? 15 : "三刻".equals(tail) ? 45 : number(m.group(5));
            if (period != null) {
                if (c.hour < 1 || c.hour > 12) throw new IllegalArgumentException();
                if (period.matches("下午|晚上")) c.hour = c.hour % 12 + 12;
                else if (period.matches("凌晨|早上|上午")) c.hour %= 12;
                else if (period.equals("中午") && c.hour < 11) c.hour = c.hour % 12 + 12;
            }
            if (c.hour > 23 || c.minute > 59) throw new IllegalArgumentException();
            c.daily = "每天".equals(day);
            c.at = day == null || c.daily ? StewardTime.next(now, zone, c.hour, c.minute)
                    : StewardTime.at(now, zone, "明天".equals(day) ? 1 : "后天".equals(day) ? 2 : 0, c.hour, c.minute);
            if (c.at <= now) { c.error = "这个时间已经过去，请指定明天或更晚的时间。"; }
        } catch (IllegalArgumentException e) { c.error = "闹钟时间无效，请说例如明天早上七点半的闹钟。"; }
        return c;
    }
    public boolean ringResponse() { return "dismiss".equals(kind) || "snooze".equals(kind); }
}
