"""VerifiedTls 的真实 JVM TLS 回归；仅环回 negative-control 夹具。

不使用 ADB、业务 HTTP/ASR/LLM 或凭据。openssl 自签名证书仅为不可信
negative-control，绝不作为生产信任根。编译/证书/DEX 产物仅写 scratch。
JDK 上通过不代表 Android 4.4 的实际网络/密码套件/SNI 验收通过。
运行: PYTHONDONTWRITEBYTECODE=1 /opt/xiaobai-venv/bin/python -m unittest discover
      -s /root/work/xiaobai-ai/tests -p test_verified_tls.py -v
"""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'player/src/com/xiaobai/player/VerifiedTls.java'
WEBSOCKET_JAR = ROOT / 'player/libs/nv-websocket-client.jar'
SCRATCH = Path(os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))

HARNESS = r'''package com.xiaobai.player;
import java.net.*;
import java.io.*;
import java.util.concurrent.*;
import java.security.*;
import java.security.cert.*;
import javax.net.ssl.*;

public final class VerifiedTlsHarness {
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    private static final class RejectServer implements Callable<Boolean> {
        private final SSLServerSocket server;
        RejectServer(SSLServerSocket server) { this.server = server; }
        public Boolean call() throws Exception {
            try (SSLSocket peer = (SSLSocket) server.accept()) {
                peer.setSoTimeout(5000);
                peer.startHandshake();
                return Boolean.FALSE;
            } catch (SSLException expected) {
                return Boolean.TRUE;
            } catch (SocketException expectedPeerClose) {
                // TLS1.2 客户端拒绝证书后关闭可能使服务端看到 broken pipe；
                // 负控成败仍由客户端 CertificateException 精确断言，不以 IO 异常代替。
                return Boolean.TRUE;
            }
        }
    }
    private static void rejectSelfSigned(String path, String protocol) throws Exception {
        KeyStore fixture = KeyStore.getInstance("PKCS12");
        char[] password = "negative-control-fixture-only".toCharArray();
        try (InputStream input = new FileInputStream(path)) { fixture.load(input, password); }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(fixture, password);
        SSLContext localServer = SSLContext.getInstance("TLS");
        localServer.init(kmf.getKeyManagers(), null, null);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (SSLServerSocket server = (SSLServerSocket) localServer.getServerSocketFactory()
                .createServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(5000);
            server.setEnabledProtocols(new String[]{protocol});
            Future<Boolean> result = executor.submit(new RejectServer(server));
            boolean refused = false;
            try (SSLSocket client = (SSLSocket) VerifiedTls.socketFactory()
                    .createSocket("127.0.0.1", server.getLocalPort())) {
                client.setSoTimeout(5000);
                try { client.startHandshake(); }
                catch (SSLHandshakeException expected) {
                    Throwable cause = expected;
                    while (cause != null && !(cause instanceof CertificateException)) cause = cause.getCause();
                    require(cause != null, "应因证书信任失败拒绝，而非网络/协议错误");
                    refused = true;
                }
            }
            require(refused, "不可信自签名 negative-control 握手被错误接受");
            require(result.get(6, TimeUnit.SECONDS).booleanValue(), "服务端未收到客户端 TLS 拒绝");
        } finally { executor.shutdownNow(); }
        System.out.println("PASS|reject-self-signed|" + protocol + "|真实 TLS 握手因证书信任失败被拒绝");
    }
    private static final class ObservedTrust implements X509TrustManager {
        final X509TrustManager actual;
        int servers;
        ObservedTrust(X509TrustManager actual) { this.actual = actual; }
        public X509Certificate[] getAcceptedIssuers() { return actual.getAcceptedIssuers(); }
        public void checkClientTrusted(X509Certificate[] chain, String auth) throws CertificateException {
            actual.checkClientTrusted(chain, auth);
        }
        public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException {
            servers++;
            actual.checkServerTrusted(chain, auth);
        }
    }
    private static X509Certificate fixtureCertificate(String path) throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream input = new FileInputStream(path)) {
            store.load(input, "negative-control-fixture-only".toCharArray());
        }
        return (X509Certificate) store.getCertificate(store.aliases().nextElement());
    }
    private static String sha256(X509Certificate cert) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(cert.getEncoded());
        StringBuilder value = new StringBuilder();
        for (byte b : digest) value.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return value.toString();
    }
    private static void rootsAndFallback(String path) throws Exception {
        X509TrustManager added = VerifiedTls.additionalTrustManager();
        java.util.Set<String> expected = new java.util.HashSet<String>(java.util.Arrays.asList(
            "96bcec06264976f37460779acf28c5a7cfe8a3c0aae11a8ffcee05c0bddf08c6",
            "69729b8e15a86efc177a57afb7171dfc64add28c2fca8cf1507e34453ccb1470",
            "cbb522d7b7f127ad6a0113865bdf1cd4102e7d0759af635a7cf4720dc963c53b"));
        X509Certificate[] roots = added.getAcceptedIssuers();
        require(roots.length == expected.size(), "新增信任库只能包含已核对的三个公开根");
        X509Certificate negative = fixtureCertificate(path);
        KeyStore unrelatedStore = KeyStore.getInstance(KeyStore.getDefaultType());
        unrelatedStore.load(null, null);
        unrelatedStore.setCertificateEntry("LOCAL-TEST-FIXTURE-ONLY", negative);
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(unrelatedStore);
        X509TrustManager unrelated = null;
        for (TrustManager manager : tmf.getTrustManagers()) {
            if (manager instanceof X509TrustManager) unrelated = (X509TrustManager) manager;
        }
        require(unrelated != null, "缺少真实 X509TrustManager");
        for (X509Certificate root : roots) {
            require(expected.remove(sha256(root)), "根证书指纹与公开 HTTPS 获取证据不一致");
            root.checkValidity();
            root.verify(root.getPublicKey());
            require(root.getSubjectX500Principal().equals(root.getIssuerX500Principal()), "必须为自签公开根");
            require(root.getBasicConstraints() >= 0, "必须为 CA 根证书");
            require(root.getKeyUsage() != null && root.getKeyUsage()[5], "必须有 keyCertSign");
            ObservedTrust first = new ObservedTrust(unrelated);
            ObservedTrust fallback = new ObservedTrust(added);
            X509TrustManager composite = new VerifiedTls.SystemThenAddedTrustManager(first, fallback);
            composite.checkServerTrusted(new X509Certificate[]{root}, root.getPublicKey().getAlgorithm());
            require(first.servers == 1 && fallback.servers == 1, "必须先真实系统信任校验再新增根回退");
            System.out.println("ROOT|" + root.getSubjectX500Principal() + "|" + sha256(root));
        }
        require(expected.isEmpty(), "缺少要求的公开根");
        boolean rejected = false;
        try { added.checkServerTrusted(new X509Certificate[]{negative}, "RSA"); }
        catch (CertificateException expectedFailure) { rejected = true; }
        require(rejected, "新增根回退不能接受不可信自签名 negative-control");
        ObservedTrust first = new ObservedTrust(unrelated);
        ObservedTrust fallback = new ObservedTrust(added);
        new VerifiedTls.SystemThenAddedTrustManager(first, fallback)
            .checkServerTrusted(new X509Certificate[]{negative}, "RSA");
        require(first.servers == 1 && fallback.servers == 0, "系统信任成功后不应回退");
        System.out.println("PASS|public-roots|三个真实公开根及真实先系统后回退路径");
    }
    private static void assertModern(SSLSocket socket) throws Exception {
        java.util.List<String> enabled = java.util.Arrays.asList(socket.getEnabledProtocols());
        java.util.List<String> supported = java.util.Arrays.asList(socket.getSupportedProtocols());
        require(enabled.contains("TLSv1.2"), "支持者必须启用 TLSv1.2");
        if (supported.contains("TLSv1.3")) require(enabled.contains("TLSv1.3"), "不能丢失可用 TLSv1.3");
        require(!enabled.contains("TLSv1") && !enabled.contains("TLSv1.1") && !enabled.contains("SSLv3"),
                "安全工厂不能降级到旧 TLS/SSL");
    }
    private static final class PlainAcceptor implements Runnable {
        private final ServerSocket server;
        PlainAcceptor(ServerSocket server) { this.server = server; }
        public void run() {
            try {
                for (int i = 0; i < 5; i++) {
                    try (Socket peer = server.accept()) { peer.setSoTimeout(1000); }
                }
            } catch (IOException e) { throw new RuntimeException(e); }
        }
    }
    private static void protocols() throws Exception {
        SSLSocketFactory factory = VerifiedTls.socketFactory();
        require(factory == VerifiedTls.socketFactory(), "初始化应缓存同一工厂，避免重复解析根证书");
        try (SSLSocket socket = (SSLSocket) SSLContext.getDefault().getSocketFactory().createSocket()) {
            socket.setEnabledProtocols(new String[]{"TLSv1"}); // 真实 JDK socket 模拟 API19 的旧默认启用集。
            VerifiedTls.enableModernTls(socket);
            assertModern(socket);
        }
        require(java.util.Arrays.equals(VerifiedTls.modernProtocols(new String[]{"TLSv1", "TLSv1.2"}),
                new String[]{"TLSv1.2"}), "只能选择 provider 实际支持的协议");
        require(java.util.Arrays.equals(VerifiedTls.modernProtocols(new String[]{"TLSv1.3", "TLSv1.2"}),
                new String[]{"TLSv1.3", "TLSv1.2"}), "应保留 TLSv1.3");
        require(java.util.Arrays.equals(VerifiedTls.modernProtocols(new String[]{"TLSv1.3"}),
                new String[]{"TLSv1.3"}), "无 TLSv1.2 支持时不能虚构支持");
        boolean refused = false;
        try { VerifiedTls.modernProtocols(new String[]{"SSLv3", "TLSv1", "TLSv1.1"}); }
        catch (IOException expected) { refused = true; }
        require(refused, "不支持 TLS1.2+ 的 provider 必须 fail closed");
        Socket plain = new Socket();
        refused = false;
        try { VerifiedTls.enableModernTls(plain); }
        catch (IOException expected) { refused = true; }
        require(refused && plain.isClosed(), "不能返回未加密 socket");
        try (SSLSocket socket = (SSLSocket) factory.createSocket()) { assertModern(socket); }
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (ServerSocket listener = new ServerSocket(0, 8, loopback)) {
            listener.setSoTimeout(5000);
            executor.submit(new PlainAcceptor(listener)); // 仅检验五个连接重载，不做伪造 TLS/HTTP 回复。
            int port = listener.getLocalPort();
            try (SSLSocket socket = (SSLSocket) factory.createSocket("127.0.0.1", port)) { assertModern(socket); }
            try (SSLSocket socket = (SSLSocket) factory.createSocket("127.0.0.1", port, loopback, 0)) { assertModern(socket); }
            try (SSLSocket socket = (SSLSocket) factory.createSocket(loopback, port)) { assertModern(socket); }
            try (SSLSocket socket = (SSLSocket) factory.createSocket(loopback, port, loopback, 0)) { assertModern(socket); }
            try (Socket transport = new Socket(loopback, port);
                 SSLSocket socket = (SSLSocket) factory.createSocket(transport, "localhost", port, true)) {
                assertModern(socket);
            }
        } finally { executor.shutdownNow(); }
        require(factory.getDefaultCipherSuites().length > 0 && factory.getSupportedCipherSuites().length > 0,
                "应委托 provider 密码套件，不自创不安全套件");
        System.out.println("PASS|protocols|真实 socket 从旧默认启用 TLS1.2+、保留 TLS1.3、全部六个重载");
    }
    private static void validationBoundaries(String path) throws Exception {
        X509TrustManager added = VerifiedTls.additionalTrustManager();
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init((KeyStore) null);
        X509TrustManager system = null;
        for (TrustManager manager : tmf.getTrustManagers()) {
            if (manager instanceof X509TrustManager) system = (X509TrustManager) manager;
        }
        require(system != null, "真实系统 X509TrustManager 不存在");
        X509TrustManager composite = new VerifiedTls.SystemThenAddedTrustManager(system, added);
        X509Certificate negative = fixtureCertificate(path);
        X509Certificate root = added.getAcceptedIssuers()[0];
        X509Certificate[][] chains = new X509Certificate[][]{
            null, new X509Certificate[0], new X509Certificate[]{null},
            new X509Certificate[]{negative}, new X509Certificate[]{negative, root}};
        for (X509Certificate[] chain : chains) {
            boolean rejected = false;
            try { composite.checkServerTrusted(chain, "RSA"); }
            catch (CertificateException expected) { rejected = true; }
            require(rejected, "必须拒绝空/不可信链，附加可信根不能伪造签名链");
            rejected = false;
            try { composite.checkClientTrusted(chain, "RSA"); }
            catch (CertificateException expected) { rejected = true; }
            require(rejected, "客户端验证不能为空实现");
        }
        for (String auth : new String[]{null, ""}) {
            boolean rejected = false;
            try { composite.checkServerTrusted(new X509Certificate[]{root}, auth); }
            catch (CertificateException expected) { rejected = true; }
            require(rejected, "必须拒绝无效 authType");
        }
        X509Certificate[] first = composite.getAcceptedIssuers();
        require(first.length >= added.getAcceptedIssuers().length, "应包含系统及新增根");
        X509Certificate saved = first[0];
        first[0] = null;
        require(saved != null && composite.getAcceptedIssuers()[0] != null, "返回数组不能修改内部信任根");
        System.out.println("PASS|validation-boundaries|空链、自签伪链、客户端及 authType 拒绝");
    }
    private static void hostnameDefaults(String path) throws Exception {
        HostnameVerifier originalVerifier = HttpsURLConnection.getDefaultHostnameVerifier();
        SSLSocketFactory originalFactory = HttpsURLConnection.getDefaultSSLSocketFactory();
        SSLContext originalContext = SSLContext.getDefault();
        SSLSocketFactory factory = VerifiedTls.socketFactory();
        require(originalVerifier == HttpsURLConnection.getDefaultHostnameVerifier(), "不能修改全局 hostname verifier");
        require(originalFactory == HttpsURLConnection.getDefaultSSLSocketFactory(), "不能修改全局 TLS 工厂");
        require(originalContext == SSLContext.getDefault(), "不能修改全局 SSLContext");
        com.neovisionaries.ws.client.WebSocketFactory websocket = new com.neovisionaries.ws.client.WebSocketFactory();
        require(websocket.getVerifyHostname(), "现有真实 nv-websocket jar 默认必须校验 hostname");
        websocket.setSSLSocketFactory(factory);
        require(websocket.getSSLSocketFactory() == factory && websocket.getVerifyHostname(), "工厂集成不得关闭 hostname");
        KeyStore fixture = KeyStore.getInstance("PKCS12");
        char[] password = "negative-control-fixture-only".toCharArray();
        try (InputStream input = new FileInputStream(path)) { fixture.load(input, password); }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(fixture, password);
        SSLContext localServer = SSLContext.getInstance("TLS");
        localServer.init(kmf.getKeyManagers(), null, null);
        // negative-control 夹具中只对这一张证书显式建立真实信任，隔离检验 provider hostname 拒绝。
        KeyStore knownFixture = KeyStore.getInstance(KeyStore.getDefaultType());
        knownFixture.load(null, null);
        knownFixture.setCertificateEntry("LOCAL-NEGATIVE-CONTROL-ONLY", fixtureCertificate(path));
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(knownFixture);
        SSLContext localClient = SSLContext.getInstance("TLS");
        localClient.init(null, tmf.getTrustManagers(), null);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (SSLServerSocket server = (SSLServerSocket) localServer.getServerSocketFactory()
                .createServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(5000);
            Future<Boolean> result = executor.submit(new RejectServer(server));
            try (Socket transport = new Socket("127.0.0.1", server.getLocalPort());
                 SSLSocket socket = (SSLSocket) localClient.getSocketFactory()
                     .createSocket(transport, "wrong-host.negative-control.invalid", server.getLocalPort(), true)) {
                SSLParameters parameters = socket.getSSLParameters();
                parameters.setEndpointIdentificationAlgorithm("HTTPS");
                socket.setSSLParameters(parameters);
                VerifiedTls.enableModernTls(socket);
                require("HTTPS".equals(socket.getSSLParameters().getEndpointIdentificationAlgorithm()),
                        "协议包装不能清除 hostname 验证参数");
                socket.setSoTimeout(5000);
                boolean rejected = false;
                try { socket.startHandshake(); }
                catch (SSLHandshakeException expected) {
                    require(expected.getMessage().toLowerCase(java.util.Locale.ROOT).contains("subject alternative"),
                            "应明确由 hostname 不匹配拒绝");
                    rejected = true;
                }
                require(rejected, "provider 必须拒绝不匹配 hostname");
            }
            require(result.get(6, TimeUnit.SECONDS).booleanValue(), "服务端必须收到 hostname negative-control 拒绝");
        } finally { executor.shutdownNow(); }
        System.out.println("PASS|hostname-defaults|全局默认不变、真实 nv 工厂默认 true、provider hostname 负控拒绝");
    }
    public static void main(String[] args) throws Exception {
        if ("negative".equals(args[0])) rejectSelfSigned(args[1], args[2]);
        else if ("roots".equals(args[0])) rootsAndFallback(args[1]);
        else if ("protocols".equals(args[0])) protocols();
        else if ("boundaries".equals(args[0])) validationBoundaries(args[1]);
        else if ("hostname".equals(args[0])) hostnameDefaults(args[1]);
        else throw new IllegalArgumentException(args[0]);
    }
}
'''


