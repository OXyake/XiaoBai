package com.xiaobai.weather;

import com.xiaobai.module.WeatherContract;
import com.xiaobai.module.WeatherDates;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URLEncoder;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Pure JVM/API19 QWeather v1 adapter. No device APIs, credentials or implicit provider switching. */
public final class QWeatherEngine implements WeatherBackend {
    private static final long HOUR = 3600000L, GEO_TTL = 14L * 86400000L, IP_TTL = 600000L;
    private final QWeatherConfig config;
    private final WeatherEngine.Transport transport, ipTransport;
    private final WeatherEngine.Cache cache;
    private final WeatherEngine.Clock clock;

    public QWeatherEngine(QWeatherConfig config, WeatherEngine.Transport transport,
                          WeatherEngine.Cache cache, WeatherEngine.Clock clock) {
        this(config, transport, cache, clock, null);
    }
    public QWeatherEngine(QWeatherConfig config, WeatherEngine.Transport transport,
                          WeatherEngine.Cache cache, WeatherEngine.Clock clock, WeatherEngine.Transport ipTransport) {
        if (config == null || transport == null || cache == null || clock == null)
            throw new IllegalArgumentException("qweather_dependencies");
        this.config = config; this.transport = transport; this.cache = cache; this.clock = clock; this.ipTransport = ipTransport;
    }
    static void checkCancelled() throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("cancelled");
    }
    private static JSONObject json(String raw) throws JSONException {
        if (raw == null || raw.length() > WeatherEngine.MAX_BODY) throw new JSONException("json_size");
        return new JSONObject(raw);
    }
    private static String text(Object v, int max) throws JSONException {
        if (!(v instanceof String)) throw new JSONException("text_type");
        String s = (String)v;
        if (s.trim().length() == 0 || s.length() > max || s.matches("(?s).*[\\p{Cntrl}].*"))
            throw new JSONException("text_value");
        return s;
    }
    private static double number(Object v, double low, double high) throws JSONException {
        if (!(v instanceof Number)) throw new JSONException("number_type");
        double n = ((Number)v).doubleValue();
        if (Double.isNaN(n) || Double.isInfinite(n) || n < low || n > high) throw new JSONException("number_range");
        return n;
    }
    private static int integer(Object v, int low, int high) throws JSONException {
        double n = number(v, low, high);
        if (n != Math.floor(n)) throw new JSONException("integer_type");
        return (int)n;
    }
    private static String kind(JSONObject q) throws JSONException {
        String kind = q.has("kind") ? text(q.get("kind"), 10)
                : q.has("forecast_type") ? text(q.get("forecast_type"), 10) : "daily";
        if (!("daily".equals(kind) || "hourly".equals(kind))
                || (q.has("forecast_type") && !kind.equals(q.get("forecast_type")))) throw new JSONException("request_kind");
        return kind;
    }
    public static void validate(String raw) throws JSONException {
        if (raw == null || raw.length() > WeatherContract.MAX_REQUEST) throw new JSONException("request_size");
        JSONObject q = json(raw); boolean hourly = "hourly".equals(kind(q)), ip = q.has("location_mode");
        java.util.Iterator<?> keys = q.keys();
        String allowed = ip ? " version location_mode when force_refresh fallback kind forecast_type hours "
                : " version city latitude longitude timezone date offset days force_refresh kind forecast_type hours ";
        while (keys.hasNext()) if (!allowed.contains(" " + keys.next() + " ")) throw new JSONException("request_field");
        integer(q.get("version"), WeatherContract.VERSION, WeatherContract.VERSION);
        if (q.has("force_refresh") && !(q.get("force_refresh") instanceof Boolean)) throw new JSONException("force_type");
        if (hourly) {
            integer(q.get("hours"), 2, 2);
            if (q.has("days") || q.has("offset") || q.has("date")) throw new JSONException("hourly_date_fields");
        } else if (q.has("hours")) throw new JSONException("daily_hours");
        if (ip) {
            if (!"device_ip".equals(q.get("location_mode"))) throw new JSONException("location_mode");
            String when = text(q.get("when"), 512);
            if (hourly != WeatherContract.nextTwoHours(when)
                    || (!hourly && (when.contains("小时") || when.contains("分钟")))) throw new JSONException("when_forecast_type");
            if (q.has("fallback")) {
                JSONObject fixed = q.getJSONObject("fallback");
                if (fixed.has("location_mode") || !kind(q).equals(kind(fixed))) throw new JSONException("fallback_kind");
                validate(fixed.toString());
            }
        } else {
            String city = text(q.get("city"), 64);
            if (!city.matches("[\\p{L}\\p{M} .'-]+")) throw new JSONException("city_invalid");
            if (q.has("latitude") != q.has("longitude")) throw new JSONException("coordinates_pair");
            if (q.has("latitude")) {
                number(q.get("latitude"), -90, 90); number(q.get("longitude"), -180, 180);
                if (!q.has("timezone")) throw new JSONException("timezone_required");
            }
            if (q.has("timezone")) WeatherDates.zone(text(q.get("timezone"), 80));
            if (!hourly) {
                int offset = q.has("offset") ? integer(q.get("offset"), 0, 15) : 0;
                int days = q.has("days") ? integer(q.get("days"), 1, 7) : 1;
                if (offset + days > 16) throw new JSONException("range");
                if (q.has("date")) WeatherDates.plus(text(q.get("date"), 10), 0);
            }
        }
    }
    private static boolean age(long now, long at, long ttl) { return at > 0 && now >= at && now - at < ttl; }
    private long now() throws JSONException {
        long n = clock.now();
        if (n <= 0 || n > 253402214400000L) throw new JSONException("clock_invalid");
        return n;
    }
    private String read(String key) {
        try { return cache.get(key); } catch (IOException e) { return null; }
    }
    private void save(String key, JSONObject value) throws IOException {
        checkCancelled();
        try { cache.put(key, value.toString()); } catch (IOException ignored) { }
        checkCancelled();
    }
    private static void provider(JSONObject r) throws IOException, JSONException {
        if (r.has("error")) {
            JSONObject error = r.getJSONObject("error");
            throw new QWeatherHttp.Failure(QWeatherHttp.statusCode(integer(error.get("status"), 100, 599)));
        }
        if (r.has("code") && !"200".equals(r.getString("code"))) {
            String code = r.getString("code");
            if (code.matches("[0-9]{3}")) throw new QWeatherHttp.Failure(QWeatherHttp.statusCode(Integer.parseInt(code)));
            throw new JSONException("provider_code");
        }
    }
    private static double geoNumber(Object value, double low, double high) throws JSONException {
        if (!(value instanceof String) || !((String)value).matches("-?[0-9]+(?:\\.[0-9]+)?"))
            throw new JSONException("geo_number");
        return number(Double.valueOf((String)value), low, high);
    }
    private static JSONObject checkedLocation(JSONObject loc) throws JSONException {
        String city = text(loc.get("city"), 64), zone = text(loc.get("timezone"), 80);
        if (!city.matches("[\\p{L}\\p{M} .'-]+")) throw new JSONException("city_invalid");
        WeatherDates.zone(zone);
        return new JSONObject().put("city", city).put("latitude", number(loc.get("latitude"), -90, 90))
                .put("longitude", number(loc.get("longitude"), -180, 180)).put("timezone", zone);
    }
    private JSONObject location(JSONObject q, long now) throws IOException, JSONException {
        if (q.has("latitude")) return checkedLocation(q);
        String name = q.getString("city");
        String key = "qweather:geo:v1:" + config.host() + ":" + name.toLowerCase(Locale.US);
        String saved = read(key);
        if (!q.optBoolean("force_refresh", false) && saved != null) try {
            JSONObject entry = json(saved);
            if (age(now, timestamp(entry), GEO_TTL)) return checkedLocation(entry.getJSONObject("location"));
        } catch (JSONException | IllegalArgumentException ignored) { }
        checkCancelled();
        JSONObject r = json(transport.get("https://" + config.host() + "/geo/v2/city/lookup?location="
                + URLEncoder.encode(name, "UTF-8") + "&number=1&lang=zh"));
        checkCancelled(); provider(r);
        JSONArray found = r.getJSONArray("location");
        if (found.length() == 0) throw new QWeatherHttp.Failure("qweather_city_not_found");
        JSONObject v = found.getJSONObject(0);
        JSONObject loc = checkedLocation(new JSONObject().put("city", v.get("name"))
                .put("latitude", geoNumber(v.get("lat"), -90, 90)).put("longitude", geoNumber(v.get("lon"), -180, 180))
                .put("timezone", v.get("tz")));
        save(key, new JSONObject().put("fetched_at_ms", now()).put("location", loc));
        return loc;
    }
    private JSONObject ipLocation() throws IOException, JSONException {
        if (ipTransport == null) throw new IOException("ip_location_unavailable");
        checkCancelled();
        JSONObject r = json(ipTransport.get("https://ipwho.is/"));
        checkCancelled();
        if (!Boolean.TRUE.equals(r.get("success"))) throw new IOException("ip_location_error");
        String country = text(r.get("country_code"), 2);
        if (!country.matches("[A-Z]{2}")) throw new JSONException("country_invalid");
        JSONObject loc = checkedLocation(new JSONObject().put("city", r.get("city"))
                .put("latitude", r.get("latitude")).put("longitude", r.get("longitude"))
                .put("timezone", r.getJSONObject("timezone").get("id")));
        if (!loc.getString("city").matches(".*\\p{L}.*")) throw new JSONException("city_invalid");
        long at = now();
        return loc.put("country_code", country).put("source", "ipwho.is").put("source_url", "https://ipwho.is/")
                .put("method", "egress_ip").put("accuracy", "city_approximate")
                .put("fetched_at_ms", at).put("expires_at_ms", at + IP_TTL);
    }
    private String deviceQuery(JSONObject q) throws IOException, JSONException {
        JSONObject loc;
        try { loc = ipLocation(); }
        catch (IOException | JSONException | IllegalArgumentException e) {
            checkCancelled();
            if (!q.has("fallback")) return WeatherEngine.error("location_unavailable");
            JSONObject fixed = new JSONObject(q.getJSONObject("fallback").toString());
            if ("hourly".equals(kind(q))) {
                fixed.remove("days"); fixed.remove("date"); fixed.remove("offset");
                fixed.put("kind", "hourly").put("hours", q.getInt("hours"));
            }
            if (q.optBoolean("force_refresh", false)) fixed.put("force_refresh", true);
            JSONObject result = json(query(fixed.toString()));
            checkCancelled();
            if (result.getBoolean("ok")) {
                result.getJSONObject("location").put("source", "configured_fallback").put("method", "configured_city")
                        .put("requested_city", fixed.getString("city"));
                result.put("location_failure", "network_location_failed");
                result.put("speech", "网络定位暂未成功，按已保存城市，" + result.getString("speech"));
            }
            return result.toString();
        }
        long at = now();
        if (!age(at, loc.getLong("fetched_at_ms"), IP_TTL)) return WeatherEngine.error("location_expired");
        JSONObject fixed = checkedLocation(loc).put("version", WeatherContract.VERSION)
                .put("force_refresh", q.optBoolean("force_refresh", false));
        if ("hourly".equals(kind(q))) fixed.put("kind", "hourly").put("hours", q.getInt("hours"));
        else {
            WeatherDates.Range range = WeatherDates.parse(q.getString("when"), loc.getString("timezone"), at);
            fixed.put("date", range.date == null ? WeatherDates.plus(WeatherDates.today(at, loc.getString("timezone")), range.offset) : range.date)
                    .put("days", range.days);
        }
        JSONObject result = json(query(fixed.toString()));
        checkCancelled();
        if (!age(now(), loc.getLong("fetched_at_ms"), IP_TTL)) return WeatherEngine.error("location_expired");
        result.put("location", loc);
        if (result.getBoolean("ok")) result.put("speech", "按当前网络出口估算城市，" + result.getString("speech"));
        return result.toString();
    }
    /** Strict ISO8601 with explicit offset; Java 7/API19 compatible, epoch milliseconds. */
    static long instant(Object value) throws JSONException {
        String s = text(value, 32);
        if (!s.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}(?::[0-9]{2})?(?:Z|[+-][0-9]{2}:[0-9]{2})"))
            throw new JSONException("forecast_time");
        int end = s.endsWith("Z") ? s.length() - 1 : s.length() - 6;
        String offset = s.substring(end);
        if (!"Z".equals(offset)) {
            int h = Integer.parseInt(offset.substring(1, 3)), m = Integer.parseInt(offset.substring(4, 6));
            if (h > 14 || m > 59 || (h == 14 && m != 0)) throw new JSONException("forecast_offset");
        }
        SimpleDateFormat fmt = new SimpleDateFormat(end == 16 ? "yyyy-MM-dd'T'HH:mm" : "yyyy-MM-dd'T'HH:mm:ss", Locale.US);
        fmt.setLenient(false); fmt.setTimeZone(TimeZone.getTimeZone("Z".equals(offset) ? "UTC" : "GMT" + offset));
        ParsePosition p = new ParsePosition(0); Date date = fmt.parse(s.substring(0, end), p);
        if (date == null || p.getIndex() != end || date.getTime() <= 0) throw new JSONException("forecast_time");
        return date.getTime();
    }
    private static Calendar local(long ms, String zone) {
        Calendar c = Calendar.getInstance(WeatherDates.zone(zone), Locale.US); c.setTimeInMillis(ms); return c;
    }
    private static boolean wholeHour(long ms, String zone) {
        Calendar c = local(ms, zone);
        return c.get(Calendar.MINUTE) == 0 && c.get(Calendar.SECOND) == 0 && c.get(Calendar.MILLISECOND) == 0;
    }
    private static double temperature(JSONObject r, String key) throws JSONException {
        JSONObject n = r.getJSONObject(key);
        if (!"°C".equals(n.get("unit"))) throw new JSONException("temperature_unit");
        return number(n.get("value"), -100, 70);
    }
    private static JSONObject condition(JSONObject r) throws JSONException {
        JSONObject c = r.getJSONObject("condition");
        String code = text(c.get("code"), 4);
        if (!code.matches("[0-9]{3,4}")) throw new JSONException("condition_code");
        return new JSONObject().put("weather_code", Integer.parseInt(code))
                .put("description", text(c.get("text"), 64));
    }
    private static Object probability(JSONObject r) throws JSONException {
        if (!r.has("precipitation") || r.isNull("precipitation")) return JSONObject.NULL;
        JSONObject p = r.getJSONObject("precipitation");
        return !p.has("probability") || p.isNull("probability") ? JSONObject.NULL
                : Double.valueOf(number(p.get("probability"), 0, 1) * 100);
    }
    private static JSONArray parseRows(JSONObject raw, String kind, String zone) throws JSONException, IOException {
        provider(raw);
        boolean hourly = "hourly".equals(kind);
        JSONArray values = raw.getJSONArray(hourly ? "hours" : "days"), rows = new JSONArray();
        if (values.length() < 1 || values.length() > (hourly ? 25 : 10)) throw new JSONException("forecast_length");
        long previous = -1; String previousDate = null;
        for (int i = 0; i < values.length(); i++) {
            JSONObject v = values.getJSONObject(i), row;
            if (hourly) {
                long at = instant(v.get("forecastTime"));
                if (!wholeHour(at, zone) || (previous != -1 && at - previous != HOUR)) throw new JSONException("hour_alignment");
                previous = at;
                row = condition(v).put("at_ms", at).put("temp_c", temperature(v, "temperature"))
                        .put("precipitation_probability", probability(v));
            } else {
                long start = instant(v.get("forecastStartTime")), end = instant(v.get("forecastEndTime"));
                String date = WeatherDates.today(start, zone);
                if (!wholeHour(start, zone) || local(start, zone).get(Calendar.HOUR_OF_DAY) != 0
                        || !wholeHour(end, zone) || local(end, zone).get(Calendar.HOUR_OF_DAY) != 0
                        || !WeatherDates.plus(date, 1).equals(WeatherDates.today(end, zone))
                        || (previousDate != null && !WeatherDates.plus(previousDate, 1).equals(date)))
                    throw new JSONException("daily_alignment");
                previousDate = date;
                double min = temperature(v, "temperatureMin"), max = temperature(v, "temperatureMax");
                if (min > max) throw new JSONException("temperature_order");
                JSONObject day = condition(v.getJSONObject("daytime")), night = condition(v.getJSONObject("nighttime"));
                Object dp = probability(v.getJSONObject("daytime")), np = probability(v.getJSONObject("nighttime"));
                // Day/night probabilities cover different periods; do not invent an all-day probability.
                row = day.put("date", date).put("min_c", min).put("max_c", max)
                        .put("night_description", night.getString("description")).put("night_weather_code", night.getInt("weather_code"))
                        .put("precipitation_probability", JSONObject.NULL)
                        .put("day_precipitation_probability", dp).put("night_precipitation_probability", np);
            }
            rows.put(row);
        }
        return rows;
    }
    private static JSONArray select(JSONArray rows, String kind, String first, int count, long now) throws JSONException {
        JSONArray chosen = new JSONArray();
        if ("hourly".equals(kind)) {
            long previous = 0;
            for (int i = 0; i < rows.length() && chosen.length() < count; i++) {
                JSONObject row = rows.getJSONObject(i); long at = row.getLong("at_ms");
                if (at <= now) continue;
                if ((previous == 0 && at - now > HOUR) || (previous != 0 && at - previous != HOUR))
                    throw new JSONException("hour_coverage");
                chosen.put(row); previous = at;
            }
        } else {
            for (int n = 0; n < count; n++) {
                String date = WeatherDates.plus(first, n);
                for (int i = 0; i < rows.length(); i++)
                    if (date.equals(rows.getJSONObject(i).getString("date"))) { chosen.put(rows.getJSONObject(i)); break; }
            }
        }
        if (chosen.length() != count) throw new JSONException("forecast_coverage");
        return chosen;
    }
    private static long timestamp(JSONObject entry) throws JSONException {
        Object v = entry.get("fetched_at_ms");
        if (!(v instanceof Long || v instanceof Integer) || ((Number)v).longValue() <= 0) throw new JSONException("cache_timestamp");
        return ((Number)v).longValue();
    }
    private static String coord(double v) { return BigDecimal.valueOf(v).stripTrailingZeros().toPlainString(); }
    public String query(String raw) {
        try {
            checkCancelled(); validate(raw);
            JSONObject q = json(raw);
            if (q.has("location_mode")) return deviceQuery(q);
            JSONObject loc = location(q, now());
            checkCancelled();
            long at = now(); String zone = loc.getString("timezone");
            String kind = kind(q), today = WeatherDates.today(at, zone);
            boolean hourly = "hourly".equals(kind);
            String first = hourly ? null : q.has("date") ? q.getString("date") : WeatherDates.plus(today, q.optInt("offset", 0));
            int count = hourly ? q.getInt("hours") : q.optInt("days", 1);
            if (!hourly && (first.compareTo(today) < 0 || WeatherDates.plus(first, count - 1)
                    .compareTo(WeatherDates.plus(today, config.forecastDays() - 1)) > 0))
                return WeatherEngine.error("date_out_of_range");
            String coordinates = coord(loc.getDouble("latitude")) + "/" + coord(loc.getDouble("longitude"));
            int horizon = hourly ? count + 1 : config.forecastDays();
            String key = "qweather:forecast:v1:" + config.host() + ":" + kind + ":" + horizon + ":" + coordinates + ":" + zone;
            String saved = read(key); JSONObject cached = null; JSONArray cachedRows = null; long fetched = 0;
            if (saved != null) try {
                cached = json(saved); fetched = timestamp(cached);
                if (!zone.equals(cached.getString("timezone"))) throw new JSONException("cache_zone");
                cachedRows = parseRows(cached.getJSONObject("raw"), kind, zone);
                select(cachedRows, kind, first, count, at);
            } catch (IOException | JSONException | IllegalArgumentException ignored) { cached = null; cachedRows = null; }
            checkCancelled();
            if (!q.optBoolean("force_refresh", false) && cached != null && age(at, fetched, hourly ? 600000L : WeatherContract.FRESH_MS))
                return result(loc, select(cachedRows, kind, first, count, at), kind, fetched, "cache", "");
            try {
                checkCancelled();
                JSONObject response = json(transport.get("https://" + config.host() + "/weather/v1/" + kind + "/" + coordinates
                        + (hourly ? "?hours=" : "?days=") + horizon + "&localTime=true&lang=zh"));
                checkCancelled();
                JSONArray rows = parseRows(response, kind, zone);
                long completed = now();
                JSONArray selected = select(rows, kind, first, count, completed);
                // Store validated forecast fields only, omitting provider metadata and unknown top-level fields.
                JSONObject payload = new JSONObject().put(hourly ? "hours" : "days", response.getJSONArray(hourly ? "hours" : "days"));
                save(key, new JSONObject().put("fetched_at_ms", completed).put("timezone", zone).put("raw", payload));
                return result(loc, selected, kind, completed, "network", "");
            } catch (IOException | JSONException | IllegalArgumentException e) {
                checkCancelled();
                String reason = e instanceof QWeatherHttp.Failure ? ((QWeatherHttp.Failure)e).code : "qweather_forecast_unavailable";
                if (cached != null && age(now(), fetched, hourly ? HOUR : WeatherContract.STALE_MS)) {
                    try { return result(loc, select(cachedRows, kind, first, count, now()), kind, fetched, "stale_cache", reason); }
                    catch (JSONException ignored) { }
                }
                return WeatherEngine.error(reason);
            }
        } catch (QWeatherHttp.Failure e) { return WeatherEngine.error(e.code); }
        catch (IOException e) { return WeatherEngine.error(Thread.currentThread().isInterrupted() ? "cancelled" : "location_unavailable"); }
        catch (JSONException | IllegalArgumentException e) { return WeatherEngine.error("invalid_request_or_data"); }
    }
    private static String result(JSONObject loc, JSONArray rows, String kind, long fetched, String source, String reason) throws JSONException {
        boolean stale = "stale_cache".equals(source), hourly = "hourly".equals(kind);
        StringBuilder speech = new StringBuilder();
        if (stale) speech.append("天气更新暂未成功，以下是缓存预报。");
        speech.append(loc.getString("city")).append(hourly ? "的逐小时天气预报：" : "的天气预报：");
        int face = 104;
        SimpleDateFormat time = new SimpleDateFormat("MM月dd日HH点", Locale.CHINA);
        time.setTimeZone(WeatherDates.zone(loc.getString("timezone")));
        for (int i = 0; i < rows.length(); i++) {
            JSONObject r = rows.getJSONObject(i); String desc = r.getString("description");
            if (hourly) {
                speech.append(time.format(new Date(r.getLong("at_ms")))).append("，").append(desc)
                        .append("，").append(Math.round(r.getDouble("temp_c"))).append("度");
                if (!r.isNull("precipitation_probability")) speech.append("，降水概率百分之").append(Math.round(r.getDouble("precipitation_probability")));
            } else {
                speech.append(r.getString("date")).append("，白天").append(desc).append("，夜间").append(r.getString("night_description"))
                        .append("，最低").append(Math.round(r.getDouble("min_c"))).append("度，最高").append(Math.round(r.getDouble("max_c"))).append("度");
            }
            speech.append("。");
            if (desc.contains("雨") || desc.contains("雪") || r.optString("night_description").contains("雨") || r.optString("night_description").contains("雪")) face = 122;
        }
        return new JSONObject().put("version", WeatherContract.VERSION).put("ok", true).put("provider", "QWeather")
                .put("attribution", "https://developer.qweather.com/attribution.html").put("kind", kind)
                .put("location", loc).put(hourly ? "hours" : "days", rows).put("fetched_at_ms", fetched)
                .put("source", source).put("stale", stale).put("reason", reason).put("speech", speech.toString()).put("face", face).toString();
    }
}
