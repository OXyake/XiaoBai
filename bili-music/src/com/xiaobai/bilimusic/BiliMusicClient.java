package com.xiaobai.bilimusic;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.GeneralSecurityException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HttpsURLConnection;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Network client for BiliMusic requests.
 * Uses OkHttp 3.2.0 with Android 4.4 TLS 1.2 support and Referer headers.
 * Provides mockable Transport abstraction for unit testing and offline verification.
 */
public final class BiliMusicClient {
    public interface Transport {
        String get(String url, Map<String, String> headers) throws IOException;
    }

    private final Transport transport;

    public BiliMusicClient() {
        this(createDefaultTransport());
    }

    public BiliMusicClient(Transport transport) {
        if (transport == null) throw new IllegalArgumentException("Transport must not be null");
        this.transport = transport;
    }

    public Transport getTransport() {
        return transport;
    }

    public String get(String url) throws IOException {
        return get(url, null);
    }

    public String get(String url, Map<String, String> extraHeaders) throws IOException {
        Map<String, String> headers = new HashMap<String, String>(BiliTrack.getAntiHotlinkingHeaders());
        if (extraHeaders != null) {
            headers.putAll(extraHeaders);
        }
        return transport.get(url, headers);
    }

    /**
     * Executes GET with exactly the specified headers, without forcing Bilibili Referer.
     */
    public String getRaw(String url, Map<String, String> headers) throws IOException {
        return transport.get(url, headers);
    }

    /** Creates standard transport: tries OkHttp 3.x, falls back to HttpURLConnection */
    public static Transport createDefaultTransport() {
        try {
            return new OkHttpTransport();
        } catch (Throwable t) {
            return new HttpUrlTransport();
        }
    }

    /**
     * OkHttp 3.2.0 Transport implementation.
     */
    public static final class OkHttpTransport implements Transport {
        private final OkHttpClient client;

        public OkHttpTransport() {
            this(buildOkHttpClient());
        }

        public OkHttpTransport(OkHttpClient client) {
            this.client = client;
        }

        private static OkHttpClient buildOkHttpClient() {
            OkHttpClient.Builder builder = new OkHttpClient.Builder()
                    .connectTimeout(8, TimeUnit.SECONDS)
                    .readTimeout(10, TimeUnit.SECONDS)
                    .writeTimeout(10, TimeUnit.SECONDS)
                    .followRedirects(true);
            try {
                builder.sslSocketFactory(BiliTls.socketFactory());
            } catch (GeneralSecurityException ignored) { }
            return builder.build();
        }

        @Override
        public String get(String url, Map<String, String> headers) throws IOException {
            Request.Builder reqBuilder = new Request.Builder().url(url);
            if (headers != null) {
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    reqBuilder.header(entry.getKey(), entry.getValue());
                }
            }
            Response response = client.newCall(reqBuilder.build()).execute();
            ResponseBody body = response.body();
            try {
                if (!response.isSuccessful()) {
                    throw new IOException("HTTP " + response.code() + ": " + response.message());
                }
                return body != null ? body.string() : "";
            } finally {
                if (body != null) body.close();
            }
        }
    }

    /**
     * Standard HttpURLConnection transport with BiliTls 1.2 support.
     */
    public static final class HttpUrlTransport implements Transport {
        private static final int MAX_RESPONSE_BYTES = 5 * 1024 * 1024; // 5 MB max for JSON

        @Override
        public String get(String urlStr, Map<String, String> headers) throws IOException {
            URL url = new URL(urlStr);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            if (conn instanceof HttpsURLConnection) {
                try {
                    ((HttpsURLConnection) conn).setSSLSocketFactory(BiliTls.socketFactory());
                } catch (GeneralSecurityException e) {
                    throw new IOException("TLS setup error: " + e.getMessage());
                }
            }
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(10000);
            conn.setInstanceFollowRedirects(true);
            conn.setUseCaches(false);

            if (headers != null) {
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    conn.setRequestProperty(entry.getKey(), entry.getValue());
                }
            }

            int code = conn.getResponseCode();
            if (code != 200 && code != 206) {
                conn.disconnect();
                throw new IOException("HTTP error: " + code);
            }

            InputStream in = conn.getInputStream();
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (out.size() + n > MAX_RESPONSE_BYTES) {
                        throw new IOException("Response body exceeded max allowed size");
                    }
                    out.write(buf, 0, n);
                }
                return new String(out.toByteArray(), "UTF-8");
            } finally {
                in.close();
                conn.disconnect();
            }
        }
    }
}
