package com.xiaobai.player;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.LinkedHashSet;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * Android API19 可用的实例级 TLS 信任工厂，不修改任何全局 TLS/hostname 默认值。
 * HTTPS 调用 setSSLSocketFactory(socketFactory())；WebSocket 使用同名工厂 setter，
 * 保留其 hostname 校验默认 true。初始化失败必须终止请求，不能退回 trust-all。
 * 新增根仅来自 CA 官方 HTTPS，均核对 DER 指纹、CA 属性及自签名；没有私钥。
 */
public final class VerifiedTls {
    private static SSLSocketFactory cachedFactory;
    private VerifiedTls() { }

    private static final String[] ROOT_SHA256 = {
        "96bcec06264976f37460779acf28c5a7cfe8a3c0aae11a8ffcee05c0bddf08c6",
        "69729b8e15a86efc177a57afb7171dfc64add28c2fca8cf1507e34453ccb1470",
        "cbb522d7b7f127ad6a0113865bdf1cd4102e7d0759af635a7cf4720dc963c53b"
    };

    private static final String[] ROOT_PEM = {
        // ISRG Root X1: https://letsencrypt.org/certs/isrgrootx1.pem
        "-----BEGIN CERTIFICATE-----\n" +
        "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\n" +
        "-----END CERTIFICATE-----\n",
        // ISRG Root X2: https://letsencrypt.org/certs/isrg-root-x2.pem
        "-----BEGIN CERTIFICATE-----\n" +
        "MIICGzCCAaGgAwIBAgIQQdKd0XLq7qeAwSxs6S+HUjAKBggqhkjOPQQDAzBPMQsw\n" +
        "CQYDVQQGEwJVUzEpMCcGA1UEChMgSW50ZXJuZXQgU2VjdXJpdHkgUmVzZWFyY2gg\n" +
        "R3JvdXAxFTATBgNVBAMTDElTUkcgUm9vdCBYMjAeFw0yMDA5MDQwMDAwMDBaFw00\n" +
        "MDA5MTcxNjAwMDBaME8xCzAJBgNVBAYTAlVTMSkwJwYDVQQKEyBJbnRlcm5ldCBT\n" +
        "ZWN1cml0eSBSZXNlYXJjaCBHcm91cDEVMBMGA1UEAxMMSVNSRyBSb290IFgyMHYw\n" +
        "EAYHKoZIzj0CAQYFK4EEACIDYgAEzZvVn4CDCuwJSvMWSj5cz3es3mcFDR0HttwW\n" +
        "+1qLFNvicWDEukWVEYmO6gbf9yoWHKS5xcUy4APgHoIYOIvXRdgKam7mAHf7AlF9\n" +
        "ItgKbppbd9/w+kHsOdx1ymgHDB/qo0IwQDAOBgNVHQ8BAf8EBAMCAQYwDwYDVR0T\n" +
        "AQH/BAUwAwEB/zAdBgNVHQ4EFgQUfEKWrt5LSDv6kviejM9ti6lyN5UwCgYIKoZI\n" +
        "zj0EAwMDaAAwZQIwe3lORlCEwkSHRhtFcP9Ymd70/aTSVaYgLXTWNLxBo1BfASdW\n" +
        "tL4ndQavEi51mI38AjEAi/V3bNTIZargCyzuFJ0nN6T5U6VR5CmD1/iQMVtCnwr1\n" +
        "/q4AaOeMSQ+2b1tbFfLn\n" +
        "-----END CERTIFICATE-----\n",
        // GlobalSign R3: https://secure.globalsign.net/cacert/Root-R3.crt (DER)
        "-----BEGIN CERTIFICATE-----\n" +
        "MIIDXzCCAkegAwIBAgILBAAAAAABIVhTCKIwDQYJKoZIhvcNAQELBQAwTDEgMB4G\n" +
        "A1UECxMXR2xvYmFsU2lnbiBSb290IENBIC0gUjMxEzARBgNVBAoTCkdsb2JhbFNp\n" +
        "Z24xEzARBgNVBAMTCkdsb2JhbFNpZ24wHhcNMDkwMzE4MTAwMDAwWhcNMjkwMzE4\n" +
        "MTAwMDAwWjBMMSAwHgYDVQQLExdHbG9iYWxTaWduIFJvb3QgQ0EgLSBSMzETMBEG\n" +
        "A1UEChMKR2xvYmFsU2lnbjETMBEGA1UEAxMKR2xvYmFsU2lnbjCCASIwDQYJKoZI\n" +
        "hvcNAQEBBQADggEPADCCAQoCggEBAMwldpB5BngiFvXAg7aEyiie/QV2EcWtiHL8\n" +
        "RgJDx7KKnQRfJMsuS+FggkbhUqsMgUdwbN1k0ev1LKMPgj0MK66X17YUhhB5uzsT\n" +
        "gHeMCOFJ0mpiLx9e+pZo34knlTifBtc+ycsmWQ1z3rDI6SYOgxXG71uL0gRgykmm\n" +
        "KPZpO/bLyCiR5Z2KYVc3rHQU3HTgOu5yLy6c+9C7v/U9AOEGM+iCK65TpjoWc4zd\n" +
        "QQ4gOsC0p6Hpsk+QLjJg6VfLuQSSaGjlOCZgdbKfd/+RFO+uIEn8rUAVSNECMWEZ\n" +
        "XriX7613t2Saer9fwRPvm2L7DWzgVGkWqQPabumDk3F2xmmFghcCAwEAAaNCMEAw\n" +
        "DgYDVR0PAQH/BAQDAgEGMA8GA1UdEwEB/wQFMAMBAf8wHQYDVR0OBBYEFI/wS3+o\n" +
        "LkUkrk1Q+mOai97i3Ru8MA0GCSqGSIb3DQEBCwUAA4IBAQBLQNvAUKr+yAzv95ZU\n" +
        "RUm7lgAJQayzE4aGKAczymvmdLm6AC2upArT9fHxD4q/c2dKg8dEe3jgr25sbwMp\n" +
        "jjM5RcOO5LlXbKr8EpbsU8Yt5CRsuZRj+9xTaGdWPoO4zzUhw8lo/s7awlOqzJCK\n" +
        "6fBdRoyV3XpYKBovHd7NADdBj+1EbddTKJd+82cEHhXXipa0095MJ6RMG3NzdvQX\n" +
        "mcIfeg7jLQitChws/zyrVQ4PkX4268NXSb7hLi18YIvDQVETI53O9zJrlAGomecs\n" +
        "Mx86OyXShkDOOyyGeMlhLxS67ttVb9+E7gUJTb0o2HLO02JQZR7rkpeDMdmztcpH\n" +
        "WD9f\n" +
        "-----END CERTIFICATE-----\n"
    };

