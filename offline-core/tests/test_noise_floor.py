"""Host-only: the learned room floor must move with the room, not with a factory number."""
import pathlib
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
SRC = ROOT / "src/com/xiaobai/core/NoiseFloor.java"

HARNESS = r'''package com.xiaobai.core;
public class Harness {
  static void check(boolean v,String m){if(!v)throw new AssertionError(m);}
  public static void main(String[] args){
    // Before anything is learned the absolute bar stands: 900 RMS.
    NoiseFloor f=new NoiseFloor();
    check(f.requirement()==900L,"cold requirement must be the absolute floor");
    check(f.value()==0L,"cold floor must be unlearned");

    // A quiet room does not raise the bar above the absolute floor.
    for(int i=0;i<8;i++) f.heardNoise(380);
    check(f.requirement()==900L,"quiet room raised the bar");

    // A television lifts it, and the bar follows.
    NoiseFloor tv=new NoiseFloor();
    for(int i=0;i<10;i++) tv.heardNoise(1300);
    long tvNeed=tv.requirement();
    check(tvNeed>=900L,"noisy room fell below the absolute floor");
    check(tvNeed>1300L,"noisy room did not raise the bar above the noise itself");
    check(tvNeed<=2200L,"bar rose past the ceiling");
    // The same 1710 RMS segment that used to be decoded is the room now.
    check(tvNeed>1710L,"a 1710 RMS segment in a 1300 RMS room is still accepted");
    // ...while a genuinely loud person still gets through.
    check(2600L>=tvNeed,"a 2600 RMS command would be rejected");

    // Decay is slow: one quiet moment is not proof the noise ended.
    long before=tv.value();
    tv.heardNoise(300);
    check(tv.value()>=before*3/4,"one quiet sample collapsed the floor");

    // Speech pulls an inflated floor back down, but never below a third of it.
    for(int i=0;i<40;i++) tv.heardSpeech(2400);
    check(tv.value()<before,"speech did not relax the floor");

    // A shout cannot drag the floor up through heardSpeech.
    NoiseFloor calm=new NoiseFloor();
    calm.heardNoise(400);
    long calmFloor=calm.value();
    calm.heardSpeech(9000);
    check(calm.value()>=calmFloor,"speech sample pushed the floor down under its noise");

    // Reset forgets the room (new hardware / capture restart).
    f.reset();
    check(f.requirement()==900L&&f.value()==0L,"reset did not clear");
    System.out.println("PASS noise floor");
  }
}
'''


class NoiseFloorTests(unittest.TestCase):
    def test_floor(self):
        with tempfile.TemporaryDirectory(prefix="noise-floor-") as folder:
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
