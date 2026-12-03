package com.xiaobai.weather;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.security.GeneralSecurityException;
import java.util.zip.GZIPInputStream;
import javax.net.ssl.HttpsURLConnection;

/** Credential-scoped HTTPS transport. Never forwards credentials to redirects or IP lookup. */
public final class QWeatherHttp implements WeatherEngine.Transport {
    interface Connections { HttpsURLConnection open(URL url) throws IOException; }
    private static final class SystemConnections implements Connections {
        public HttpsURLConnection open(URL url) throws IOException { return (HttpsURLConnection)url.openConnection(); }
    }
    public static final class Failure extends IOException {
        private static final long serialVersionUID = 1L;
        public final String code;
        Failure(String code) { super(code); this.code = code; }
    }
    private final QWeatherConfig config;
    private final Connections connections;
    public QWeatherHttp(QWeatherConfig config) { this(config, new SystemConnections()); }
    QWeatherHttp(QWeatherConfig config, Connections connections) {
        if (config == null || connections == null) throw new IllegalArgumentException("qweather_dependencies");
        this.config = config; this.connections = connections;
    }
    private URL endpoint(String value) throws IOException {
        URL u;
        try { u = new URL(value); } catch (Exception e) { throw new Failure("qweather_endpoint_invalid"); }
        if (!"https".equals(u.getProtocol()) || !config.host().equals(u.getHost()) || u.getPort() != -1
                || u.getUserInfo() != null || u.getRef() != null) throw new Failure("qweather_endpoint_invalid");
        String path = u.getPath(), query = u.getQuery();
        boolean valid = "/geo/v2/city/lookup".equals(path) && query != null
                && query.matches("location=(?:[A-Za-z0-9_.~*+\\-]|%[0-9A-Fa-f]{2}){1,768}&number=1&lang=zh");
        if (path.matches("/weather/v1/(daily|hourly)/-?[0-9]+(?:\\.[0-9]+)?/-?[0-9]+(?:\\.[0-9]+)?")) {
            String[] parts = path.split("/");
            double lat = Double.parseDouble(parts[4]), lon = Double.parseDouble(parts[5]);
            boolean daily = "daily".equals(parts[3]);
            valid = lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180 && query != null
                    && query.matches(daily ? "days=([1-9]|10)&localTime=true&lang=zh"
                                           : "hours=([1-9]|1[0-9]|2[0-5])&localTime=true&lang=zh");
        }
        if (!valid) throw new Failure("qweather_endpoint_invalid");
        return u;
    }
    static String statusCode(int status) {
        if (status == 401) return "qweather_auth_failed";
        if (status == 403) return "qweather_access_denied";
        if (status == 402 || status == 429) return "qweather_quota_exceeded";
        if (status == 404) return "qweather_not_found";
        if (status >= 500) return "qweather_service_error";
        return "qweather_http_error";
    }
    public String get(String url) throws IOException {
        URL target = endpoint(url);
        QWeatherEngine.checkCancelled();
        HttpsURLConnection c = null;
        try {
            c = connections.open(target);
            c.setSSLSocketFactory(WeatherTls.socketFactory());
            c.setConnectTimeout(5000); c.setReadTimeout(6000);
            c.setInstanceFollowRedirects(false); c.setUseCaches(false);
            c.setRequestProperty("User-Agent", "XiaobaiWeather/2.0");
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("Accept-Encoding", "gzip");
            c.setRequestProperty(config.headerName(), config.headerValue());
            QWeatherEngine.checkCancelled();
            int status = c.getResponseCode();
            QWeatherEngine.checkCancelled();
            if (status != 200) throw new Failure(statusCode(status));
            if (c.getContentLength() > WeatherEngine.MAX_BODY) throw new Failure("qweather_response_too_large");
            String encoding = c.getContentEncoding();
            if (encoding != null && !"gzip".equalsIgnoreCase(encoding) && !"identity".equalsIgnoreCase(encoding))
                throw new Failure("qweather_encoding_invalid");
            InputStream raw = c.getInputStream();
            try {
                InputStream in = "gzip".equalsIgnoreCase(encoding) ? new GZIPInputStream(raw) : raw;
                try {
                    ByteArrayOutputStream out = new ByteArrayOutputStream(); byte[] buf = new byte[4096]; int n;
                    long started = System.nanoTime();
                    while ((n = in.read(buf)) != -1) {
                        QWeatherEngine.checkCancelled();
                        if (out.size() + n > WeatherEngine.MAX_BODY) throw new Failure("qweather_response_too_large");
                        if (System.nanoTime() - started > 10000000000L) throw new Failure("qweather_response_timeout");
                        out.write(buf, 0, n);
                    }
                    QWeatherEngine.checkCancelled();
                    return new String(out.toByteArray(), "UTF-8");
                } finally { in.close(); }
            } finally { raw.close(); }
        } catch (Failure e) { throw e; }
        catch (IOException | GeneralSecurityException e) {
            throw new Failure(Thread.currentThread().isInterrupted() ? "cancelled" : "qweather_transport_error");
        } finally { if (c != null) c.disconnect(); }
    }
}
