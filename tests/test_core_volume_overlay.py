"""Real Core volume dispatch/callback regressions; host framework/IPC doubles only."""
from pathlib import Path
import subprocess
import tempfile
import unittest
import test_production_lifecycle as lifecycle

ROOT = Path(__file__).resolve().parents[1]
HARNESS = r'''package com.xiaobai.core;
import android.os.*;import com.xiaobai.module.*;import java.io.*;
import static com.xiaobai.core.CoreLifecycleHarness.*;
public class CoreVolumeHarness {
 static void volumeEvent(long token,int kind,String reason) {
  Bundle b=new Bundle();b.putLong("generation",token);b.putInt("op",LocalProtocol.VOLUME);b.putInt("state",kind);b.putString("reason",reason);audio.listener.event(b);
 }
 public static void main(String[] args)throws Exception {
  setup();String mode=args[0];
  if(mode.equals("controller")) {
   long generation=state.generation();
   controller.accept("小白小白声音大一点",controller.revision(),SystemClock.time,0,-1);
   ModuleClient hw=(ModuleClient)get("hardware");
   check(audio.sent.isEmpty(),"volume must not synthesize/replace audio output");
   int found=0;Bundle b=null;for(Bundle x:hw.sent)if(x.getInt("op")==LocalProtocol.VOLUME){found++;b=x;}
   check(found==1&&b.getInt("target")==8,"volume routes one absolute hardware request from estimate 6");
   check(state.generation()==generation,"volume preserves idle generation");
  } else {
   long token=begin(true);Object deadline=get("outputDeadline");
   ModuleClient hw=(ModuleClient)get("hardware");
   if(mode.startsWith("event-")) {
    int kind=Integer.parseInt(mode.substring(6));
    volumeEvent(token,kind,kind==LocalProtocol.COMPLETED?"digital_gain_applied":"digital_gain_failed");
    check(state.generation()==token&&(Long)get("outputToken")==token,"volume event preserves media owner");
    check((Boolean)get("outputPending")&&get("outputDeadline")==deadline,"volume event cannot prepare/fail/finish media");
    check(audio.sent.isEmpty()&&hw.sent.isEmpty(),"volume event cannot emit scene/stop");
    event(token,LocalProtocol.STARTED);check(!(Boolean)get("outputPending"),"media STARTED still works");
    event(token,LocalProtocol.COMPLETED);check((Long)get("outputToken")==0,"media completion still works");
   } else {
    if(!mode.equals("missing")) {
     File prompt=((AssetStore)get("content")).resolve(mode.equals("down")?"prompts/vol_down.mp3":"prompts/vol_up.mp3");
     java.nio.file.Files.write(prompt.toPath(),new byte[]{1,2,3,4});
    }
    ParcelFileDescriptor.failClose=mode.equals("close-failure");
    hw.accept=!mode.equals("rejected");
    int delta=mode.equals("down")?-1:1;
    service.volume(delta,controller.revision());
    check(audio.sent.isEmpty()&&audio.descriptors.isEmpty(),"volume never crosses the audio prompt overlay");
    int found=0;Bundle b=null;for(Bundle x:hw.sent)if(x.getInt("op")==LocalProtocol.VOLUME){found++;b=x;}
    check(found==1,"exactly one hardware VOLUME send");
    check(b.getInt("target")==(delta>0?8:4)&&b.getLong("generation")>0,"volume request carries absolute target and monotonic generation");
    check(((Integer)get("volumeEstimate"))==(delta>0?8:4),"hardware estimate follows the requested step");
    check(state.generation()==token&&(Long)get("outputToken")==token&&get("outputDeadline")==deadline,"dispatch preserves media lifecycle");
    if(mode.equals("rejected"))check(((String)get("lastStatus")).contains("未接收"),"hardware rejection reported");
    else check(!((String)get("lastStatus")).contains("已调到"),"no success before hardware ack");
    volumeEvent(token,LocalProtocol.FAILED,"digital_gain_failed");
    check(((String)get("lastStatus")).contains("失败"),"gain failure reported separately");
    volumeEvent(token,LocalProtocol.COMPLETED,"digital_gain_applied");
    check(((String)get("lastStatus")).contains("数字增益")&&((String)get("lastStatus")).contains("待现场确认"),"digital result does not claim physical loudness");
   }
  }
  ((java.util.concurrent.ExecutorService)get("worker")).shutdownNow();System.out.println("PASS "+mode);
 }
}'''

class CoreVolumeOverlayTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory(prefix='core-volume-')
        cls.addClassCleanup(cls.tmp.cleanup)
        cls.work = Path(cls.tmp.name)
        stubs = dict(lifecycle.STUBS)
        key = 'android/os/ParcelFileDescriptor.java'
        stubs[key] = stubs[key].replace('public static final int MODE_READ_ONLY', 'public static boolean failClose;public static int closed;public static final int MODE_READ_ONLY').replace('input.close();', 'input.close();closed++;if(failClose)throw new java.io.IOException("close fixture");')
        key = 'com/xiaobai/module/ModuleClient.java'
        stubs[key] = stubs[key].replace('public boolean send(', 'public boolean accept=true;public final List<ParcelFileDescriptor> descriptors=new ArrayList<ParcelFileDescriptor>();public boolean send(').replace('sent.add(new Bundle(b));', 'descriptors.add(fd);sent.add(new Bundle(b));').replace('order.add("send:"+b.getInt("op"));return true;', 'order.add("send:"+b.getInt("op"));return accept;')
        sources = []
        for relative, body in {**stubs, 'com/xiaobai/core/CoreVolumeHarness.java': HARNESS}.items():
            p = cls.work / relative
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(body)
            sources.append(str(p))
        sources += [str(ROOT/p) for p in lifecycle.PRODUCTION]
        sources += [str(lifecycle.JAVA/'CoreLifecycleHarness.java')]
        r = subprocess.run(['javac', '-encoding', 'UTF-8', '-cp', str(lifecycle.JSON_JAR), '-d', str(cls.work), *sources], capture_output=True, text=True, timeout=45)
        if r.returncode: raise AssertionError(r.stdout+r.stderr)

    def run_case(self, case):
        with tempfile.TemporaryDirectory(prefix='case-', dir=self.work) as folder:
            r = subprocess.run(['java', '-Djava.io.tmpdir='+folder, '-cp', str(self.work)+':'+str(lifecycle.JSON_JAR), 'com.xiaobai.core.CoreVolumeHarness', case], capture_output=True, text=True, timeout=10)
        self.assertEqual(r.returncode, 0, r.stdout+r.stderr)
        self.assertIn('PASS '+case, r.stdout)

for case in ['controller', 'descriptor', 'down', 'missing', 'close-failure', 'rejected']:
    setattr(CoreVolumeOverlayTests, 'test_'+case.replace('-', '_'), lambda self, c=case: self.run_case(c))
# Every protocol lifecycle state, including rejection and failure, is isolated.
for kind in [1,2,3,4,5,6,7,8]:
    setattr(CoreVolumeOverlayTests, 'test_event_'+str(kind), lambda self, k=kind: self.run_case('event-'+str(k)))

if __name__ == '__main__': unittest.main(verbosity=2)
