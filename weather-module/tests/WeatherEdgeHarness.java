import com.xiaobai.weather.*;
import com.xiaobai.module.*;
import org.json.*;
import java.io.*;

/** Focused production-engine regressions; injected network/clock only. */
public final class WeatherEdgeHarness {
    static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
    static JSONObject query(WeatherEngine e, JSONObject q) throws Exception { return new JSONObject(e.query(q.toString())); }
    static JSONObject cityRequest() throws Exception {
        return new JSONObject().put("version", 1).put("city", "上海").put("days", 3);
    }
    public static void main(String[] args) throws Exception {
        String mode = args[0];
        WeatherHarness.Clock clock = new WeatherHarness.Clock();
        WeatherHarness.Memory cache = new WeatherHarness.Memory();
        final WeatherHarness.Transport transport = new WeatherHarness.Transport("2026-11-09");
        WeatherEngine e = new WeatherEngine(transport, cache, clock);
        JSONObject q = WeatherHarness.request();
        if (mode.equals("cancel_fresh")) {
            check(query(e, q).getBoolean("ok"), "seed forecast");
            Thread.currentThread().interrupt();
            JSONObject r;
            try { r = query(e, q); } finally { Thread.interrupted(); }
            check(!r.getBoolean("ok") && "cancelled".equals(r.getString("error")), "cancelled fresh query must not succeed");
            check(transport.calls == 1, "no new network");
        } else if (mode.equals("cancel_geocode")) {
            Thread.currentThread().interrupt();
            JSONObject r;
            try { r = query(e, cityRequest()); } finally { Thread.interrupted(); }
            check(!r.getBoolean("ok") && "cancelled".equals(r.getString("error")), "cancelled geocode result");
            check(transport.calls == 0 && cache.values.isEmpty(), "no geocode I/O or cache mutation after cancellation");
        } else if (mode.equals("cancel_during_geocode") || mode.equals("cancel_during_forecast")) {
            e = new WeatherEngine(new WeatherEngine.Transport() {
                public String get(String url) throws IOException {
                    String raw = transport.get(url); Thread.currentThread().interrupt(); return raw;
                }
            }, cache, clock);
            JSONObject r;
            try { r = query(e, mode.equals("cancel_during_geocode") ? cityRequest() : q); }
            finally { Thread.interrupted(); }
            check(!r.getBoolean("ok") && "cancelled".equals(r.getString("error")), "in-flight cancellation result");
            check(cache.values.isEmpty(), "cancelled response must not commit cache");
            check(transport.calls == 1, "stop after cancelled I/O");
        } else if (mode.equals("coverage_refresh")) {
            query(e, q);
            for (String key : cache.values.keySet()) {
                JSONObject saved = new JSONObject(cache.values.get(key));
                saved.put("raw", WeatherHarness.forecast("2026-11-08")); cache.values.put(key, saved.toString());
            }
            JSONObject r = query(e, q.put("offset", 15).put("days", 1));
            check(r.getBoolean("ok") && "network".equals(r.getString("source")), "uncovered fresh cache refreshed");
            check(transport.calls == 2, "coverage network count");
            check("2026-11-24".equals(r.getJSONArray("days").getJSONObject(0).getString("date")), "horizon end");
        } else if (mode.equals("timezone_mismatch")) {
            transport.response.put("timezone", "UTC");
            check(!query(e, q).getBoolean("ok") && cache.values.isEmpty(), "wrong destination timezone not cached");
        } else if (mode.equals("geo_expiry")) {
            check(query(e, cityRequest()).getBoolean("ok"), "seed city");
            clock.value += 14L * 86400000L;
            transport.response = WeatherHarness.forecast(WeatherDates.today(clock.now(), "Asia/Shanghai"));
            check(query(e, cityRequest()).getBoolean("ok") && transport.geo == 2, "geo TTL exact expiry");
        } else if (mode.equals("cache_io_failure")) {
            e = new WeatherEngine(transport, new WeatherEngine.Cache() {
                public String get(String key) throws IOException { throw new IOException("read failed"); }
                public void put(String key, String data) throws IOException { throw new IOException("write failed"); }
            }, clock);
            check(query(e, q).getBoolean("ok") && transport.calls == 1, "valid network data survives cache I/O errors");
        } else throw new IllegalArgumentException(mode);
        System.out.println("PASS " + mode);
    }
}
