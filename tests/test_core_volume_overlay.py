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
   check(audio.sent.size()==1&&audio.sent.get(0).getInt("op")==LocalProtocol.VOLUME,"volume must not synthesize/replace output");
   check(state.generation()==generation,"volume preserves idle generation");
  } else {
   long token=begin(true);Object deadline=get("outputDeadline");
   if(mode.startsWith("event-")) {
    int kind=Integer.parseInt(mode.substring(6));
    volumeEvent(token,kind,kind==LocalProtocol.COMPLETED?"digital_gain_applied":"digital_gain_failed");
    check(state.generation()==token&&(Long)get("outputToken")==token,"volume event preserves media owner");
    check((Boolean)get("outputPending")&&get("outputDeadline")==deadline,"volume event cannot prepare/fail/finish media");
    check(audio.sent.isEmpty()&&((ModuleClient)get("hardware")).sent.isEmpty(),"volume event cannot emit scene/stop");
    event(token,LocalProtocol.STARTED);check(!(Boolean)get("outputPending"),"media STARTED still works");
    event(token,LocalProtocol.COMPLETED);check((Long)get("outputToken")==0,"media completion still works");
   } else {
    if(!mode.equals("missing")) {
     File prompt=((AssetStore)get("content")).resolve(mode.equals("down")?"prompts/vol_down.mp3":"prompts/vol_up.mp3");
     java.nio.file.Files.write(prompt.toPath(),new byte[]{1,2,3,4});
    }
    ParcelFileDescriptor.failClose=mode.equals("close-failure");
    audio.accept=!mode.equals("rejected");
    int delta=mode.equals("down")?-1:1;
    service.volume(delta,controller.revision());
    check(audio.sent.size()==1,"exactly one VOLUME send even after descriptor close failure/rejection");
    Bundle b=audio.sent.get(0);
    check(b.getInt("op")==LocalProtocol.VOLUME&&b.getInt("delta")==delta*2&&b.getLong("generation")==token,"volume request preserves generation and delta");
    if(mode.equals("missing"))check(audio.descriptors.get(0)==null&&b.getLong("bytes")==0,"missing prompt still sends plain volume once");
    else check(audio.descriptors.get(0)!=null&&b.getLong("bytes")==4&&ParcelFileDescriptor.closed==1,"bounded prompt descriptor passed and closed");
    check(state.generation()==token&&(Long)get("outputToken")==token&&get("outputDeadline")==deadline,"dispatch preserves media lifecycle");
    String status=(String)get("lastStatus");check(!status.contains("已增加")&&!status.contains("已减小")&&!status.contains("已应用"),"no success before result");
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