    public static synchronized SSLSocketFactory socketFactory() throws GeneralSecurityException {
        if (cachedFactory == null) {
            X509TrustManager system = trustManager(null);
            X509TrustManager added = additionalTrustManager();
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[]{new SystemThenAddedTrustManager(system, added)}, null);
            cachedFactory = new ModernSocketFactory(context.getSocketFactory());
        }
        return cachedFactory;
    }

    private static X509TrustManager trustManager(KeyStore store) throws GeneralSecurityException {
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(store);
        for (TrustManager manager : factory.getTrustManagers()) {
            if (manager instanceof X509TrustManager) return (X509TrustManager) manager;
        }
        throw new GeneralSecurityException("Provider has no X509TrustManager");
    }

    static X509TrustManager additionalTrustManager() throws GeneralSecurityException {
        KeyStore roots = KeyStore.getInstance(KeyStore.getDefaultType());
        try { roots.load(null, null); }
        catch (IOException e) { throw new GeneralSecurityException("Cannot initialize public root store", e); }
        CertificateFactory certificates = CertificateFactory.getInstance("X.509");
        for (int i = 0; i < ROOT_PEM.length; i++) {
            byte[] bytes;
            try { bytes = ROOT_PEM[i].getBytes("US-ASCII"); }
            catch (java.io.UnsupportedEncodingException e) { throw new GeneralSecurityException(e); }
            X509Certificate root = (X509Certificate) certificates.generateCertificate(new ByteArrayInputStream(bytes));
            root.checkValidity();
            if (root.getBasicConstraints() < 0 || !root.getSubjectX500Principal().equals(root.getIssuerX500Principal())) {
                throw new CertificateException("Bundled certificate is not a self-issued CA root");
            }
            boolean[] usage = root.getKeyUsage();
            if (usage == null || usage.length <= 5 || !usage[5]) throw new CertificateException("Root lacks keyCertSign");
            root.verify(root.getPublicKey());
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(root.getEncoded());
            StringBuilder fingerprint = new StringBuilder();
            final char[] hex = "0123456789abcdef".toCharArray();
            for (byte b : digest) { fingerprint.append(hex[(b & 255) >>> 4]); fingerprint.append(hex[b & 15]); }
            if (!ROOT_SHA256[i].equals(fingerprint.toString())) throw new CertificateException("Bundled root fingerprint mismatch");
            roots.setCertificateEntry("verified-public-root-" + i, root);
        }
        return trustManager(roots);
    }

    static String[] modernProtocols(String[] supported) throws IOException {
        boolean tls12 = false;
        boolean tls13 = false;
        if (supported != null) {
            for (String protocol : supported) {
                if ("TLSv1.2".equals(protocol)) tls12 = true;
                if ("TLSv1.3".equals(protocol)) tls13 = true;
            }
        }
        if (tls13 && tls12) return new String[]{"TLSv1.3", "TLSv1.2"};
        if (tls13) return new String[]{"TLSv1.3"};
        if (tls12) return new String[]{"TLSv1.2"};
        throw new IOException("TLS provider does not support TLSv1.2 or newer");
    }

    static Socket enableModernTls(Socket socket) throws IOException {
        if (!(socket instanceof SSLSocket)) {
            closeQuietly(socket);
            throw new IOException("TLS factory returned a non-SSL socket");
        }
        SSLSocket ssl = (SSLSocket) socket;
        try { ssl.setEnabledProtocols(modernProtocols(ssl.getSupportedProtocols())); }
        catch (IOException e) { closeQuietly(socket); throw e; }
        catch (RuntimeException e) { closeQuietly(socket); throw new IOException("Cannot enable modern TLS", e); }
        // 不包裹 SSLSocket 自身，保留 provider 的 SNI、SSLParameters 和 hostname 语义。
        return ssl;
    }

    private static void closeQuietly(Socket socket) {
        if (socket != null) {
            try { socket.close(); }
            catch (IOException ignored) { /* 仅清理失败；绝不吞掉校验/握手异常。 */ }
        }
    }

    private static final class ModernSocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory delegate;
        ModernSocketFactory(SSLSocketFactory delegate) { this.delegate = delegate; }
        @Override public String[] getDefaultCipherSuites() { return delegate.getDefaultCipherSuites(); }
        @Override public String[] getSupportedCipherSuites() { return delegate.getSupportedCipherSuites(); }
        @Override public Socket createSocket() throws IOException {
            return enableModernTls(delegate.createSocket());
        }
        @Override public Socket createSocket(Socket socket, String host, int port, boolean autoClose) throws IOException {
            return enableModernTls(delegate.createSocket(socket, host, port, autoClose));
        }
        @Override public Socket createSocket(String host, int port) throws IOException {
            return enableModernTls(delegate.createSocket(host, port));
        }
        @Override public Socket createSocket(String host, int port, InetAddress local, int localPort) throws IOException {
            return enableModernTls(delegate.createSocket(host, port, local, localPort));
        }
        @Override public Socket createSocket(InetAddress host, int port) throws IOException {
            return enableModernTls(delegate.createSocket(host, port));
        }
        @Override public Socket createSocket(InetAddress host, int port, InetAddress local, int localPort) throws IOException {
            return enableModernTls(delegate.createSocket(host, port, local, localPort));
        }
    }

    static final class SystemThenAddedTrustManager implements X509TrustManager {
        private final X509TrustManager system;
        private final X509TrustManager added;
        SystemThenAddedTrustManager(X509TrustManager system, X509TrustManager added) {
            if (system == null || added == null) throw new IllegalArgumentException("Trust managers must not be null");
            this.system = system;
            this.added = added;
        }
        private static void requireChain(X509Certificate[] chain, String authType) throws CertificateException {
            if (chain == null || chain.length == 0 || authType == null || authType.length() == 0) {
                throw new CertificateException("Empty certificate chain or authType");
            }
            for (X509Certificate certificate : chain) {
                if (certificate == null) throw new CertificateException("Null certificate in chain");
            }
        }
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            requireChain(chain, authType);
            try { system.checkServerTrusted(chain, authType); return; }
            catch (CertificateException systemFailure) {
                try { added.checkServerTrusted(chain, authType); }
                catch (CertificateException addedFailure) {
                    throw new CertificateException("Neither system nor bundled public roots trust the server", addedFailure);
                }
            }
        }
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            requireChain(chain, authType);
            // 新增公开 Web PKI 根仅用于服务端验证，不扩展客户端身份信任。
            system.checkClientTrusted(chain, authType);
        }
        public X509Certificate[] getAcceptedIssuers() {
            LinkedHashSet<X509Certificate> issuers = new LinkedHashSet<X509Certificate>();
            for (X509Certificate issuer : system.getAcceptedIssuers()) issuers.add(issuer);
            for (X509Certificate issuer : added.getAcceptedIssuers()) issuers.add(issuer);
            return issuers.toArray(new X509Certificate[issuers.size()]);
        }
    }
}
