package com.xiaobai.player;

import android.content.Context;
import android.content.SharedPreferences;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * API19-compatible offline companion. Construct, tick, handleAlarm, callbacks and
 * destroy on the service main thread. Owns no Handler, worker, network or wakeup.
 * The parent supplies tick at least once during minute zero (e.g. every 30s).
 *
 * Audio assets must already exist at file:///data/local/tmp/prompts/:
 * hourly_9.mp3 ... hourly_21.mp3 and alarm_ring.mp3. Dispatch is NOT evidence
 * of sound. Only the current owned MediaPlayer/TTS completion, after releasing
 * the parent's busy flag, may call onSpeechCompleted; errors pass false.
 * Because that callback has no token, the parent MUST discard stale callbacks
 * and advance interactionGeneration when unrelated media replaces playback.
 * Physical audibility and mixer restoration still require device acceptance.
 *
 * Alarm semantics are one persisted slot, replacement on set, explicit Beijing
 * date/zone, first idle tick at or after its epoch. A durable claim is committed
 * BEFORE dispatch for at-most-once scheduling across restarts: a crash or audio
 * failure after that claim can lose the ring, and is NOT reported as successful
 * audible delivery. Scheduling and confirmed sound are deliberately different.
 */
public final class DeviceSteward {
    // User requested no unsolicited hourly announcements. This build has no
    // runtime enable path; time queries and explicitly requested alarms remain.
    private static final boolean HOURLY_CHIMES_ENABLED = false;
    private static final Pattern ALARM = Pattern.compile(
            "^(今天|明天|后天)?(凌晨|早上|早晨|上午|中午|下午|傍晚|晚上|夜里)?"
            + "([0-9零〇一二两三四五六七八九十]{1,3})[点时]"
            + "(?:(半)|([0-9零〇一二两三四五六七八九十]{1,3})分?)?(?:整)?"
            + "(?:叫我(?:起床)?|提醒我起床|叫醒我|设(?:置)?(?:个)?闹钟)$");
    private final PlayerService service;
    private final SharedPreferences preferences;
    private String lastHourlySuccess;
    private String pendingHour;
    private long pendingGeneration;
    private long pendingStarted;
    private long retryAfter;
    private boolean nightMode;
    private long alarmAt;
    private boolean alarmEnabled;
    private boolean destroyed;
    private String cancelledHour;
    private boolean alarmNightOverride;
    private long alarmGeneration;
    private long alarmStarted;

    public DeviceSteward(PlayerService service) {
        if (service == null) throw new IllegalArgumentException("service");
        this.service = service;
        preferences = service.getSharedPreferences("device_steward", Context.MODE_PRIVATE);
        lastHourlySuccess = preferences.getString("last_hourly_success", "");
        alarmAt = preferences.getLong("alarm_at", 0L);
        alarmEnabled = preferences.getBoolean("alarm_enabled", false);
    }

    public void tick(long epochMillis) {
        if (destroyed) return;
        long generation = PlayerService.interactionGeneration();
        if (pendingHour != null && !service.acceptsInteraction(pendingGeneration)) {
            cancelledHour = pendingHour;
            pendingHour = null;
        }
        if (!service.acceptsInteraction(generation)) return;
        Calendar now = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"));
        now.setTimeInMillis(epochMillis);
        int hour = now.get(Calendar.HOUR_OF_DAY);
        boolean night = hour >= 22 || hour < 8;
        boolean ringingOverride = alarmNightOverride
                && service.acceptsInteraction(alarmGeneration) && service.isMediaBusy();
        if (night != nightMode && !(night && ringingOverride)) {
            service.setNightMode(night);
            nightMode = night;
        }
        // Parent's night_sleep stop may invalidate the generation synchronously.
        generation = PlayerService.interactionGeneration();
        if (pendingHour != null && !service.acceptsInteraction(pendingGeneration)) {
            cancelledHour = pendingHour;
            pendingHour = null;
        }
        if (!service.acceptsInteraction(generation) || service.isMediaBusy()
                || service.isConversationActive()) return;
        if (pendingHour != null && epochMillis - pendingStarted >= 60000L) {
            cancelledHour = pendingHour;
            pendingHour = null;
        }
        alarmNightOverride = false;
        if (alarmEnabled && alarmAt > 0L && epochMillis >= alarmAt) {
            abandonHourly();
            if (preferences.edit().putBoolean("alarm_enabled", false).commit()) {
                alarmEnabled = false;
                if (nightMode) {
                    service.setNightMode(false);
                    nightMode = false;
                    alarmNightOverride = true;
                    generation = PlayerService.interactionGeneration();
                }
                alarmGeneration = generation;
                alarmStarted = epochMillis;
                service.playForGeneration("file:///data/local/tmp/prompts/alarm_ring.mp3",
                        "北京时间闹钟：该起床了", generation);
            }
            return;
        }
        String key = now.get(Calendar.YEAR) + "-" + (now.get(Calendar.MONTH) + 1)
                + "-" + now.get(Calendar.DAY_OF_MONTH) + "-" + hour;
        if (HOURLY_CHIMES_ENABLED && hour >= 9 && hour <= 21 && now.get(Calendar.MINUTE) == 0
                && pendingHour == null && !key.equals(lastHourlySuccess)
                && !key.equals(cancelledHour)
                && epochMillis >= retryAfter) {
            pendingHour = key;
            pendingGeneration = generation;
            pendingStarted = epochMillis;
            service.playForGeneration("file:///data/local/tmp/prompts/hourly_" + hour + ".mp3",
                    "北京时间" + hour + "点整", generation);
        }
    }

