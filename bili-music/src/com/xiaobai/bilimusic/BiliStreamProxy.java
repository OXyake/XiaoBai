package com.xiaobai.bilimusic;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.security.GeneralSecurityException;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import javax.net.ssl.HttpsURLConnection;

/**
 * Lightweight local HTTP proxy for streaming Bilibili media to Android MediaPlayer.
 * Listens on 127.0.0.1 and forwards media streams with Bilibili anti-hotlinking headers (Referer + User-Agent).
 * Transparently supports HTTP 206 Partial Content (Range headers) for seeking.
 * Fully compatible with Android 4.4 (API 19) and Java 7.
 */
public final class BiliStreamProxy {
    private static final String TAG = "BiliStreamProxy";

    private final InetAddress bindAddress;
    private final int requestedPort;
    private ServerSocket serverSocket;
    private ExecutorService threadPool;
    private volatile boolean running;
    private int boundPort;

    public BiliStreamProxy() {
        this(0); // 0 = bind to any available ephemeral port
    }

    public BiliStreamProxy(int port) {
        try {
            this.bindAddress = InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
        } catch (Exception e) {
            throw new RuntimeException("Failed to resolve localhost", e);
        }
        this.requestedPort = port;
    }

    /**
     * Starts the local proxy server.
     */
    public synchronized void start() throws IOException {
        if (running) return;
        serverSocket = new ServerSocket(requestedPort, 16, bindAddress);
        boundPort = serverSocket.getLocalPort();
        running = true;

        threadPool = Executors.newCachedThreadPool(new ProxyThreadFactory());

        Thread acceptThread = new Thread(new AcceptRunnable(this), "BiliProxyAccept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    private static final class ProxyThreadFactory implements ThreadFactory {
        private int count = 0;
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "BiliProxyWorker-" + (++count));
            t.setDaemon(true);
            return t;
        }
    }

    private static final class AcceptRunnable implements Runnable {
        private final BiliStreamProxy proxy;
        AcceptRunnable(BiliStreamProxy proxy) {
            this.proxy = proxy;
        }
        @Override
        public void run() {
            proxy.acceptLoop();
        }
    }

    /**
     * Stops the local proxy server and cleans up resources.
     */
    public synchronized void stop() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) { }
            serverSocket = null;
        }
        if (threadPool != null) {
            threadPool.shutdownNow();
            threadPool = null;
        }
    }

    public boolean isRunning() {
        return running;
    }

    public int getPort() {
        return boundPort;
    }

    /**
     * Generates a local proxy URL for a target Bilibili CDN stream URL.
     */
    public String getProxyUrl(String targetUrl) {
        if (!running || targetUrl == null || targetUrl.isEmpty()) {
            return targetUrl;
        }
        try {
            String encoded = URLEncoder.encode(targetUrl, "UTF-8");
            return "http://127.0.0.1:" + boundPort + "/stream?target=" + encoded;
        } catch (Exception e) {
            return targetUrl;
        }
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket client = serverSocket.accept();
                client.setSoTimeout(15000);
                if (!running) {
                    closeQuietly(client);
                    break;
                }
                threadPool.execute(new ProxyHandler(client));
            } catch (SocketException se) {
                // ServerSocket closed
                break;
            } catch (IOException e) {
                if (!running) break;
            }
        }
    }

    /**
     * Handles an incoming HTTP request from MediaPlayer.
     */
    static final class ProxyHandler implements Runnable {
        private final Socket client;

        ProxyHandler(Socket client) {
            this.client = client;
        }

        @Override
        public void run() {
            InputStream clientIn = null;
            OutputStream clientOut = null;
            HttpURLConnection upstream = null;
            try {
                clientIn = client.getInputStream();
                clientOut = client.getOutputStream();

                BufferedReader reader = new BufferedReader(new InputStreamReader(clientIn, "ISO-8859-1"));
                String requestLine = reader.readLine();
                if (requestLine == null || requestLine.isEmpty()) {
                    return;
                }

                String[] parts = requestLine.split(" ");
                if (parts.length < 2) return;
                String method = parts[0];
                String path = parts[1];

                // Read client headers
                String rangeHeader = null;
                String line;
                while ((line = reader.readLine()) != null && !line.isEmpty()) {
                    int colon = line.indexOf(':');
                    if (colon > 0) {
                        String name = line.substring(0, colon).trim();
                        String value = line.substring(colon + 1).trim();
                        if ("Range".equalsIgnoreCase(name)) {
                            rangeHeader = value;
                        }
                    }
                }

                // Parse target url from query string
                String targetUrl = null;
                int queryIdx = path.indexOf('?');
                if (queryIdx >= 0 && queryIdx < path.length() - 1) {
                    String query = path.substring(queryIdx + 1);
                    for (String param : query.split("&")) {
                        int eq = param.indexOf('=');
                        if (eq > 0) {
                            String k = param.substring(0, eq);
                            String v = param.substring(eq + 1);
                            if ("target".equals(k)) {
                                targetUrl = URLDecoder.decode(v, "UTF-8");
                                break;
                            }
                        }
                    }
                }

                if (targetUrl == null || (!targetUrl.startsWith("http://") && !targetUrl.startsWith("https://"))) {
                    send404(clientOut);
                    return;
                }

                // Connect to upstream Bilibili CDN with anti-hotlinking headers
                URL url = new URL(targetUrl);
                upstream = (HttpURLConnection) url.openConnection();
                if (upstream instanceof HttpsURLConnection) {
                    try {
                        ((HttpsURLConnection) upstream).setSSLSocketFactory(BiliTls.socketFactory());
                    } catch (GeneralSecurityException ignored) { }
                }
                upstream.setConnectTimeout(8000);
                upstream.setReadTimeout(12000);
                upstream.setInstanceFollowRedirects(true);
                upstream.setRequestMethod(method);

                // Anti-hotlinking headers
                upstream.setRequestProperty("User-Agent", BiliMusicContract.USER_AGENT);
                upstream.setRequestProperty("Referer", BiliMusicContract.REFERER);
                upstream.setRequestProperty("Accept", "*/*");
                if (rangeHeader != null) {
                    upstream.setRequestProperty("Range", rangeHeader);
                }

                int statusCode = upstream.getResponseCode();
                String statusMessage = upstream.getResponseMessage();
                if (statusMessage == null) statusMessage = statusCode == 206 ? "Partial Content" : "OK";

                // Build response line and headers
                StringBuilder respHeader = new StringBuilder();
                respHeader.append("HTTP/1.1 ").append(statusCode).append(" ").append(statusMessage).append("\r\n");

                String contentType = upstream.getHeaderField("Content-Type");
                if (contentType == null) contentType = "audio/mp4";
                respHeader.append("Content-Type: ").append(contentType).append("\r\n");

                String contentLength = upstream.getHeaderField("Content-Length");
                if (contentLength != null) {
                    respHeader.append("Content-Length: ").append(contentLength).append("\r\n");
                }

                String contentRange = upstream.getHeaderField("Content-Range");
                if (contentRange != null) {
                    respHeader.append("Content-Range: ").append(contentRange).append("\r\n");
                }

                respHeader.append("Accept-Ranges: bytes\r\n");
                respHeader.append("Connection: close\r\n");
                respHeader.append("\r\n");

                clientOut.write(respHeader.toString().getBytes("ISO-8859-1"));
                clientOut.flush();

                // Stream audio body
                if (!"HEAD".equalsIgnoreCase(method)) {
                    InputStream upStreamIn = statusCode >= 400 ? upstream.getErrorStream() : upstream.getInputStream();
                    if (upStreamIn != null) {
                        byte[] buf = new byte[8192];
                        int read;
                        while ((read = upStreamIn.read(buf)) != -1) {
                            clientOut.write(buf, 0, read);
                        }
                        clientOut.flush();
                        upStreamIn.close();
                    }
                }
            } catch (IOException ignored) {
                // Client closed or playback stopped
            } finally {
                if (upstream != null) upstream.disconnect();
                closeQuietly(clientIn);
                closeQuietly(clientOut);
                closeQuietly(client);
            }
        }

        private void send404(OutputStream out) throws IOException {
            byte[] body = "Not Found".getBytes("UTF-8");
            String header = "HTTP/1.1 404 Not Found\r\n" +
                    "Content-Type: text/plain\r\n" +
                    "Content-Length: " + body.length + "\r\n" +
                    "Connection: close\r\n\r\n";
            out.write(header.getBytes("ISO-8859-1"));
            out.write(body);
            out.flush();
        }
    }

    private static void closeQuietly(Closeable c) {
        if (c != null) {
            try { c.close(); } catch (IOException ignored) { }
        }
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try { s.close(); } catch (IOException ignored) { }
        }
    }
}
