package com.xiaobai.module;

/** Independent read-only weather protocol. No audio, motion or network client here. */
public final class WeatherContract {
    private WeatherContract() { }
    public static final int VERSION = 1;
    public static final String ACTION = "com.xiaobai.module.WEATHER_V1";
    public static final String PERMISSION = "com.xiaobai.permission.LOCAL_MODULE";
    public static final String META_VERSION = "com.xiaobai.module.protocol";
    public static final int MAX_DAYS = 7, HORIZON = 16;
    // Additive V1 branch: absent forecast_type remains the legacy daily shape.
    public static final String DAILY = "daily", HOURLY = "hourly";
    public static final int NEXT_HOURS = 2;
    public static final long HOUR_MS = 3600000L;
    public static final long HOURLY_FRESH_MS = 10L * 60 * 1000;
    public static boolean nextTwoHours(String text) {
        return text != null && text.trim().matches(
                "(?:(?:未来|接下来|今后)(?:的)?(?:2|两|二)(?:个)?小时(?:内)?|(?:2|两|二)(?:个)?小时内)(?:的)?(?:天气(?:预报)?)?");
    }
    public static final int MAX_REQUEST = 2048, MAX_RESULT = 24000;
    public static final long FRESH_MS = 30L * 60 * 1000;
    public static final long STALE_MS = 24L * 60 * 60 * 1000;
    public static final long TIMEOUT_MS = 30000;
    public static boolean identifier(String value) {
        return value != null && value.matches("[A-Za-z0-9_-]{1,80}");
    }
}
