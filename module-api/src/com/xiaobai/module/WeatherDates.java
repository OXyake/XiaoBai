package com.xiaobai.module;

import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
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
                    || offset > WeatherContract.HORIZON - days) throw new IllegalArgumentException("date_out_of_range");
            this.offset = offset; this.days = days; this.date = date;
        }
    }
    private static final String NUMERAL = "[0-9零〇一二两三四五六七八九十百千万亿]+";
    private static final String ISO = "(?<![0-9])[0-9]{4}-[0-9]{2}-[0-9]{2}(?![0-9])";
    private static final Pattern WEEKDAY = Pattern.compile("(下)?(?:周|星期)([一二三四五六日天])");
    private static final Pattern COUNT = Pattern.compile(
            "(?:未来|最近|接下来|今后)?(" + NUMERAL + ")(天|周|个?星期)");
    // Longest/specific forms precede whole-week and count forms. Matched spans are
    // consumed once, so a day name/ISO date never becomes a trailing day count.
    private static final Pattern TOKEN = Pattern.compile(ISO + "|大后天|后天|明天|今天|"
            + WEEKDAY.pattern() + "|(?:下)?周末|下(?:周|星期)|" + COUNT.pattern());
    private static final Pattern PAST = Pattern.compile("昨天|前天|上(?:周|星期)");
    private static final Pattern UNSUPPORTED = Pattern.compile(
            "[0-9]|[零〇一二两三四五六七八九十百千万亿几多数]+(?:天|周|星期|月|号|日|年)"
            + "|(?:下|上|本|这|每|隔)(?:个)?(?:月|周|星期)|(?:明|今|去|后|前)年"
            + "|未来|最近|接下来|今后|[到至~～]|[+\\-./]");

    private static int number(String value) {
        // Only 1..7 is useful to this contract. Saturation avoids integer overflow
        // while consuming the entire numeral, including long Arabic/Chinese counts.
        if (value.matches("[0-9]+")) {
            int n = 0;
            for (int i = 0; i < value.length(); i++) {
                n = n * 10 + value.charAt(i) - '0';
                if (n > WeatherContract.MAX_DAYS) return WeatherContract.MAX_DAYS + 1;
            }
            return n;
        }
        if (value.length() > 1) return WeatherContract.MAX_DAYS + 1;
        if ("两".equals(value)) return 2;
        if ("〇".equals(value)) return 0;
        int n = "零一二三四五六七八九十".indexOf(value);
        return n < 0 ? WeatherContract.MAX_DAYS + 1 : n;
    }

    private static final class Part {
        final int start, end, offset, days;
        final String date;
        final boolean count;
        Part(int start, int end, int offset, int days, String date, boolean count) {
            this.start = start; this.end = end; this.offset = offset;
            this.days = days; this.date = date; this.count = count;
        }
        Range range() { return new Range(offset, days, date); }
    }

    private static Part part(Matcher token, String today, int mondayDay) {
        String value = token.group();
        int offset = 0, days = 1;
        String date = null;
        boolean isCount = false;
        Matcher weekday = WEEKDAY.matcher(value), count = COUNT.matcher(value);
        if (value.matches(ISO)) {
            date = plus(value, 0);
            offset = -1;
            for (int i = 0; i < WeatherContract.HORIZON; i++) {
                if (plus(today, i).equals(date)) { offset = i; break; }
            }
            if (offset < 0) throw new IllegalArgumentException("date_out_of_range");
        } else if ("大后天".equals(value)) offset = 3;
        else if ("后天".equals(value)) offset = 2;
        else if ("明天".equals(value)) offset = 1;
        else if ("今天".equals(value)) offset = 0;
        else if (weekday.matches()) {
            int target = "一二三四五六".indexOf(weekday.group(2));
            if (target < 0) target = 6;
            offset = weekday.group(1) != null ? 7 - mondayDay + target
                    : (target - mondayDay + 7) % 7;
        } else if (value.endsWith("周末")) {
            if (value.startsWith("下")) { offset = 12 - mondayDay; days = 2; }
            else if (mondayDay == 6) { offset = 0; days = 1; }
            else { offset = 5 - mondayDay; days = 2; }
        } else if ("下周".equals(value) || "下星期".equals(value)) {
            offset = 7 - mondayDay; days = 7;
        } else if (count.matches()) {
            days = number(count.group(1)) * ("天".equals(count.group(2)) ? 1 : 7);
            isCount = true;
        }
        return new Part(token.start(), token.end(), offset, days, date, isCount);
    }

    private static void mask(StringBuilder text, int start, int end) {
        for (int i = start; i < end; i++) text.setCharAt(i, ' ');
    }

    /**
     * Relative ranges retain date=null for provider-side destination-date evaluation.
     * 下周 is next Monday..Sunday; 一周 is seven days from today; 到/至 ranges
     * include both endpoints. Multiple dates without one interval are ambiguous.
     * Unsupported date syntax is an error, not an implicit request for today.
     */
    public static Range parse(String text, String timezone, long now) {
        if (text == null || text.length() > 512) throw new IllegalArgumentException("invalid_text");
        String t = text.replaceAll("\\s+", "");
        if (t.length() == 0) throw new IllegalArgumentException("invalid_text");
        if (PAST.matcher(t).find()) throw new IllegalArgumentException("past_date");
        if (t.contains("下下周") || t.contains("下下星期"))
            throw new IllegalArgumentException("unsupported_date");
        // Keep span positions but exclude the noun 天气 from the date grammar:
        // 下周天气 => 下周, while 周天天气 => 周天 (Sunday).
        t = t.replace("天气", "  ");
        Calendar c = Calendar.getInstance(zone(timezone), Locale.US); c.setTimeInMillis(now);
        int mondayDay = (c.get(Calendar.DAY_OF_WEEK) + 5) % 7;
        String today = today(now, timezone);
        StringBuilder rest = new StringBuilder(t);
        ArrayList<Part> parts = new ArrayList<Part>();
        Matcher token = TOKEN.matcher(t);
        while (token.find()) {
            parts.add(part(token, today, mondayDay));
            mask(rest, token.start(), token.end());
        }
        boolean interval = parts.size() == 2 && t.substring(parts.get(0).end, parts.get(1).start)
                .trim().matches("到|至|~|～");
        if (interval) mask(rest, parts.get(0).end, parts.get(1).start);
        // Known connectors between extra date parts describe a conflicting range,
        // rather than an unknown date word. A dangling connector remains unmasked.
        for (int i = 1; i < parts.size(); i++) {
            int start = parts.get(i - 1).end, end = parts.get(i).start;
            if (t.substring(start, end).trim().matches("到|至|~|～")) mask(rest, start, end);
        }
        if (UNSUPPORTED.matcher(rest).find()) throw new IllegalArgumentException("unsupported_date");
        if (parts.isEmpty()) return new Range(0, 1, null);
        if (parts.size() == 1) return parts.get(0).range();
        if (parts.size() == 2) {
            Part first = parts.get(0), last = parts.get(1);
            if (interval && !first.count && !last.count && first.days == 1 && last.days == 1) {
                // Any absolute endpoint anchors the whole interval to calendar dates.
                String explicit = first.date != null || last.date != null ? plus(today, first.offset) : null;
                return new Range(first.offset, last.offset - first.offset + 1, explicit);
            }
            if (!interval && !first.count && first.days == 1 && last.count
                    && t.substring(first.end, last.start).trim().matches("(?:起|开始|起的|开始的)?"))
                return new Range(first.offset, last.days, first.date);
        }
        throw new IllegalArgumentException("ambiguous_date");
    }
}
