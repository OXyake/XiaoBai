package com.xiaobai.weather;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.Locale;
import org.json.JSONException;
import org.json.JSONObject;

/** Immutable private runtime configuration; no environment, assets or global secret lookup. */
public final class QWeatherConfig {
    public static final String FILE_NAME = "qweather.json";
    private static final int MAX_CONFIG = 8192;
    private final String host, credential, header;
    private final int forecastDays;

    public QWeatherConfig(String host, String apiKey) {
        this(host, "api_key", apiKey, 7);
    }
    public QWeatherConfig(String host, String authType, String credential, int forecastDays) {
        if (host == null || host.length() > 253 || !host.matches(
                "(?i)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+qweatherapi\\.com"))
            throw new IllegalArgumentException("qweather_config_host");
        if (!("api_key".equals(authType) || "bearer_token".equals(authType)))
            throw new IllegalArgumentException("qweather_config_auth");
        if (credential == null || credential.length() < 1 || credential.length() > 4096
                || !credential.matches("[A-Za-z0-9._~-]+"))
            throw new IllegalArgumentException("qweather_config_credential");
        if (forecastDays < 1 || forecastDays > 10) throw new IllegalArgumentException("qweather_config_days");
        this.host = host.toLowerCase(Locale.US);
        this.header = "api_key".equals(authType) ? "X-QW-Api-Key" : "Authorization";
        this.credential = "api_key".equals(authType) ? credential : "Bearer " + credential;
        this.forecastDays = forecastDays;
    }
    public String host() { return host; }
    public int forecastDays() { return forecastDays; }
    String headerName() { return header; }
    String headerValue() { return credential; }
    @Override public String toString() { return "QWeatherConfig{credential=REDACTED}"; }

    public static QWeatherConfig parse(String raw) throws IOException {
        try {
            if (raw == null || raw.length() > MAX_CONFIG) throw new JSONException("size");
            JSONObject q = new JSONObject(raw);
            Iterator<?> keys = q.keys();
            while (keys.hasNext()) {
                String k = (String) keys.next();
                if (!("api_host".equals(k) || "api_key".equals(k) || "bearer_token".equals(k)
                        || "forecast_days".equals(k))) throw new JSONException("field");
            }
            if (q.has("api_key") == q.has("bearer_token")) throw new JSONException("auth");
            String auth = q.has("api_key") ? "api_key" : "bearer_token";
            if (!(q.get("api_host") instanceof String) || !(q.get(auth) instanceof String))
                throw new JSONException("type");
            int days = 7;
            if (q.has("forecast_days")) {
                Object v = q.get("forecast_days");
                if (!(v instanceof Number) || ((Number)v).doubleValue() != q.getInt("forecast_days"))
                    throw new JSONException("days_type");
                days = q.getInt("forecast_days");
            }
            return new QWeatherConfig(q.getString("api_host"), auth, q.getString(auth), days);
        } catch (JSONException | IllegalArgumentException e) { throw new IOException("qweather_config_invalid"); }
    }

    /** Called only by the deployed service or tests with their own temporary file. */
    public static QWeatherConfig load(File file) throws IOException {
        if (!file.exists()) throw new IOException("qweather_not_configured");
        if (!file.isFile() || !file.getAbsoluteFile().equals(file.getCanonicalFile())
                || file.length() > MAX_CONFIG) throw new IOException("qweather_config_invalid");
        try {
            FileInputStream in = new FileInputStream(file);
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[1024]; int n;
                while ((n = in.read(buf)) != -1) {
                    if (out.size() + n > MAX_CONFIG) throw new IOException("size");
                    out.write(buf, 0, n);
                }
                return parse(new String(out.toByteArray(), "UTF-8"));
            } finally { in.close(); }
        } catch (IOException e) { throw new IOException("qweather_config_invalid"); }
    }
}