    public boolean handleAlarm(String text, long generation) {
        if (destroyed || !service.acceptsInteraction(generation)) return false;
        if ("取消闹钟".equals(text)) {
            abandonHourly();
            if (preferences.edit().putBoolean("alarm_enabled", false).commit()) {
                alarmEnabled = false;
                service.speakForGeneration("已取消闹钟。", generation);
            } else {
                service.speakForGeneration("闹钟保存失败，原闹钟未取消，请重试。", generation);
            }
            return true;
        }
        if (text == null) return false;
        Matcher match = ALARM.matcher(text.replaceAll("[\\s，。！？,!?]", ""));
        if (!match.matches()) return false;
        abandonHourly();
        int hour = number(match.group(3));
        int minute = match.group(4) != null ? 30
                : match.group(5) == null ? 0 : number(match.group(5));
        String period = match.group(2);
        boolean valid = hour >= 0 && hour < 24 && minute >= 0 && minute < 60;
        if (period != null && hour > 12) valid = false;
        if ("下午".equals(period) || "晚上".equals(period) || "傍晚".equals(period)
                || "夜里".equals(period)) {
            if (hour < 12) hour += 12;
        } else if (("早上".equals(period) || "早晨".equals(period)
                || "上午".equals(period) || "凌晨".equals(period)) && hour == 12) {
            hour = 0;
        } else if ("中午".equals(period) && hour < 11) {
            hour += 12;
        }
        if (!valid) {
            service.speakForGeneration("闹钟时间无效，请说清楚几点几分。", generation);
            return true;
        }
        Calendar alarm = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"));
        // Commands may arrive across midnight or after a manual clock change;
        // derive 'tomorrow' from their current clock, not the last 30s tick.
        alarm.setTimeInMillis(System.currentTimeMillis());
        long reference = alarm.getTimeInMillis();
        String day = match.group(1);
        if ("明天".equals(day)) alarm.add(Calendar.DAY_OF_MONTH, 1);
        else if ("后天".equals(day)) alarm.add(Calendar.DAY_OF_MONTH, 2);
        alarm.set(Calendar.HOUR_OF_DAY, hour);
        alarm.set(Calendar.MINUTE, minute);
        alarm.set(Calendar.SECOND, 0);
        alarm.set(Calendar.MILLISECOND, 0);
        if (alarm.getTimeInMillis() <= reference) {
            if ("今天".equals(day)) {
                service.speakForGeneration("今天这个闹钟时间已经过去，请换一个时间。", generation);
                return true;
            }
            alarm.add(Calendar.DAY_OF_MONTH, 1);
        }
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
        boolean saved = preferences.edit().putLong("alarm_at", alarm.getTimeInMillis())
                .putString("alarm_zone", "Asia/Shanghai")
                .putString("alarm_date", format.format(alarm.getTime()))
                .putBoolean("alarm_enabled", true).commit();
        if (saved) {
            alarmAt = alarm.getTimeInMillis();
            alarmEnabled = true;
            service.speakForGeneration("已设置闹钟，北京时间" + alarm.get(Calendar.YEAR)
                    + "年" + (alarm.get(Calendar.MONTH) + 1) + "月"
                    + alarm.get(Calendar.DAY_OF_MONTH) + "日" + hour + "点"
                    + (minute == 0 ? "整" : minute + "分") + "叫你起床。", generation);
        } else {
            service.speakForGeneration("闹钟保存失败，请重试。", generation);
        }
        return true;
    }

    /** Current playback completion only; scheduling/start success is not enough. */
    public void onSpeechCompleted(boolean success, long epochMillis) {
        if (!destroyed && alarmNightOverride && epochMillis >= alarmStarted
                && service.acceptsInteraction(alarmGeneration)
                && !service.isMediaBusy() && !service.isConversationActive()) {
            alarmNightOverride = false;
            Calendar now = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"));
            now.setTimeInMillis(epochMillis);
            int hour = now.get(Calendar.HOUR_OF_DAY);
            if (hour >= 22 || hour < 8) {
                service.setNightMode(true);
                nightMode = true;
            }
        }
        if (destroyed || pendingHour == null || epochMillis < pendingStarted
                || !service.acceptsInteraction(pendingGeneration) || service.isMediaBusy()) return;
        if (success) {
            lastHourlySuccess = pendingHour;
            preferences.edit().putString("last_hourly_success", pendingHour).commit();
        } else {
            retryAfter = epochMillis + 5000L;
        }
        pendingHour = null;
    }

    public void destroy() {
        destroyed = true;
        pendingHour = null;
        alarmNightOverride = false;
    }

    private void abandonHourly() {
        if (pendingHour != null) {
            cancelledHour = pendingHour;
            pendingHour = null;
        }
    }

    private static int number(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException ignored) {
            if ("两".equals(text)) return 2;
            text = text.replace('〇', '零').replace('两', '二');
            String digits = "零一二三四五六七八九";
            int ten = text.indexOf('十');
            if (ten >= 0) {
                if (text.indexOf('十', ten + 1) >= 0 || ten > 1 || text.length() > ten + 2) return -1;
                int left = ten == 0 ? 1 : digits.indexOf(text.charAt(0));
                int right = text.length() == ten + 1 ? 0 : digits.indexOf(text.charAt(ten + 1));
                return left <= 0 || right < 0 ? -1 : left * 10 + right;
            }
            return text.length() == 1 ? digits.indexOf(text.charAt(0)) : -1;
        }
    }
}
