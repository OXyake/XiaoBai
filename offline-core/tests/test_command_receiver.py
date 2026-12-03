"""Host regressions for the panel command receiver; no device access."""
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / 'offline-core/src/com/xiaobai/core/CommandReceiver.java'
PROTOCOL = ROOT / 'module-api/src/com/xiaobai/module/LocalProtocol.java'
HARNESS = Path(__file__).resolve().parent / 'CommandReceiverTest.java'

STUBS = {
    'android/content/BroadcastReceiver.java':
        'package android.content;public abstract class BroadcastReceiver {public abstract void onReceive(Context c,Intent i);}',
    'android/content/Intent.java': '''package android.content;
public class Intent {public String action;public java.util.HashMap<String,Object> extras=new java.util.HashMap<String,Object>();
public Intent(String a){action=a;}public Intent(android.content.Context c,Class<?> k){}
public String getAction(){return action;}
public Intent putExtra(String k,String v){extras.put(k,v);return this;}public Intent putExtra(String k,java.lang.Object v){extras.put(k,v);return this;}
public String getStringExtra(String k){Object v=extras.get(k);return v==null?null:(String)v;}
public Intent setAction(String a){action=a;return this;}}''',
    'android/content/Context.java': '''package android.content;
public class Context {public Intent started;
public Intent startService(Intent i){started=i;return i;}}''',
    'com/xiaobai/core/CoreService.java': 'package com.xiaobai.core; public class CoreService {}',
}


class CommandReceiverTests(unittest.TestCase):
    def test_gating_and_forwarding(self):
        with tempfile.TemporaryDirectory(prefix='command-receiver-') as temp:
            work = Path(temp)
            for name, body in STUBS.items():
                file = work / name
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_text(body, encoding='utf-8')
            result = subprocess.run(
                ['javac', '-encoding', 'UTF-8', '-d', str(work), str(SRC), str(PROTOCOL), str(HARNESS),
                 *[str(work / name) for name in STUBS]],
                capture_output=True, text=True, timeout=45)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            run = subprocess.run(['java', '-cp', str(work), 'com.xiaobai.core.CommandReceiverTest'],
                                 capture_output=True, text=True, timeout=30)
            self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
            self.assertIn('PASS', run.stdout)

    def test_source_hygiene(self):
        source = SRC.read_text(encoding='utf-8')
        protocol = PROTOCOL.read_text(encoding='utf-8')
        self.assertIn('LocalProtocol.CORE_COMMAND_ACTION', source)
        self.assertIn('com.xiaobai.core.COMMAND_V1', protocol)
        self.assertIn('512', source)
        # No raw operations, no vendor namespaces, no network classes.
        for forbidden in ('com.gowild', 'java.net', 'Runtime.getRuntime', 'ProcessBuilder', '/dev/tty'):
            self.assertNotIn(forbidden, source)


if __name__ == '__main__':
    unittest.main()
