"""Real hardware service + deterministic JVM transport, no ADB or serial node."""
from pathlib import Path
import subprocess
import tempfile
import unittest
from test_hardware_scene import STUBS as BASE

ROOT = Path(__file__).resolve().parents[2]
STUBS = dict(BASE)
STUBS.pop('HardwareSceneHarness.java')
HARNESS = r'''package com.xiaobai.hardware;
import android.os.*;import android.content.*;import java.lang.reflect.*;import java.util.*;import com.xiaobai.module.*;
public class ControlHardwareHarness {
 static void check(boolean b,String s){if(!b)throw new AssertionError(s);}
 static class Sink implements SerialMotor.Transport {List<byte[]> frames=new ArrayList<byte[]>();public boolean write(byte[] a){frames.add(a.clone());return true;}}
 static class Client implements ILocalEvents {final Binder binder=new Binder();public IBinder asBinder(){return binder;}public void onEvent(Bundle b){}}
 static LocalHardwareService service;static Sink sink;static ILocalModule remote;static long seq,generation=1;
 static Field f(String n)throws Exception{Field x=LocalHardwareService.class.getDeclaredField(n);x.setAccessible(true);return x;}
 static Bundle req(int op,String cue){Bundle b=new Bundle();b.putInt("version",1);b.putInt("op",op);b.putString("session","control-test");b.putLong("generation",generation);b.putLong("sequence",++seq);b.putLong("deadline_ms",20000);b.putString("request_id","x"+seq);if(op==LocalProtocol.SCENE){b.putInt("face",102);b.putString("scene_mode","idle");b.putString("motion_cue",cue);}return b;}
 static void send(int op,String cue){check(remote.command(req(op,cue),null),"command accepted");Handler.drain();}
 static void feedback(String kind,String hex)throws Exception{Intent i=new Intent(LocalHardwareService.FEEDBACK).putExtra("version",1).putExtra("kind",kind).putExtra("tx_blocked",true).putExtra("elapsed_ms",SystemClock.time);if(hex!=null)i.putExtra("raw_hex",hex);Method m=LocalHardwareService.class.getDeclaredMethod("feedback",Intent.class);m.setAccessible(true);m.invoke(service,i);}
 public static void main(String[] args)throws Exception{
  service=new LocalHardwareService();service.onCreate();((SerialMotor)f("motor").get(service)).close();sink=new Sink();SerialMotor motor=new SerialMotor(sink);motor.beginExclusive();f("motor").set(service,motor);
  remote=(ILocalModule)service.onBind(new Intent(LocalProtocol.HARDWARE_SERVICE));check(remote.open("control-test",new Client()),"signed client");
  String mode=args[0];
  if("startup-gate".equals(mode)){send(LocalProtocol.SCENE,"turn_left");check(sink.frames.isEmpty(),"unverified reader blocks motion");feedback("reader",null);send(LocalProtocol.SCENE,"hold");check(sink.frames.isEmpty(),"reader handshake itself and idle never move");}
  else if("queued-stop".equals(mode)){feedback("reader",null);check(remote.command(req(LocalProtocol.SCENE,"turn_left"),null),"queued look");check(remote.command(req(LocalProtocol.STOP,null),null),"queued stop");Handler.drain();check(sink.frames.isEmpty(),"same-generation queued STOP fences older look before execution");}
  else if("stop".equals(mode)){feedback("reader",null);send(LocalProtocol.SCENE,"turn_left");check(!sink.frames.isEmpty(),"heartbeat enables motion");sink.frames.clear();send(LocalProtocol.STOP,null);int stopped=sink.frames.size();check(stopped>0,"stop writes disable");Thread.sleep(1800);check(sink.frames.size()==stopped,"stop cancels delayed recenter");}
  else if("new-generation".equals(mode)){feedback("reader",null);check(remote.command(req(LocalProtocol.SCENE,"turn_left"),null),"old generation queued");generation++;check(remote.command(req(LocalProtocol.SCENE,"turn_right"),null),"new generation queued");Handler.drain();check(f("motionGeneration").getLong(service)==generation,"generation advances");Thread.sleep(1800);check(!sink.frames.isEmpty(),"new generation executes");}
  else if("protection".equals(mode)){feedback("reader",null);send(LocalProtocol.SCENE,"turn_left");feedback("rx","000402000305");check((Boolean)f("fault").get(service),"protection latched");sink.frames.clear();feedback("reader",null);service.onStartCommand(new Intent("com.xiaobai.hardware.CONTROL_RELEASE"),0,1);send(LocalProtocol.SCENE,"turn_right");Thread.sleep(1800);check((Boolean)f("fault").get(service)&&sink.frames.isEmpty(),"fault latches and blocks subsequent motion");}
  else if("hold".equals(mode)){feedback("reader",null);service.onStartCommand(new Intent("com.xiaobai.hardware.CONTROL_HOLD"),0,1);send(LocalProtocol.SCENE,"turn_left");check((Boolean)f("maintenance").get(service),"maintenance hold flag set");sink.frames.clear();service.onStartCommand(new Intent("com.xiaobai.hardware.CONTROL_RELEASE"),0,2);check(!(Boolean)f("maintenance").get(service)&&(Boolean)f("ownerReady").get(service),"release clears maintenance and re-enables ownerReady");send(LocalProtocol.SCENE,"turn_right");check(!sink.frames.isEmpty(),"motion works after release");}
  else if("reader-loss".equals(mode)){feedback("reader",null);send(LocalProtocol.SCENE,"turn_left");SystemClock.time=5001;((Runnable)f("leaseCheck").get(service)).run();check((Boolean)f("fault").get(service),"reader loss latches fault");sink.frames.clear();send(LocalProtocol.SCENE,"turn_right");check(sink.frames.isEmpty(),"fault blocks motion");}
  else if("parser".equals(mode)){MotorFeedback p=MotorFeedback.parse("000402010205");check(p!=null&&p.preset==2&&!p.protection,"coarse center feedback only");check(MotorFeedback.parse("000402010204")==null,"checksum validation");check(MotorFeedback.parse("042125")==null,"not decimal-text conflation");check(MotorFeedback.parse("000402000305").protection,"factory protection mapping");check(MotorFeedback.parse("000402030005").protection,"factory ss=3 mapping");}
  else throw new AssertionError(mode);
  service.onDestroy();System.out.println("PASS "+mode);
 }
}'''


class ControlHardwareTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='control-hardware-')
        cls.addClassCleanup(cls.temp.cleanup)
        cls.work = Path(cls.temp.name)
        for name, body in STUBS.items():
            p = cls.work / name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(body)
        (cls.work / 'ControlHardwareHarness.java').write_text(HARNESS)
        sources = list(cls.work.rglob('*.java')) + list((ROOT / 'hardware-module/src').rglob('*.java'))
        sources += [ROOT / 'module-api/android-src/com/xiaobai/module/LocalModuleService.java',
                    ROOT / 'module-api/src/com/xiaobai/module/LocalProtocol.java',
                    ROOT / 'module-api/src/com/xiaobai/module/CommandGate.java']
        result = subprocess.run(['javac', '-encoding', 'UTF-8', '-d', str(cls.work), *map(str, sources)],
                                capture_output=True, text=True, timeout=30)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def scenario(self, case):
        result = subprocess.run(['java', '-cp', str(self.work), 'com.xiaobai.hardware.ControlHardwareHarness', case],
                                capture_output=True, text=True, timeout=12)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('PASS ' + case, result.stdout)


for case in ('startup-gate', 'queued-stop', 'stop', 'new-generation', 'protection', 'hold', 'reader-loss', 'parser'):
    setattr(ControlHardwareTests, 'test_' + case.replace('-', '_'), lambda self, case=case: self.scenario(case))
