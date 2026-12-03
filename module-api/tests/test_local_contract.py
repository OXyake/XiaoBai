"""Execute shared local-module contract logic without Android or hardware."""
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / 'module-api/src/com/xiaobai/module'


class LocalContractTests(unittest.TestCase):
    def test_session_ordering_and_shared_scene_lifecycle(self):
        required = ['LocalProtocol.java', 'CommandGate.java', 'InteractionTimeline.java']
        for name in required:
            self.assertTrue((SRC / name).is_file(), 'missing local contract: ' + name)
        with tempfile.TemporaryDirectory(prefix='xiaobai-contract-') as folder:
            harness = Path(folder) / 'ContractHarness.java'
            harness.write_text('''import com.xiaobai.module.*;
public class ContractHarness {
 static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
 public static void main(String[] args){
  check(LocalProtocol.VERSION==1,"versioned primitives, no implementation binding");
  CommandGate gate=new CommandGate();
  check(gate.open("session-a"),"first owner");
  check(!gate.open("session-b"),"second owner cannot hijack audio");
  check(gate.accept("session-a",1,1,"request-1",1000,1100),"first command");
  check(!gate.accept("session-a",1,1,"request-1",1000,1100),"duplicate sequence");
  check(!gate.accept("session-b",2,2,"request-2",1000,1100),"wrong session");
  check(!gate.accept("session-a",2,2,"request-2",1200,1100),"expired request");
  check(gate.accept("session-a",2,2,"request-2",1000,1100),"new generation");
  check(!gate.accept("session-a",1,3,"request-3",1000,1100),"old generation");
  check(gate.accept("session-a",2,3,"request-3",1000,1100),"control of current output");
  InteractionTimeline timeline=new InteractionTimeline();
  timeline.select(1,135,false);
  timeline.interactiveMotion(1,"turn_left");
  check(timeline.onEvent(1,LocalProtocol.ACCEPTED)==null,"acceptance is not actual playback");
  InteractionTimeline.Scene start=timeline.onEvent(1,LocalProtocol.STARTED);
  check(start!=null&&start.generation==1&&start.face==135,"audio started selects the same scene");
  check(start.motorEnabled&&"turn_left".equals(start.motionCue),"explicit interaction enables one bounded cue");
  check(!timeline.onEvent(1,LocalProtocol.PAUSED).motorEnabled,"pause never carries an interaction cue");
  check(!timeline.onEvent(1,LocalProtocol.RESUMED).motorEnabled,"resume never carries an interaction cue");
  check(!timeline.onEvent(1,LocalProtocol.COMPLETED).motorEnabled,"completion never carries an interaction cue");
  timeline.select(2,136,true);
  check(timeline.onEvent(1,LocalProtocol.COMPLETED)==null,"stale completion cannot change scene or center");
  InteractionTimeline.Scene normal=timeline.onEvent(2,LocalProtocol.STARTED);
  check(normal.face==1003&&!normal.motorEnabled,"ordinary speech never moves the head");
  check(timeline.onEvent(2,LocalProtocol.COMPLETED).face==136,"selected emotion survives speech completion");
  timeline.cancel(3);
  check(timeline.onEvent(2,LocalProtocol.STARTED)==null,"late audio after cancel");
  InteractionTimeline.Scene stopped=timeline.onEvent(3,LocalProtocol.STOPPED);
  check(stopped.face==102&&!stopped.motorEnabled,"cancellation rests without motor command");
  timeline.select(4,104,false);timeline.interactiveMotion(4,"raw_motor");
  check(!timeline.onEvent(4,LocalProtocol.STARTED).motorEnabled,"unknown cue fails closed");
  timeline.select(5,104,false);timeline.interactiveMotion(5,"turn_left");
  check(!timeline.onEvent(5,LocalProtocol.FAILED).motorEnabled,"failed output never moves the head");
  gate.close();check(gate.open("session-b"),"death cleanup permits another owner");
  try{timeline.select(6,9999,false);throw new AssertionError("unknown expression");}catch(IllegalArgumentException ok){}
  System.out.println("PASS local contract and scene lifecycle");
 }
}''', encoding='utf-8')
            result = subprocess.run(['javac', '-encoding', 'UTF-8', '-d', folder,
                *[str(SRC / name) for name in required], str(harness)],
                capture_output=True, text=True, timeout=30)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            result = subprocess.run(['java', '-cp', folder, 'ContractHarness'],
                capture_output=True, text=True, timeout=10)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn('PASS local contract', result.stdout)


if __name__ == '__main__':
    unittest.main(verbosity=2)
