package com.xiaobai.weather;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.security.GeneralSecurityException;
import javax.net.ssl.HttpsURLConnection;

/** HTTPS only, verified instance TLS, no redirects, bounded body and timeouts. */
public final class WeatherHttp implements WeatherEngine.Transport {
    public String get(String url) throws IOException {
        URL target = new URL(url);
        boolean selfIp = "https://ipwho.is/".equals(url);
        if (!"https".equals(target.getProtocol()) || !("api.open-meteo.com".equals(target.getHost())
                || "geocoding-api.open-meteo.com".equals(target.getHost()) || selfIp)
                || target.getPort() != -1 || target.getUserInfo() != null || target.getRef() != null)
            throw new IOException("endpoint_invalid");
        HttpsURLConnection connection = (HttpsURLConnection)target.openConnection();
        try {
            try { connection.setSSLSocketFactory(WeatherTls.socketFactory()); }
            catch (GeneralSecurityException e) { throw new IOException("tls_initialization", e); }
            connection.setConnectTimeout(5000); connection.setReadTimeout(6000);
            connection.setInstanceFollowRedirects(false); connection.setUseCaches(false);
            connection.setRequestProperty("User-Agent", "XiaobaiWeather/1.0");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Accept-Encoding", "identity");
            if (Thread.currentThread().isInterrupted()) throw new IOException("cancelled");
            int status = connection.getResponseCode();
            if (status != 200) throw new IOException("http_" + status);
            if (connection.getContentLength() > WeatherEngine.MAX_BODY) throw new IOException("response_too_large");
            InputStream input = connection.getInputStream();
            try {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream(); byte[] buffer = new byte[4096];
                int count;
                long start = System.nanoTime();
                while ((count = input.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("cancelled");
                    if (bytes.size() + count > WeatherEngine.MAX_BODY) throw new IOException("response_too_large");
                    if (System.nanoTime() - start > 10000000000L) throw new IOException("response_timeout");
                    bytes.write(buffer, 0, count);
                }
                return new String(bytes.toByteArray(), "UTF-8");
            } finally { input.close(); }
        } finally { connection.disconnect(); }
    }
}
