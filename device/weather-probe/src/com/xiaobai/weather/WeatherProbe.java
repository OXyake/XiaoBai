package com.xiaobai.weather;

import android.app.Instrumentation;
import android.os.Bundle;
import android.os.SystemClock;
import org.json.JSONObject;

/** Explicit, quiet diagnostics using the installed provider under its own UID. */
public final class WeatherProbe extends Instrumentation {
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
    @Override public void onStart() {
        Bundle out = new Bundle(); int code = 1;
        long begin = SystemClock.elapsedRealtime();
        try {
            // Shanghai is an explicit test query, never a persisted user location.
            String url = "https://geocoding-api.open-meteo.com/v1/search?name=%E4%B8%8A%E6%B5%B7&count=1&language=zh&format=json";
            String raw = new WeatherHttp().get(url);
            JSONObject geo = new JSONObject(raw);
            out.putString("geocoding", geo.toString());
            WeatherEngine engine = new WeatherEngine(new WeatherHttp(), new NoCache(), new WallClock());
            String request = new JSONObject().put("version",1).put("city", "上海")
                    .put("offset",1).put("days",1).put("force_refresh",true).toString();
            String result = engine.query(request);
            out.putString("forecast",result);
            if (new JSONObject(result).optBoolean("ok",false)) code=0;
        } catch (Exception error) {
            StringBuilder chain = new StringBuilder();
            Throwable cause = error;
            for (int depth=0; cause!=null && depth<6; depth++,cause=cause.getCause()) {
                chain.append(cause.getClass().getName()).append(": ").append(cause.getMessage()).append('\n');
            }
            out.putString("failure", chain.toString());
        }
        out.putLong("elapsed_ms",SystemClock.elapsedRealtime()-begin);
        out.putString("scope","installed weather provider HTTP/engine under app UID; no audio, microphone or settings writes");
        finish(code,out);
    }
    private static final class NoCache implements WeatherEngine.Cache {
        public String get(String key) { return null; }
        public void put(String key,String value) { }
    }
    private static final class WallClock implements WeatherEngine.Clock {
        public long now() { return System.currentTimeMillis(); }
    }
}
