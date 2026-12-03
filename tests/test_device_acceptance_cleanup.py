"""Execute the real instrumentation class with host Android fixtures."""
from pathlib import Path
import subprocess
import tempfile
import unittest
from acceptance_host_fixtures import STUBS as BOUNDARIES

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'device/tests/src/com/xiaobai/core/DeviceAcceptance.java'
STUBS = dict(BOUNDARIES)
STUBS['com/xiaobai/core/CleanupHarness.java'] = '''package com.xiaobai.core;
import android.app.Instrumentation; import android.content.Context; import android.os.Bundle;
public class CleanupHarness {
 static void check(boolean b,String s){if(!b)throw new AssertionError(s);}
 public static void main(String[] argv){
  boolean initial=Boolean.parseBoolean(argv[0]), fail=Boolean.parseBoolean(argv[1]);
  Context c=new Context();c.service.enabled=initial;Instrumentation.context=c;
  try {
   Bundle args=new Bundle();args.putString("command","test");args.putString("wait_ms","1000");
   args.putString("expect",fail?"absent":"played:test");
   boolean expected=initial;
   if(argv.length>2){args.putString("listen",argv[2]);expected=Boolean.parseBoolean(argv[2]);}
   DeviceAcceptance test=new DeviceAcceptance();test.onCreate(args);test.onStart();
   check(c.service.enabled==expected,"listening must restore on success and failure");
   check(!c.service.playing && c.service.stops>0,"cleanup must stop active playback");
   check(c.service.observer==null && c.unbound,"observer and binding released");
   check((Instrumentation.resultCode!=0)==fail,"failure must remain failure");
   check(fail?!Instrumentation.result.containsKey("execution"):"finished".equals(Instrumentation.result.getString("execution")),"finished only on success");
   System.out.println("PASS cleanup");
  } finally {c.service.shutdown();}
 }
}'''

class DeviceAcceptanceCleanupTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory(prefix='xb-acceptance-cleanup-')
        cls.addClassCleanup(cls.tmp.cleanup)
        cls.folder = Path(cls.tmp.name)
        files = [SOURCE, ROOT / 'offline-core/src/com/xiaobai/core/PcmVad.java',
                 ROOT / 'offline-core/src/com/xiaobai/core/MicCapture.java',
                 ROOT / 'offline-core/src/com/xiaobai/core/MicFrameStats.java']
        for name, body in STUBS.items():
            file = cls.folder / name
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_text(body)
            files.append(file)
        result = subprocess.run(['javac','-encoding','UTF-8','-d',str(cls.folder), *map(str,files)], capture_output=True,text=True,timeout=40)
        if result.returncode:
            raise AssertionError(result.stdout+result.stderr)

    def run_case(self, initial, failure, override=None):
        args = [str(initial).lower(), str(failure).lower()]
        if override is not None:
            args.append(str(override).lower())
        result = subprocess.run(['java','-cp',str(self.folder),'com.xiaobai.core.CleanupHarness',*args],capture_output=True,text=True,timeout=10)
        self.assertEqual(result.returncode,0,result.stdout+result.stderr)

    def test_success_preserves_enabled(self): self.run_case(True,False)
    def test_success_preserves_disabled(self): self.run_case(False,False)
    def test_failure_stops_media_and_preserves_enabled(self): self.run_case(True,True)
    def test_failure_stops_media_and_preserves_disabled(self): self.run_case(False,True)
    def test_success_explicit_enable(self): self.run_case(False,False,True)
    def test_success_explicit_disable(self): self.run_case(True,False,False)
    def test_failure_explicit_enable(self): self.run_case(False,True,True)
    def test_failure_explicit_disable(self): self.run_case(True,True,False)

if __name__ == '__main__': unittest.main()
