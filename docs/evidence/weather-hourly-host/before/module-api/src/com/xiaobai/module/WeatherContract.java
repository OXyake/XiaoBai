package com.xiaobai.module;

/** Independent read-only weather protocol. No audio, motion or network client here. */
public final class WeatherContract {
    private WeatherContract() { }
    public static final int VERSION = 1;
    public static final String ACTION = "com.xiaobai.module.WEATHER_V1";
    public static final String PERMISSION = "com.xiaobai.permission.LOCAL_MODULE";
    public static final String META_VERSION = "com.xiaobai.module.protocol";
    public static final int MAX_DAYS = 7, HORIZON = 16;
    public static final int MAX_REQUEST = 2048, MAX_RESULT = 24000;
    public static final long FRESH_MS = 30L * 60 * 1000;
    public static final long STALE_MS = 24L * 60 * 60 * 1000;
    public static final long TIMEOUT_MS = 30000;
    public static boolean identifier(String value) {
        return value != null && value.matches("[A-Za-z0-9_-]{1,80}");
    }
}
