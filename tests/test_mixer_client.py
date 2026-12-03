"""Exercise the narrow hardware mixer HTTP client without root/device I/O."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SCRATCH = Path(os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))

class MixerClientRegression(unittest.TestCase):
    def test_hardware_requires_verified_readback(self):
        source = ROOT / 'player/src/com/xiaobai/player/HardwareMixer.java'
        self.assertTrue(source.exists(), 'Missing permission-safe hardware mixer client; Runtime.exec tinymix cannot open controlC0 as app UID')
        from test_player_regressions import STUBS
        with tempfile.TemporaryDirectory(prefix='xiaobai-mixer-jvm-', dir=SCRATCH) as td:
            work = Path(td)
            j = work / 'org/json/JSONObject.java'
            j.parent.mkdir(parents=True)
            j.write_text(STUBS['org/json/JSONObject.java'])
            h = work / 'MixerHarness.java'
            h.write_text('''import com.xiaobai.player.HardwareMixer;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
public class MixerHarness {
 public static void main(String[] args)throws Exception {
  final java.util.concurrent.atomic.AtomicInteger mode=new java.util.concurrent.atomic.AtomicInteger(0);
  HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
  server.createContext("/",ex -> {
   String body=mode.get()==0?"{\\\"ok\\\":true,\\\"step\\\":10,\\\"master\\\":42,\\\"lineout\\\":20}":"{\\\"ok\\\":true,\\\"step\\\":10,\\\"master\\\":1,\\\"lineout\\\":20}";
   byte[] b=body.getBytes("UTF-8");ex.sendResponseHeaders(200,b.length);ex.getResponseBody().write(b);ex.close();
  });server.start();
  System.setProperty("http.proxyHost","127.0.0.1");System.setProperty("http.proxyPort",String.valueOf(server.getAddress().getPort()));System.setProperty("http.nonProxyHosts","");
  boolean good=HardwareMixer.apply(10);mode.set(1);boolean bad=HardwareMixer.apply(10);boolean bounds=HardwareMixer.apply(99);server.stop(0);
  if(!good || bad || bounds)throw new AssertionError("Mixer must require exact verified readback, reject mismatch and out-of-range");
  System.out.println("PASS: mixer confirms exact hardware readback and rejects mismatch");
 }
}''')
            c = subprocess.run(['javac', '-d', td, str(j), str(h), str(source)], capture_output=True, text=True)
            self.assertEqual(0, c.returncode, c.stderr)
            r = subprocess.run(['java', '-cp', td, 'MixerHarness'], capture_output=True, text=True, timeout=8)
            self.assertEqual(0, r.returncode, r.stdout+r.stderr)
            self.assertIn('exact hardware readback', r.stdout)

if __name__ == '__main__':
    unittest.main(verbosity=2)
