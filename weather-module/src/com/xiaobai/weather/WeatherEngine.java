package com.xiaobai.weather;

import com.xiaobai.module.WeatherContract;
import com.xiaobai.module.WeatherDates;
import java.io.IOException;
import java.net.URLEncoder;
import java.util.Iterator;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Pure JVM/API19 engine. Destination dates, structured daily data, no invented observations. */
public final class WeatherEngine implements WeatherBackend {
    public static final int MAX_BODY = 131072;
    public interface Transport { String get(String url) throws IOException; }
    public interface Cache { String get(String key) throws IOException; void put(String key, String data) throws IOException; }
    public interface Clock { long now(); }
    private final Transport transport;
    private final Cache cache;
    private final Clock clock;
    public WeatherEngine(Transport transport, Cache cache, Clock clock) {
        this.transport = transport; this.cache = cache; this.clock = clock;
    }
    private static JSONObject json(String raw) throws JSONException {
        if (raw == null || raw.length() > MAX_BODY) throw new JSONException("invalid_json_size");
        return new JSONObject(raw);
    }
    private static double number(Object value, double min, double max) throws JSONException {
        if (!(value instanceof Number)) throw new JSONException("expected_number");
        double n = ((Number)value).doubleValue();
        if (Double.isNaN(n) || Double.isInfinite(n) || n < min || n > max) throw new JSONException("number_range");
        return n;
    }
    private static int integer(Object value, int min, int max) throws JSONException {
        double n = number(value, min, max);
        if (n != Math.floor(n)) throw new JSONException("expected_integer");
        return (int)n;
    }
    private static String city(Object value) throws JSONException {
        if (!(value instanceof String)) throw new JSONException("city_type");
        String c = ((String)value).trim();
        if (c.length() < 1 || c.length() > 64 || !c.matches("[\\p{L}\\p{M} .'-]+")) throw new JSONException("city_invalid");
        return c;
    }
    public static void validate(String raw) throws JSONException {
        if (raw == null || raw.length() > WeatherContract.MAX_REQUEST) throw new JSONException("request_size");
        JSONObject q = json(raw);
        if (q.has("location_mode")) {
            validateDeviceIp(q);
            return;
        }
        Iterator<?> keys = q.keys();
        while (keys.hasNext()) {
            String k = (String)keys.next();
            if (!("version".equals(k) || "city".equals(k) || "latitude".equals(k) || "longitude".equals(k)
                    || "timezone".equals(k) || "offset".equals(k) || "days".equals(k)
                    || "date".equals(k) || "force_refresh".equals(k)
                    || "forecast_type".equals(k) || "hours".equals(k))) throw new JSONException("request_field");
        }
        if (integer(q.get("version"), 1, 1) != WeatherContract.VERSION) throw new JSONException("version");
        if (!q.has("city")) throw new JSONException("location_required");
        city(q.get("city"));
        if (q.has("latitude") != q.has("longitude")) throw new JSONException("coordinates_pair");
        if (q.has("latitude")) {
            number(q.get("latitude"), -90, 90); number(q.get("longitude"), -180, 180);
            if (!q.has("timezone")) throw new JSONException("timezone_required");
        }
        if (q.has("timezone")) WeatherDates.zone(q.getString("timezone"));
        validateForecastType(q);
        int offset = q.has("offset") ? integer(q.get("offset"), 0, 15) : 0;
        int days = q.has("days") ? integer(q.get("days"), 1, 7) : 1;
        if (offset + days > 16) throw new JSONException("range");
        if (q.has("date")) WeatherDates.plus(q.getString("date"), 0);
        if (q.has("force_refresh") && !(q.get("force_refresh") instanceof Boolean)) throw new JSONException("force_type");
    }
    private static void validateDeviceIp(JSONObject q) throws JSONException {
        Iterator<?> keys = q.keys();
        while (keys.hasNext()) {
            String k = (String)keys.next();
            if (!("version".equals(k) || "location_mode".equals(k) || "when".equals(k)
                    || "force_refresh".equals(k) || "fallback".equals(k)
                    || "forecast_type".equals(k) || "hours".equals(k))) throw new JSONException("request_field");
        }
        integer(q.get("version"), 1, 1);
        validateForecastType(q);
        if (q.has("fallback")) {
            JSONObject fallback = q.getJSONObject("fallback");
            if (fallback.has("location_mode")) throw new JSONException("recursive_fallback");
            validate(fallback.toString());
            if (hourly(q) != hourly(fallback)) throw new JSONException("fallback_forecast_type");
        }
        if (!"device_ip".equals(q.get("location_mode"))) throw new JSONException("location_mode");
        Object when = q.get("when");
        if (!(when instanceof String) || ((String)when).trim().length() == 0
                || ((String)when).length() > 512) throw new JSONException("when_type");
        if (hourly(q) != WeatherContract.nextTwoHours((String)when)
                || (!hourly(q) && (((String)when).contains("小时") || ((String)when).contains("分钟"))))
            throw new JSONException("when_forecast_type");
        if (q.has("force_refresh") && !(q.get("force_refresh") instanceof Boolean)) throw new JSONException("force_type");
    }
    private static boolean hourly(JSONObject q) {
        return WeatherContract.HOURLY.equals(q.optString("forecast_type", ""));
    }
    private static void validateForecastType(JSONObject q) throws JSONException {
        if (hourly(q)) {
            integer(q.get("hours"), WeatherContract.NEXT_HOURS, WeatherContract.NEXT_HOURS);
            if (q.has("days") || q.has("offset") || q.has("date")) throw new JSONException("mixed_forecast_range");
        } else if (q.has("hours") || (q.has("forecast_type") && !WeatherContract.DAILY.equals(q.get("forecast_type"))))
            throw new JSONException("forecast_type");
    }
    /** Always observe this process's current egress; never treat saved IP location as current. */
    private JSONObject deviceLocation() throws IOException, JSONException {
        checkCancelled();
        JSONObject r = json(transport.get("https://ipwho.is/"));
        checkCancelled();
        if (!Boolean.TRUE.equals(r.get("success"))) throw new IOException("ip_provider_error");
        String name = city(r.get("city"));
        if (!name.matches(".*\\p{L}.*")) throw new JSONException("city_invalid");
        Object country = r.get("country_code");
        if (!(country instanceof String) || !((String)country).matches("[A-Z]{2}")) throw new JSONException("country_invalid");
        Object zone = r.getJSONObject("timezone").get("id");
        if (!(zone instanceof String)) throw new JSONException("timezone_type");
        WeatherDates.zone((String)zone);
        long observed = clock.now();
        if (observed <= 0 || observed > Long.MAX_VALUE - 600000L) throw new JSONException("clock_invalid");
        JSONObject loc = new JSONObject().put("city", name).put("country_code", country)
                .put("latitude", number(r.get("latitude"), -90, 90))
                .put("longitude", number(r.get("longitude"), -180, 180)).put("timezone", zone)
                .put("source", "ipwho.is").put("source_url", "https://ipwho.is/")
                .put("method", "egress_ip").put("accuracy", "city_approximate")
                .put("fetched_at_ms", observed).put("expires_at_ms", observed + 600000L);
        // Diagnostic location variable only: no raw IP, no stale-location fallback.
        checkCancelled();
        putCache("location:device-ip:v1", loc);
        return loc;
    }
    private String deviceQuery(JSONObject q) throws IOException, JSONException {
        JSONObject loc;
        try { loc = deviceLocation(); }
        catch (IOException | JSONException | IllegalArgumentException error) {
            checkCancelled();
            if (!q.has("fallback")) throw error;
            JSONObject fixed = q.getJSONObject("fallback");
            JSONObject result = json(query(fixed.toString()));
            checkCancelled();
            if (result.getBoolean("ok")) {
                JSONObject location = result.getJSONObject("location");
                location.put("source", "configured_fallback").put("method", "configured_city")
                        .put("requested_city", fixed.getString("city"));
                result.put("location_failure", "network_location_failed");
                result.put("speech", "网络定位暂未成功，按已保存城市，" + result.getString("speech"));
            }
            return result.toString();
        }
        checkCancelled();
        long now = clock.now();
        if (now < loc.getLong("fetched_at_ms") || now >= loc.getLong("expires_at_ms")) return error("location_expired");
        // Anchor even relative ranges after location, avoiding a second date evaluation at midnight.
        JSONObject explicit = new JSONObject().put("version", WeatherContract.VERSION)
                .put("city", loc.getString("city")).put("latitude", loc.getDouble("latitude"))
                .put("longitude", loc.getDouble("longitude")).put("timezone", loc.getString("timezone"))
                .put("force_refresh", q.optBoolean("force_refresh", false));
        if (hourly(q)) explicit.put("forecast_type", WeatherContract.HOURLY).put("hours", WeatherContract.NEXT_HOURS);
        else {
            WeatherDates.Range range = WeatherDates.parse(q.getString("when"), loc.getString("timezone"), now);
            explicit.put("date", range.date == null ? WeatherDates.plus(WeatherDates.today(now, loc.getString("timezone")), range.offset) : range.date)
                    .put("days", range.days);
        }
        JSONObject result = json(query(explicit.toString()));
        checkCancelled();
        now = clock.now();
        if (now < loc.getLong("fetched_at_ms") || now >= loc.getLong("expires_at_ms")) return error("location_expired");
        result.put("location", loc);
        if (result.getBoolean("ok")) result.put("speech", "按当前网络出口估算城市，" + result.getString("speech"));
        return result.toString();
    }
    private String getCache(String key) {
        try { return cache.get(key); } catch (IOException ignored) { return null; }
    }
    private void putCache(String key, JSONObject value) {
        if (Thread.currentThread().isInterrupted()) return;
        try { cache.put(key, value.toString()); } catch (IOException ignored) { /* Valid network data still works. */ }
    }
    private static void checkCancelled() throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("cancelled");
    }
    private static boolean age(long now, long then, long ttl) { return then > 0 && now >= then && now - then < ttl; }
    private JSONObject location(JSONObject q, long now) throws IOException, JSONException {
        String name = city(q.get("city"));
        if (q.has("latitude")) return new JSONObject().put("city", name)
                .put("latitude", q.getDouble("latitude")).put("longitude", q.getDouble("longitude"))
                .put("timezone", q.getString("timezone"));
        String key = "geo:v1:" + name.toLowerCase(Locale.US);
        String saved = getCache(key);
        if (saved != null) try {
            JSONObject entry = json(saved);
            if (age(now, entry.getLong("fetched_at_ms"), 14L * 86400000)) return checkedLocation(entry.getJSONObject("location"));
        } catch (JSONException | IllegalArgumentException ignored) { }
        String url = "https://geocoding-api.open-meteo.com/v1/search?name="
                + URLEncoder.encode(name, "UTF-8") + "&count=1&language=zh&format=json";
        checkCancelled();
        String response = transport.get(url);
        checkCancelled();
        JSONArray results = json(response).optJSONArray("results");
        if (results == null || results.length() == 0) throw new IOException("city_not_found");
        JSONObject r = results.getJSONObject(0);
        JSONObject loc = checkedLocation(new JSONObject().put("city", r.getString("name"))
                .put("latitude", r.get("latitude")).put("longitude", r.get("longitude"))
                .put("timezone", r.getString("timezone")));
        putCache(key, new JSONObject().put("fetched_at_ms", now).put("location", loc));
        return loc;
    }
    private static JSONObject checkedLocation(JSONObject loc) throws JSONException {
        city(loc.get("city")); number(loc.get("latitude"), -90, 90); number(loc.get("longitude"), -180, 180);
        WeatherDates.zone(loc.getString("timezone")); return loc;
    }
    private static JSONArray parseDaily(JSONObject raw) throws JSONException {
        if (raw.optBoolean("error", false)) throw new JSONException("provider_error");
        JSONObject daily = raw.getJSONObject("daily"), units = raw.getJSONObject("daily_units");
        if (!"°C".equals(units.getString("temperature_2m_min")) || !"°C".equals(units.getString("temperature_2m_max"))
                || !"%".equals(units.getString("precipitation_probability_max"))) throw new JSONException("unexpected_units");
        String[] fields = {"time", "weather_code", "temperature_2m_min", "temperature_2m_max", "precipitation_probability_max"};
        JSONArray[] columns = new JSONArray[fields.length];
        int length = daily.getJSONArray("time").length();
        if (length < 1 || length > WeatherContract.HORIZON) throw new JSONException("forecast_length");
        for (int j = 0; j < fields.length; j++) {
            columns[j] = daily.getJSONArray(fields[j]);
            if (columns[j].length() != length) throw new JSONException("forecast_alignment");
        }
        JSONArray out = new JSONArray(); String previous = null;
        for (int i = 0; i < length; i++) {
            String date = WeatherDates.plus(columns[0].getString(i), 0);
            if (previous != null && !WeatherDates.plus(previous, 1).equals(date)) throw new JSONException("forecast_dates");
            previous = date;
            int code = integer(columns[1].get(i), 0, 99);
            double min = number(columns[2].get(i), -100, 70), max = number(columns[3].get(i), -100, 70);
            if (min > max) throw new JSONException("temperature_order");
            JSONObject day = new JSONObject().put("date", date).put("weather_code", code)
                    .put("description", description(code)).put("min_c", min).put("max_c", max);
            // A missing probability is unknown, not zero percent.
            day.put("precipitation_probability", columns[4].isNull(i) ? JSONObject.NULL : number(columns[4].get(i), 0, 100));
            out.put(day);
        }
        return out;
    }
    private static JSONArray select(JSONArray all, String first, int count) throws JSONException {
        JSONArray chosen = new JSONArray();
        for (int n = 0; n < count; n++) {
            String date = WeatherDates.plus(first, n); JSONObject match = null;
            for (int i = 0; i < all.length(); i++) if (date.equals(all.getJSONObject(i).getString("date"))) match = all.getJSONObject(i);
            if (match == null) throw new JSONException("forecast_coverage");
            chosen.put(match);
        }
        return chosen;
    }
    public String query(String raw) {
        try {
            checkCancelled();
            validate(raw);
            JSONObject q = json(raw);
            if (q.has("location_mode")) return deviceQuery(q);
            long now = clock.now();
            JSONObject loc = location(q, now);
            checkCancelled();
            if (hourly(q)) return hourlyQuery(q, loc);
            String zone = loc.getString("timezone"), today = WeatherDates.today(now, zone);
            String first = q.has("date") ? q.getString("date") : WeatherDates.plus(today, q.optInt("offset", 0));
            int count = q.optInt("days", 1);
            if (first.compareTo(today) < 0 || WeatherDates.plus(first, count - 1).compareTo(WeatherDates.plus(today, 15)) > 0)
                return error("date_out_of_range");
            String key = "forecast:v1:" + loc.getDouble("latitude") + ":" + loc.getDouble("longitude") + ":" + zone;
            String saved = getCache(key); JSONObject cached = null; JSONArray cachedDays = null;
            if (saved != null) try {
                cached = json(saved);
                if (!(cached.get("fetched_at_ms") instanceof Number) || cached.getLong("fetched_at_ms") <= 0)
                    throw new JSONException("cache_timestamp");
                if (!zone.equals(cached.getJSONObject("raw").getString("timezone"))) throw new JSONException("timezone_mismatch");
                cachedDays = select(parseDaily(cached.getJSONObject("raw")), first, count);
            } catch (JSONException | IllegalArgumentException ignored) { cached = null; cachedDays = null; }
            checkCancelled();
            if (!q.optBoolean("force_refresh", false) && cached != null
                    && age(now, cached.getLong("fetched_at_ms"), WeatherContract.FRESH_MS))
                return result(loc, cachedDays, cached.getLong("fetched_at_ms"), "cache", false, "");
            try {
                if (Thread.currentThread().isInterrupted()) throw new IOException("cancelled");
                String url = "https://api.open-meteo.com/v1/forecast?latitude=" + loc.getDouble("latitude")
                        + "&longitude=" + loc.getDouble("longitude") + "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max"
                        + "&temperature_unit=celsius&forecast_days=16&timezone=" + URLEncoder.encode(zone, "UTF-8");
                JSONObject forecast = json(transport.get(url));
                if (!zone.equals(forecast.getString("timezone"))) throw new JSONException("timezone_mismatch");
                JSONArray selected = select(parseDaily(forecast), first, count);
                long fetched = clock.now();
                if (Thread.currentThread().isInterrupted()) throw new IOException("cancelled");
                putCache(key, new JSONObject().put("fetched_at_ms", fetched).put("raw", forecast));
                return result(loc, selected, fetched, "network", false, "");
            } catch (IOException | JSONException | IllegalArgumentException e) {
                if (Thread.currentThread().isInterrupted()) return error("cancelled");
                if (cached != null && age(clock.now(), cached.getLong("fetched_at_ms"), WeatherContract.STALE_MS))
                    return result(loc, cachedDays, cached.getLong("fetched_at_ms"), "stale_cache", true, "refresh_failed");
                return error("forecast_unavailable");
            }
        } catch (JSONException | IllegalArgumentException e) { return error("invalid_request_or_data"); }
        catch (IOException e) { return error(Thread.currentThread().isInterrupted() ? "cancelled" : "location_unavailable"); }
    }
    /** Epoch seconds from the provider avoid local-hour ambiguity across DST. */
    private static JSONArray hourlyData(JSONObject raw, long now) throws JSONException {
        if (raw.optBoolean("error", false)) throw new JSONException("provider_error");
        JSONObject units = raw.getJSONObject("hourly_units"), data = raw.getJSONObject("hourly");
        if (!"unixtime".equals(units.getString("time")) || !"°C".equals(units.getString("temperature_2m"))
                || !"%".equals(units.getString("precipitation_probability"))) throw new JSONException("hourly_units");
        JSONArray times = data.getJSONArray("time"), temperatures = data.getJSONArray("temperature_2m"),
                codes = data.getJSONArray("weather_code"), rain = data.getJSONArray("precipitation_probability");
        int n = times.length();
        if (n < 2 || n > 48 || temperatures.length() != n || codes.length() != n || rain.length() != n)
            throw new JSONException("hourly_alignment");
        long first = (now / WeatherContract.HOUR_MS + 1) * WeatherContract.HOUR_MS, previous = 0;
        JSONArray selected = new JSONArray();
        for (int i = 0; i < n; i++) {
            Object t = times.get(i);
            if (!(t instanceof Long || t instanceof Integer)) throw new JSONException("hourly_time_type");
            long seconds = ((Number)t).longValue();
            if (seconds <= 0 || seconds > Long.MAX_VALUE / 1000) throw new JSONException("hourly_time");
            long at = seconds * 1000;
            if (at % WeatherContract.HOUR_MS != 0 || (i > 0 && at - previous != WeatherContract.HOUR_MS))
                throw new JSONException("hourly_sequence");
            previous = at;
            double temperature = number(temperatures.get(i), -100, 70);
            int code = integer(codes.get(i), 0, 99);
            Object probability = rain.isNull(i) ? JSONObject.NULL : number(rain.get(i), 0, 100);
            if (at >= first && at < first + WeatherContract.NEXT_HOURS * WeatherContract.HOUR_MS)
                selected.put(new JSONObject().put("time_ms", at).put("temperature_c", temperature)
                        .put("weather_code", code).put("description", description(code)).put("precipitation_probability", probability));
        }
        if (selected.length() != WeatherContract.NEXT_HOURS) throw new JSONException("hourly_coverage");
        return selected;
    }
    private String hourlyQuery(JSONObject q, JSONObject loc) throws IOException, JSONException {
        String key = "forecast:hourly:v1:" + loc.getDouble("latitude") + ":" + loc.getDouble("longitude");
        long now = clock.now();
        String saved = getCache(key);
        if (saved != null && !q.optBoolean("force_refresh", false)) try {
            JSONObject entry = json(saved);
            Object stamp = entry.get("fetched_at_ms");
            if (!(stamp instanceof Long || stamp instanceof Integer)) throw new JSONException("cache_timestamp");
            long fetched = ((Number)stamp).longValue();
            if (age(now, fetched, WeatherContract.HOURLY_FRESH_MS)) {
                JSONArray selected = hourlyData(entry.getJSONObject("raw"), now);
                checkCancelled();
                return hourlyResult(loc, selected, now, fetched, "cache");
            }
        } catch (JSONException | IllegalArgumentException ignored) { }
        try {
            checkCancelled();
            String url = "https://api.open-meteo.com/v1/forecast?latitude=" + loc.getDouble("latitude")
                    + "&longitude=" + loc.getDouble("longitude")
                    + "&hourly=temperature_2m,weather_code,precipitation_probability"
                    + "&temperature_unit=celsius&forecast_hours=4&timeformat=unixtime&timezone=GMT";
            JSONObject raw = json(transport.get(url));
            checkCancelled();
            long fetched = clock.now();
            JSONArray selected = hourlyData(raw, fetched);
            putCache(key, new JSONObject().put("fetched_at_ms", fetched).put("raw", raw));
            return hourlyResult(loc, selected, fetched, fetched, "network");
        } catch (IOException | JSONException | IllegalArgumentException e) {
            return error(Thread.currentThread().isInterrupted() ? "cancelled" : "hourly_forecast_unavailable");
        }
    }
    private static String hourlyResult(JSONObject loc, JSONArray hours, long now, long fetched, String source) throws JSONException {
        java.text.SimpleDateFormat time = new java.text.SimpleDateFormat("MM月dd日HH点mm分Z", Locale.US);
        time.setTimeZone(WeatherDates.zone(loc.getString("timezone")));
        StringBuilder speech = new StringBuilder(loc.getString("city")).append("未来两小时的逐小时预报：");
        int face = 104;
        for (int i = 0; i < hours.length(); i++) {
            JSONObject hour = hours.getJSONObject(i);
            String description = hour.getString("description");
            speech.append(time.format(new java.util.Date(hour.getLong("time_ms")))).append("，")
                    .append(description).append("，气温").append(Math.round(hour.getDouble("temperature_c"))).append("度");
            if (!hour.isNull("precipitation_probability")) speech.append("，降水概率百分之")
                    .append(Math.round(hour.getDouble("precipitation_probability")));
            else speech.append("，降水概率暂无数据");
            speech.append("。");
            if (description.contains("雨") || description.contains("雪")) face = 122;
        }
        speech.append("这是逐小时预报，不是分钟级降雨预测。");
        return new JSONObject().put("version", WeatherContract.VERSION).put("ok", true)
                .put("forecast_type", WeatherContract.HOURLY).put("hours", hours).put("location", loc)
                .put("start_at_ms", now).put("end_at_ms", now + WeatherContract.NEXT_HOURS * WeatherContract.HOUR_MS)
                .put("fetched_at_ms", fetched).put("source", source).put("stale", false)
                .put("provider", "Open-Meteo").put("speech", speech.toString()).put("face", face).toString();
    }
    private static String result(JSONObject location, JSONArray days, long fetched, String source, boolean stale, String reason) throws JSONException {
        StringBuilder speech = new StringBuilder();
        if (stale) speech.append("天气更新暂未成功，以下是缓存预报，更新于").append(WeatherDates.today(fetched, location.getString("timezone"))).append("。");
        speech.append(location.getString("city")).append("的天气预报："); int face = 104;
        for (int i = 0; i < days.length(); i++) {
            JSONObject day = days.getJSONObject(i); String description = day.getString("description");
            speech.append(day.getString("date")).append("，").append(description).append("，最低")
                    .append(Math.round(day.getDouble("min_c"))).append("度，最高").append(Math.round(day.getDouble("max_c"))).append("度");
            if (!day.isNull("precipitation_probability")) speech.append("，降水概率百分之").append(Math.round(day.getDouble("precipitation_probability")));
            speech.append("。");
            if (description.contains("雨") || description.contains("雪")) face = 122;
        }
        return new JSONObject().put("version", WeatherContract.VERSION).put("ok", true).put("location", location)
                .put("source", source).put("stale", stale).put("fetched_at_ms", fetched)
                .put("reason", reason).put("provider", "Open-Meteo").put("days", days)
                .put("speech", speech.toString()).put("face", face).toString();
    }
    public static String error(String code) {
        try { return new JSONObject().put("version", WeatherContract.VERSION).put("ok", false)
                .put("error", code).put("speech", "天气查询暂未成功，请检查城市和网络后重试。").put("face", 101).toString(); }
        catch (JSONException e) { throw new IllegalStateException(e); }
    }
    public static String description(int code) {
        switch (code) {
            case 0: return "晴"; case 1: return "大部晴朗"; case 2: return "多云"; case 3: return "阴";
            case 45: case 48: return "雾"; case 51: case 53: case 55: return "毛毛雨";
            case 56: case 57: case 66: case 67: return "冻雨";
            case 61: return "小雨"; case 63: return "中雨"; case 65: return "大雨";
            case 71: return "小雪"; case 73: return "中雪"; case 75: return "大雪"; case 77: return "雪粒";
            case 80: case 81: case 82: return "阵雨"; case 85: case 86: return "阵雪";
            case 95: return "雷雨"; case 96: case 99: return "雷雨伴冰雹";
            default: return "天气状况待确认";
        }
    }
}
