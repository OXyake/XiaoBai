"""Host-only: which captured segments may open a paid cloud window."""
import pathlib
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
SRC = ROOT / "src/com/xiaobai/core/SpeechGate.java"

HARNESS = r'''package com.xiaobai.core;
public class Harness {
  static void check(boolean v,String m){if(!v)throw new AssertionError(m);}
  static short[] tone(int rms,int millis,int hz){
    int n=16*millis; short[] s=new short[n];
    double a=Math.sqrt(2)*rms;
    for(int i=0;i<n;i++) s[i]=(short)Math.round(a*Math.sin(2*Math.PI*hz*i/16000.0));
    return s;
  }
  static short[] mixed(int quietRms,int loudRms,int loudMillis){
    int n=16*4000; short[] s=tone(quietRms,4000,200);
    short[] loud=tone(loudRms,loudMillis,180);
    for(int i=0;i<loud.length&&i<n;i++) s[i]=loud[i];
    return s;
  }
  public static void main(String[] args){
    check(SpeechGate.verdict(tone(2600,3000,180))==SpeechGate.SPEECH,"clear speech rejected");
    check(SpeechGate.verdict(tone(1100,4000,180))==SpeechGate.NOISE,"ambient noise would be decoded");
    check(SpeechGate.verdict(tone(0,4000,180))==SpeechGate.NOISE,"silence would be decoded");
    check(SpeechGate.verdict(tone(2600,800,180))==SpeechGate.SPEECH,"short real speech rejected");
    check(SpeechGate.verdict(mixed(900,5000,100))==SpeechGate.NOISE,"a single click would be decoded");
    check(SpeechGate.verdict(new short[512])==SpeechGate.UNKNOWN,"unjudgeable buffer classified");
    check(SpeechGate.verdict(null)==SpeechGate.UNKNOWN,"null segment classified");
    // CLOUD_MIN_SAMPLES is 12800 = 0.8 s: exactly 800 ms is the boundary and must
    // pass the gate, so the "too short" probe has to sit one millisecond below it.
    check(tone(2600,799,180).length<SpeechGate.CLOUD_MIN_SAMPLES,"cloud length gate wrong");
    check(tone(2600,800,180).length>=SpeechGate.CLOUD_MIN_SAMPLES,"0.8 s boundary must reach the cloud gate");
    System.out.println("PASS speech gate");
  }
}
'''


class SpeechGateTests(unittest.TestCase):
    def test_gate(self):
        with tempfile.TemporaryDirectory(prefix="speech-gate-") as folder:
            work = pathlib.Path(folder)
            main = work / "Harness.java"
            main.write_text(HARNESS, encoding="utf-8")
            build = subprocess.run(["javac", "-encoding", "UTF-8", "-d", str(work), str(SRC), str(main)],
                                   capture_output=True, text=True, timeout=60)
            self.assertEqual(build.returncode, 0, build.stderr)
            run = subprocess.run(["java", "-cp", str(work), "com.xiaobai.core.Harness"],
                                 capture_output=True, text=True, timeout=30)
            self.assertEqual(run.returncode, 0, run.stderr + run.stdout)
            self.assertIn("PASS", run.stdout)


if __name__ == "__main__":
    unittest.main(verbosity=2)
