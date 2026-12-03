package com.xiaobai.weather;

/** Provider-neutral query port owned by WeatherService. */
public interface WeatherBackend {
    String query(String raw);
}
