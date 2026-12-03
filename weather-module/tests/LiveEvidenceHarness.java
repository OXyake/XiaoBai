import com.xiaobai.weather.*;
import com.xiaobai.module.*;
import org.json.*;
import java.io.*;

/** Explicit live host test. All HTTP is production WeatherHttp, never a mocked response. */
public final class LiveEvidenceHarness {
    static File output;
    static final class RecordingHttp implements WeatherEngine.Transport {
        int calls;
        final WeatherHttp http = new WeatherHttp();
        public String get(String url) throws IOException {
            String prefix = String.format(java.util.Locale.US, "http-%02d", ++calls);
            write(new File(output, prefix + "-url.txt"), url + "\n");
            long began = System.currentTimeMillis();
            try {
                String raw = http.get(url);
                write(new File(output, prefix + "-response.json"), raw);
                write(new File(output, prefix + "-timing.txt"), began + " " + System.currentTimeMillis() + "\n");
                return raw;
            } catch (IOException e) {
                write(new File(output, prefix + "-error.txt"), e.toString() + "\n"); throw e;
            }
        }
    }
    static void write(File file, String value) throws IOException {
        Writer writer = new OutputStreamWriter(new FileOutputStream(file), "UTF-8");
        try { writer.write(value); } finally { writer.close(); }
    }
    static JSONObject query(String name, WeatherEngine engine, RecordingHttp http, JSONObject q,
                            String source, String first, int days, int calls) throws Exception {
        long began = System.currentTimeMillis();
        int before = http.calls;
        JSONObject r = new JSONObject(engine.query(q.toString()));
        JSONObject record = new JSONObject().put("name", name).put("began_ms", began)
                .put("ended_ms", System.currentTimeMillis()).put("request", q).put("result", r)
                .put("http_calls_before", before).put("http_calls_after", http.calls);
        write(new File(output, name + ".json"), record.toString(2) + "\n");
        System.out.println(record.toString());
        WeatherHarness.check(r.getBoolean("ok"), name + " ok");
        WeatherHarness.check(source.equals(r.getString("source")), name + " source");
        WeatherHarness.check(!r.getBoolean("stale"), name + " fresh");
        JSONArray values = r.getJSONArray("days");
        WeatherHarness.check(values.length() == days, name + " day count");
        for (int i = 0; i < days; i++) {
            WeatherHarness.check(WeatherDates.plus(first, i).equals(values.getJSONObject(i).getString("date")), name + " exact date");
        }
        WeatherHarness.check(http.calls - before == calls, name + " HTTP count");
        WeatherHarness.check("Open-Meteo".equals(r.getString("provider")), name + " provider");
        WeatherHarness.check(!r.getString("speech").contains("当前气温"), name + " forecast only");
        return r;
    }
    public static void main(String[] args) throws Exception {
        output = new File(args[0]);
        if (output.exists() || !output.mkdirs()) throw new IOException("new evidence directory required");
        RecordingHttp http = new RecordingHttp();
        File cache = new File(output, "cache");
        WeatherEngine.Clock clock = new WeatherEngine.Clock() { public long now() { return System.currentTimeMillis(); } };
        WeatherEngine engine = new WeatherEngine(http, new WeatherCache(cache), clock);
        String today = WeatherDates.today(clock.now(), "Asia/Shanghai");
        JSONObject seven = WeatherHarness.request().put("days", 7);
        JSONObject first = query("01-shanghai-seven-network", engine, http, seven, "network", today, 7, 1);
        JSONObject second = query("02-shanghai-seven-cache", engine, http, seven, "cache", today, 7, 0);
        WeatherHarness.check(first.getLong("fetched_at_ms") == second.getLong("fetched_at_ms"), "cache does not renew fetch time");
        query("03-tomorrow-three-cache", engine, http, WeatherHarness.request().put("offset", 1), "cache", WeatherDates.plus(today, 1), 3, 0);
        query("04-absolute-two-cache", engine, http, WeatherHarness.request().put("date", WeatherDates.plus(today, 2)).put("days", 2), "cache", WeatherDates.plus(today, 2), 2, 0);
        // Re-open private disk with a fresh engine to verify persistent cache, not an in-memory hit.
        engine = new WeatherEngine(http, new WeatherCache(cache), clock);
        query("05-restart-cache", engine, http, seven, "cache", today, 7, 0);
        query("06-force-network", engine, http, WeatherHarness.request().put("force_refresh", true), "network", today, 3, 1);
        JSONObject beijing = new JSONObject().put("version", 1).put("city", "北京").put("days", 3).put("offset", 1);
        query("07-beijing-geocode-network", engine, http, beijing, "network", WeatherDates.plus(today, 1), 3, 2);
        query("08-beijing-cache", engine, http, beijing, "cache", WeatherDates.plus(today, 1), 3, 0);
        System.out.println("PASS live-evidence scenarios=8 http_calls=" + http.calls);
    }
}
