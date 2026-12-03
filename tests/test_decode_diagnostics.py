"""Bounded numeric ASR diagnostics against real service code, host boundaries only."""
import subprocess
import unittest
import test_asr_capture as capture

CASES = ('buckets', 'rate-limit', 'saturation', 'concurrent', 'phases',
         'cancelled', 'skipped', 'error', 'null', 'cpu-failure', 'logs', 'destroyed')

LOG = r'''package android.util;
import java.util.*;
public final class Log {
 public static final List<String> lines=Collections.synchronizedList(new ArrayList<String>());
 public static Object first,second;
 public static int i(String tag,String text){
  if(text.startsWith("ASR_DIAG") && ((first!=null&&Thread.holdsLock(first)) || (second!=null&&Thread.holdsLock(second))))
   throw new AssertionError("diagnostic logging holds policy monitor");
  lines.add(text);return 0;
 }
 public static int e(String tag,String text){lines.add(text);return 0;}
 public static int e(String tag,String text,Throwable t){return e(tag,text);}
 public static int w(String tag,String text){return i(tag,text);}
 public static int d(String tag,String text){return i(tag,text);}
}'''


class DecodeDiagnosticsTests(capture.AsrCaptureTests):
    @classmethod
    def setUpClass(cls):
        original = capture.STUBS
        try:
            capture.STUBS = dict(original, **{'android/util/Log.java': LOG})
            super().setUpClass()
        finally:
            capture.STUBS = original
        result = subprocess.run(['javac', '-encoding', 'UTF-8', '-cp', cls.classpath,
                                 '-d', str(cls.work), str(capture.lifecycle.ROOT /
                                 'tests/java/asr-capture/AsrDiagnosticsHarness.java')],
                                capture_output=True, text=True, timeout=30)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def run_case(self, case):
        result = subprocess.run(['java', '-Djava.io.tmpdir=' + str(self.work), '-cp', self.classpath,
                                 'com.xiaobai.core.AsrDiagnosticsHarness', case],
                                capture_output=True, text=True, timeout=15)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('PASS ' + case, result.stdout)


for name in vars(capture.AsrCaptureTests):
    if name.startswith('test_'):
        setattr(DecodeDiagnosticsTests, name, None)
for case in CASES:
    def test(self, case=case):
        self.run_case(case)
    setattr(DecodeDiagnosticsTests, 'test_' + case.replace('-', '_'), test)

if __name__ == '__main__':
    unittest.main(verbosity=2)