def run(command, cwd=None, timeout=45):
    return subprocess.run([str(arg) for arg in command], cwd=cwd, timeout=timeout,
                          capture_output=True, text=True)


class VerifiedTlsTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        SCRATCH.mkdir(parents=True, exist_ok=True)
        cls.temp = tempfile.TemporaryDirectory(prefix='verified-tls-tests-', dir=SCRATCH)
        cls.work = Path(cls.temp.name)
        cls.classes = cls.work / 'classes'
        cls.classes.mkdir()
        cls.harness = cls.work / 'VerifiedTlsHarness.java'
        cls.harness.write_text(HARNESS)
        cert = cls.work / 'negative-control.pem'
        key = cls.work / 'negative-control.key'
        cls.p12 = cls.work / 'negative-control.p12'
        commands = [
            ['openssl', 'req', '-x509', '-newkey', 'rsa:2048', '-sha256', '-nodes',
             '-keyout', key, '-out', cert, '-days', '1', '-subj',
             '/CN=negative-control.invalid/O=LOCAL TEST FIXTURE ONLY', '-addext',
             'subjectAltName=DNS:localhost,IP:127.0.0.1', '-addext',
             'basicConstraints=critical,CA:FALSE', '-addext', 'extendedKeyUsage=serverAuth'],
            ['openssl', 'pkcs12', '-export', '-inkey', key, '-in', cert,
             '-out', cls.p12, '-passout', 'pass:negative-control-fixture-only'],
        ]
        for command in commands:
            result = run(command)
            if result.returncode:
                raise RuntimeError(result.stdout + result.stderr)
        cls.compiled = None

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def compile_module(self):
        self.assertTrue(SOURCE.exists(), '尚未创建安全 TLS 模块；negative-control 回归必须先为 RED')
        if self.compiled is None:
            type(self).compiled = run(['javac', '--release', '8', '-Xlint:all,-options', '-cp', WEBSOCKET_JAR, '-d',
                                       self.classes, SOURCE, self.harness])
        self.assertEqual(self.compiled.returncode, 0, self.compiled.stdout + self.compiled.stderr)
        return self.classes

    def harness_case(self, *args):
        classes = self.compile_module()
        classpath = os.pathsep.join((str(classes), str(WEBSOCKET_JAR)))
        result = run(['java', '-cp', classpath, 'com.xiaobai.player.VerifiedTlsHarness', *args])
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('PASS|', result.stdout)
        return result.stdout

    def test_untrusted_self_signed_certificate_is_rejected_by_real_tls(self):
        for protocol in ('TLSv1.2', 'TLSv1.3'):
            with self.subTest(protocol=protocol):
                self.assertIn('reject-self-signed|' + protocol,
                              self.harness_case('negative', self.p12, protocol))

    def test_invalid_chains_and_untrusted_client_certificates_are_rejected(self):
        self.assertIn('validation-boundaries', self.harness_case('boundaries', self.p12))

    def test_hostname_provider_defaults_remain_enabled_and_mismatch_is_rejected(self):
        self.assertIn('hostname-defaults', self.harness_case('hostname', self.p12))

    def test_public_roots_and_real_system_then_fallback_validation(self):
        text = SOURCE.read_text()
        self.assertIn('additionalTrustManager(', text, '尚未实现公开根 X509TrustManager 回退路径')
        self.assertIn('SystemThenAddedTrustManager', text, '尚未实现先系统校验再回退')
        output = self.harness_case('roots', self.p12)
        self.assertEqual(sum(line.startswith('ROOT|') for line in output.splitlines()), 3)

    def test_protocol_wrapper_enables_only_supported_tls12_plus_on_every_overload(self):
        self.assertIn('enableModernTls(', SOURCE.read_text(), '尚未实现 API19 TLS1.2 协议包装')
        self.assertIn('protocols', self.harness_case('protocols'))

    def test_android19_bootclasspath_and_named_static_classes_compile_to_dex(self):
        self.assertTrue(SOURCE.exists())
        sdk = Path('/opt/android-sdk')
        android = sdk / 'platforms/android-19/android.jar'
        self.assertTrue(android.exists(), '需要真实 SDK19，不用 JDK boot API 冒充 API19')
        android_classes = self.work / 'android19-classes'
        dex = self.work / 'android19-dex'
        android_classes.mkdir()
        dex.mkdir()
        compiled = run(['javac', '-source', '8', '-target', '8', '-Xlint:-options',
                        '-bootclasspath', android, '-d', android_classes, SOURCE])
        self.assertEqual(compiled.returncode, 0, compiled.stdout + compiled.stderr)
        class_files = sorted(android_classes.rglob('*.class'))
        self.assertTrue(class_files)
        self.assertFalse(any('$1' in path.name for path in class_files), '禁止匿名捕获类，避免 legacy D8 问题')
        d8 = sdk / 'build-tools/34.0.0/d8'
        result = run([d8, '--min-api', '19', '--lib', android, '--output', dex, *class_files], timeout=90)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertTrue((dex / 'classes.dex').is_file())
        self.assertGreater((dex / 'classes.dex').stat().st_size, 0)


if __name__ == '__main__':
    unittest.main(verbosity=2)
