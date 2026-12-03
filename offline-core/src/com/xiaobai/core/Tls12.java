package com.xiaobai.core;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Enumeration;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;

/**
 * Android 4.4 的默认 TLS 栈只协商 TLSv1.0，且系统根证书库是 2013 年的快照。
 * 这里构建一个只作用于单次连接的工厂：协议锁定 TLSv1.2，信任锚 = 系统库 + 少量
 * 后加根（内容取自官方 HTTPS 下发的自签根，核对过 DER 指纹），不修改任何全局默认值。
 */
public final class Tls12 {
    private static volatile SSLSocketFactory cached;

    private Tls12() { }

    /** USERTrust RSA Certification Authority（Sectigo 交叉链根，2020 年后签发）。 */
    private static final String USER_TRUST_RSA =
        "-----BEGIN CERTIFICATE-----\n" +
        "MIIF3jCCA8agAwIBAgIQAf1tMPyjylGoG7xkDjUDLTANBgkqhkiG9w0BAQwFADCB\n" +
        "iDELMAkGA1UEBhMCVVMxEzARBgNVBAgTCk5ldyBKZXJzZXkxFDASBgNVBAcTC0pl\n" +
        "cnNleSBDaXR5MR4wHAYDVQQKExVUaGUgVVNFUlRSVVNUIE5ldHdvcmsxLjAsBgNV\n" +
        "BAMTJVVTRVJUcnVzdCBSU0EgQ2VydGlmaWNhdGlvbiBBdXRob3JpdHkwHhcNMTAw\n" +
        "MjAxMDAwMDAwWhcNMzgwMTE4MjM1OTU5WjCBiDELMAkGA1UEBhMCVVMxEzARBgNV\n" +
        "BAgTCk5ldyBKZXJzZXkxFDASBgNVBAcTC0plcnNleSBDaXR5MR4wHAYDVQQKExVU\n" +
        "aGUgVVNFUlRSVVNUIE5ldHdvcmsxLjAsBgNVBAMTJVVTRVJUcnVzdCBSU0EgQ2Vy\n" +
        "dGlmaWNhdGlvbiBBdXRob3JpdHkwggIiMA0GCSqGSIb3DQEBAQUAA4ICDwAwggIK\n" +
        "AoICAQCAEmUXNg7D2wiz0KxXDXbtzSfTTK1Qg2HiqiBNCS1kCdzOiZ/MPans9s/B\n" +
        "3PHTsdZ7NygRK0faOca8Ohm0X6a9fZ2jY0K2dvKpOyuR+OJv0OwWIJAJPuLodMkY\n" +
        "tJHUYmTbf6MG8YgYapAiPLz+E/CHFHv25B+O1ORRxhFnRghRy4YUVD+8M/5+bJz/\n" +
        "Fp0YvVGONaanZshyZ9shZrHUm3gDwFA66Mzw3LyeTP6vBZY1H1dat//O+T23LLb2\n" +
        "VN3I5xI6Ta5MirdcmrS3ID3KfyI0rn47aGYBROcBTkZTmzNg95S+UzeQc0PzMsNT\n" +
        "79uq/nROacdrjGCT3sTHDN/hMq7MkztReJVni+49Vv4M0GkPGw/zJSZrM233bkf6\n" +
        "c0Plfg6lZrEpfDKEY1WJxA3Bk1QwGROs0303p+tdOmw1XNtB1xLaqUkL39iAigmT\n" +
        "Yo61Zs8liM2EuLE/pDkP2QKe6xJMlXzzawWpXhaDzLhn4ugTncxbgtNMs+1b/97l\n" +
        "c6wjOy0AvzVVdAlJ2ElYGn+SNuZRkg7zJn0cTRe8yexDJtC/QV9AqURE9JnnV4ee\n" +
        "UB9XVKg+/XRjL7FQZQnmWEIuQxpMtPAlR1n6BB6T1CZGSlCBst6+eLf8ZxXhyVeE\n" +
        "Hg9j1uliutZfVS7qXMYoCAQlObgOK6nyTJccBz8NUvXt7y+CDwIDAQABo0IwQDAd\n" +
        "BgNVHQ4EFgQUU3m/WqorSs9UgOHYm8Cd8rIDZsswDgYDVR0PAQH/BAQDAgEGMA8G\n" +
        "A1UdEwEB/wQFMAMBAf8wDQYJKoZIhvcNAQEMBQADggIBAFzUfA3P9wF9QZllDHPF\n" +
        "Up/L+M+ZBn8b2kMVn54CVVeWFPFSPCeHlCjtHzoBN6J2/FNQwISbxmtOuowhT6KO\n" +
        "VWKR82kV2LyI48SqC/3vqOlLVSoGIG1VeCkZ7l8wXEskEVX/JJpuXior7gtNn3/3\n" +
        "ATiUFJVDBwn7YKnuHKsSjKCaXqeYalltiz8I+8jRRa8YFWSQEg9zKC7F4iRO/Fjs\n" +
        "8PRF/iKz6y+O0tlFYQXBl2+odnKPi4w2r78NBc5xjeambx9spnFixdjQg3IM8WcR\n" +
        "iQycE0xyNN+81XHfqnHd4blsjDwSXWXavVcStkNr/+XeTWYRUc+ZruwXtuhxkYze\n" +
        "Sf7dNXGiFSeUHM9h4ya7b6NnJSFd5t0dCy5oGzuCr+yDZ4XUmFF0sbmZgIn/f3gZ\n" +
        "XHlKYC6SQK5MNyosycdiyA5d9zZbyuAlJQG03RoHnHcAP9Dc1ew91Pq7P8yF1m9/\n" +
        "qS3fuQL39ZeatTXaw2ewh0qpKJ4jjv9cJ2vhsE/zB+4ALtRZh8tSQZXq9EfX7mRB\n" +
        "VXyNWQKV3WKdwrnuWih0hKWbt5DHDAff9Yk2dDLWKMGwsAvgnEzDHNb842m1R0aB\n" +
        "L6KCq9NjRHDEjf8tM7qtj3u1cIiuPhnPQCjY/MiQu12ZIvVS5ljFH4gxQ+6IHdfG\n" +
        "jjxDah2nGN59PRbxYvnKkKj9\n" +
        "-----END CERTIFICATE-----\n";

