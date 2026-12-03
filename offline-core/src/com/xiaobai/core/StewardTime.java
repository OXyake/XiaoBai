package com.xiaobai.core;

import java.util.Calendar;
import java.util.TimeZone;

/** Civil-time rules, API19 compatible. No fixed 24-hour arithmetic for recurrence. */
public final class StewardTime {
    private StewardTime() { }
    static Calendar calendar(long now, TimeZone zone) {
        Calendar c = Calendar.getInstance(zone); c.setTimeInMillis(now); return c;
    }
    public static long at(long now, TimeZone zone, int dayOffset, int hour, int minute) {
        if (hour < 0 || hour > 23 || minute < 0 || minute > 59 || dayOffset < 0 || dayOffset > 2)
            throw new IllegalArgumentException("invalid_time");
        Calendar c = calendar(now, zone);
        c.add(Calendar.DATE, dayOffset);
        c.set(Calendar.HOUR_OF_DAY, hour); c.set(Calendar.MINUTE, minute);
        c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        // Reject DST gaps rather than silently moving an alarm to a different time.
        long result = c.getTimeInMillis();
        if (c.get(Calendar.HOUR_OF_DAY) != hour || c.get(Calendar.MINUTE) != minute)
            throw new IllegalArgumentException("nonexistent_local_time");
        return result;
    }
    public static long next(long now, TimeZone zone, int hour, int minute) {
        for (int d = 0; d <= 2; d++) {
            try { long t = at(now, zone, d, hour, minute); if (t > now) return t; }
            catch (IllegalArgumentException gap) { /* Skip an absent civil hour. */ }
        }
        throw new IllegalArgumentException("no_next_time");
    }
    public static long nextHour(long now, TimeZone zone) {
        Calendar c = calendar(now, zone);
        c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        c.add(Calendar.HOUR_OF_DAY, 1); return c.getTimeInMillis();
    }
    public static boolean quiet(long now, TimeZone zone, int start, int end) {
        if (start < 0 || start >= 1440 || end < 0 || end >= 1440 || start == end)
            throw new IllegalArgumentException("invalid_quiet_window");
        Calendar c = calendar(now, zone);
        int m = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE);
        return start < end ? m >= start && m < end : m >= start || m < end;
    }
    public static String display(long at, TimeZone zone) {
        Calendar c = calendar(at, zone);
        return (c.get(Calendar.MONTH) + 1) + "月" + c.get(Calendar.DAY_OF_MONTH) + "日"
                + c.get(Calendar.HOUR_OF_DAY) + "点" + c.get(Calendar.MINUTE) + "分";
    }
}
