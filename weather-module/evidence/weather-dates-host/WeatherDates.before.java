package com.xiaobai.module;

import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Calendar arithmetic, never 24h arithmetic: supports midnight, leap days and DST. */
public final class WeatherDates {
    private WeatherDates() { }
    public static TimeZone zone(String id) {
        if (id != null) for (String value : TimeZone.getAvailableIDs())
            if (id.equals(value)) return TimeZone.getTimeZone(id);
        throw new IllegalArgumentException("invalid_timezone");
    }
    private static SimpleDateFormat format(TimeZone zone) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        f.setTimeZone(zone); f.setLenient(false); return f;
    }
    public static String today(long now, String zone) { return format(zone(zone)).format(new Date(now)); }
    public static String plus(String date, int days) {
        TimeZone utc = TimeZone.getTimeZone("UTC");
        ParsePosition p = new ParsePosition(0);
        Date value = date == null ? null : format(utc).parse(date, p);
        if (value == null || date.length() != 10 || p.getIndex() != 10
                || !format(utc).format(value).equals(date)) throw new IllegalArgumentException("invalid_date");
        Calendar c = Calendar.getInstance(utc, Locale.US); c.setTime(value); c.add(Calendar.DATE, days);
        return format(utc).format(c.getTime());
    }
    public static final class Range {
        public final int offset, days;
        public final String date;
        public Range(int offset, int days, String date) {
            if (offset < 0 || days < 1 || days > WeatherContract.MAX_DAYS
                    || offset + days > WeatherContract.HORIZON) throw new IllegalArgumentException("date_out_of_range");
            this.offset = offset; this.days = days; this.date = date;
        }
    }
    private static int number(String value) {
        if (value.matches("[0-9]+")) return Integer.parseInt(value);
        if ("两".equals(value)) return 2;
        return "零一二三四五六七八九十".indexOf(value);
    }
    /** Relative ranges are evaluated again by the provider in the destination timezone. */
    public static Range parse(String text, String timezone, long now) {
        if (text == null || text.length() > 512) throw new IllegalArgumentException("invalid_text");
        String t = text.replaceAll("\\s+", "");
        if (t.contains("昨天") || t.contains("前天") || t.contains("上周"))
            throw new IllegalArgumentException("past_date");
        int offset = t.contains("大后天") ? 3 : t.contains("后天") ? 2 : t.contains("明天") ? 1 : 0;
        int days = 1;
        Matcher count = Pattern.compile("(?:未来|最近|接下来|今后)?([0-9]{1,2}|[一二两三四五六七八九十])天").matcher(t);
        if (count.find()) days = number(count.group(1));
        if (t.contains("一周") || t.contains("七天")) days = 7;
        Calendar c = Calendar.getInstance(zone(timezone), Locale.US); c.setTimeInMillis(now);
        int weekday = c.get(Calendar.DAY_OF_WEEK);
        Matcher week = Pattern.compile("(下)?(?:周|星期)([一二三四五六日天])").matcher(t);
        if (week.find()) {
            int target = "日一二三四五六".indexOf(week.group(2));
            if ("天".equals(week.group(2))) target = 0;
            int currentMonday = (weekday + 5) % 7, targetMonday = (target + 6) % 7;
            offset = week.group(1) != null ? 7 - currentMonday + targetMonday
                    : (targetMonday - currentMonday + 7) % 7;
        } else if (t.contains("周末")) {
            offset = (Calendar.SATURDAY - weekday + 7) % 7;
            if (weekday == Calendar.SUNDAY && !t.contains("下周末")) { offset = 0; days = 1; }
            else { if (t.contains("下周末") && weekday <= Calendar.SATURDAY && weekday != Calendar.SUNDAY) offset += 7; days = 2; }
        }
        String explicit = null;
        Matcher date = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}").matcher(t);
        if (date.find()) {
            explicit = plus(date.group(), 0);
            String today = today(now, timezone); offset = -1;
            for (int i = 0; i < WeatherContract.HORIZON; i++) if (plus(today, i).equals(explicit)) offset = i;
        }
        return new Range(offset, days, explicit);
    }
}