    public static SSLSocketFactory factory() throws IOException {
        SSLSocketFactory f = cached;
        if (f != null) return f;
        synchronized (Tls12.class) {
            if (cached != null) return cached;
            try {
                KeyStore merged = KeyStore.getInstance(KeyStore.getDefaultType());
                merged.load(null, null);
                KeyStore system = KeyStore.getInstance("AndroidCAStore");
                system.load(null, null);
                Enumeration<String> aliases = system.aliases();
                while (aliases.hasMoreElements()) {
                    String alias = aliases.nextElement();
                    merged.setCertificateEntry(alias, system.getCertificate(alias));
                }
                CertificateFactory cf = CertificateFactory.getInstance("X.509");
                X509Certificate extra = (X509Certificate) cf.generateCertificate(
                        new ByteArrayInputStream(USER_TRUST_RSA.getBytes("UTF-8")));
                merged.setCertificateEntry("usertrust_rsa", extra);
                TrustManagerFactory tmf = TrustManagerFactory.getInstance("X509");
                tmf.init(merged);
                SSLContext ctx = SSLContext.getInstance("TLSv1.2");
                ctx.init(null, tmf.getTrustManagers(), null);
                cached = new Forced12(ctx.getSocketFactory());
                return cached;
            } catch (Exception e) {
                throw new IOException("tls_setup", e);
            }
        }
    }

    /** 只在单个 socket 上把协议钉到 TLSv1.2，避免落到 1.0 被服务端拒绝。 */
    private static final class Forced12 extends SSLSocketFactory {
        private static final String[] PROTOCOLS = { "TLSv1.2" };
        private final SSLSocketFactory base;
        Forced12(SSLSocketFactory base) { this.base = base; }
        private static Socket fix(Socket s) {
            if (s instanceof SSLSocket) {
                try { ((SSLSocket) s).setEnabledProtocols(PROTOCOLS); } catch (Exception ignored) { }
            }
            return s;
        }
        @Override public String[] getDefaultCipherSuites() { return base.getDefaultCipherSuites(); }
        @Override public String[] getSupportedCipherSuites() { return base.getSupportedCipherSuites(); }
        @Override public Socket createSocket(String h, int p) throws IOException { return fix(base.createSocket(h, p)); }
        @Override public Socket createSocket(String h, int p, InetAddress l, int lp) throws IOException {
            return fix(base.createSocket(h, p, l, lp));
        }
        @Override public Socket createSocket(InetAddress h, int p) throws IOException { return fix(base.createSocket(h, p)); }
        @Override public Socket createSocket(InetAddress h, int p, InetAddress l, int lp) throws IOException {
            return fix(base.createSocket(h, p, l, lp));
        }
        @Override public Socket createSocket(Socket s, String h, int p, boolean auto) throws IOException {
            return fix(base.createSocket(s, h, p, auto));
        }
    }
}
