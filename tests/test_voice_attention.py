"""Host-only attention TDD. Real capture/service; Android/JNI/IPC doubles only."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
import test_asr_capture as capture
import test_production_lifecycle as lifecycle

ROOT = Path(__file__).resolve().parents[1]
STUBS = dict(capture.STUBS)
# Exercise configurable provider capabilities and assert every IPC on main.
key = 'com/xiaobai/module/ModuleClient.java'
assert STUBS[key].count('public int capabilities(){') == 1
STUBS[key] = STUBS[key].replace('public int capabilities(){return LocalProtocol.CAP_PLAY|LocalProtocol.CAP_SPEAK|LocalProtocol.CAP_VOLUME|LocalProtocol.CAP_STREAM|256;}',
    'public int caps=LocalProtocol.CAP_PLAY|LocalProtocol.CAP_SPEAK|LocalProtocol.CAP_VOLUME|LocalProtocol.CAP_STREAM|256|512;public int capabilities(){return caps;}')
assert 'return caps;' in STUBS[key]
STUBS[key] = STUBS[key].replace('public boolean send(Bundle b,ParcelFileDescriptor fd){',
    'public boolean send(Bundle b,ParcelFileDescriptor fd){Looper.check();')

HARNESS = r'''package com.xiaobai.core;
import android.os.*;import android.media.*;import com.xiaobai.module.*;import java.lang.reflect.*;import java.util.concurrent.*;
public class VoiceAttentionHarness {
 static CoreService s;static ModuleClient hw;static ExecutorService worker;
 static void check(boolean b,String why){if(!b)throw new AssertionError(why);}
 static Object get(String k)throws Exception{return CoreLifecycleHarness.get(k);}
 static void set(String k,Object v)throws Exception{CoreLifecycleHarness.set(k,v);}
 static void onset(long epoch,long at)throws Exception{
  try {Method m=CoreService.class.getMethod("attentionOnset",long.class,long.class);m.invoke(s,epoch,at);}
  catch(NoSuchMethodException e){throw new AssertionError("production service must receive optional VAD attention onset",e);}
 }
 static int scenes(){int n=0;for(Bundle b:hw.sent)if(b.getInt("op")==LocalProtocol.SCENE)n++;return n;}
 static Bundle last(){for(int i=hw.sent.size()-1;i>=0;i--)if(hw.sent.get(i).getInt("op")==LocalProtocol.SCENE)return hw.sent.get(i);throw new AssertionError("missing attention scene");}
 static void scene(int face,String mode){Bundle b=last();check(b.getInt("face")==face,"face="+face);check("hold".equals(b.getString("motion_cue")),"attention must hold motor");check(mode.equals(b.getString("text")),"negotiated attention mode="+mode);}
 static void idle(){Bundle b=last();check(b.getInt("face")==102&&"idle".equals(b.getString("scene_mode"))&&"hold".equals(b.getString("motion_cue"))&&b.getString("text")==null,"quiet idle restoration");}
 static NativeAsr.Call entered()throws Exception{NativeAsr.Call c=NativeAsr.entered.poll(2,TimeUnit.SECONDS);check(c!=null,"production decode entered");return c;}
 static void finish(NativeAsr.Call c,String text)throws Exception{c.finish(text);worker.submit(()->{}).get(2,TimeUnit.SECONDS);Handler.drain();}
 public static void main(String[] a)throws Exception {
  CoreLifecycleHarness.setup();s=CoreLifecycleHarness.service;hw=(ModuleClient)get("hardware");worker=(ExecutorService)get("worker");
  try {
   String mode=a[0];
   if(mode.equals("onset")){
    onset(s.captureEpoch(),SystemClock.time);check(scenes()==0,"no background IPC");Handler.drain();scene(136,"listening");
    check(s.listening()&&!s.suppressMic()&&CoreLifecycleHarness.audio.sent.isEmpty(),"attention does not alter capture/audio");
   }else if(mode.equals("gates")){
    for(String gate:new String[]{"enabled","ready","audioReady","destroyed"}) {
     set(gate,gate.equals("destroyed"));onset(s.captureEpoch(),SystemClock.time);Handler.drain();check(scenes()==0,"no attention through "+gate);
     set(gate,!gate.equals("destroyed"));
    }
    onset(s.captureEpoch()-1,SystemClock.time);onset(s.captureEpoch(),SystemClock.time-12000);onset(s.captureEpoch(),SystemClock.time+1);Handler.drain();check(scenes()==0,"epoch and timestamp gates");
    long t=CoreLifecycleHarness.begin(false);onset(s.captureEpoch(),SystemClock.time);Handler.drain();check(scenes()==0,"pending speech echo gate");
    CoreLifecycleHarness.event(t,LocalProtocol.STARTED);int before=scenes();onset(s.captureEpoch(),SystemClock.time);Handler.drain();check(scenes()==before,"playing speech owns display");
    CoreLifecycleHarness.event(t,LocalProtocol.COMPLETED);before=scenes();onset(s.captureEpoch(),SystemClock.time);Handler.drain();check(scenes()==before,"echo cooldown preserved");
    Handler.advance(4001);onset(s.captureEpoch(),SystemClock.time);Handler.drain();scene(136,"listening");
   }else if(mode.equals("lifecycle")){
    for(int i=0;i<100;i++)onset(s.captureEpoch(),SystemClock.time);Handler.drain();check(scenes()==1,"onsets coalesced, not per-frame IPC");
    Handler.advance(6999);check(scenes()==1,"listening timeout not early");Handler.advance(1);idle();check(scenes()==2,"false trigger returns idle once");
    onset(s.captureEpoch(),SystemClock.time);s.physicalStop();int before=scenes();Handler.drain();check(scenes()==before,"stop invalidates queued onset");Handler.advance(251);
    onset(s.captureEpoch(),SystemClock.time);CoreLifecycleHarness.connectModules();hw=(ModuleClient)get("hardware");set("audioReady",true);Handler.drain();check(scenes()==0,"rebind rejects stale attention");
    onset(s.captureEpoch(),SystemClock.time);Handler.drain();scene(136,"listening");s.setListening(false);Handler.drain();check(last().getInt("face")==102&&last().getString("text")==null,"existing stop owns idle");before=scenes();Handler.advance(30000);check(scenes()==before,"disable cancels timeout and never speaks");
    check(CoreLifecycleHarness.audio.sent.stream().noneMatch(b->b.getInt("op")==LocalProtocol.PLAY||b.getInt("op")==LocalProtocol.SPEAK),"quiet attention lifecycle");
   }else if(mode.equals("capture")){
    ((MicCapture)get("mic")).start();
    for(int k=0;k<24;k++){short[] f=new short[512];for(int i=0;i<512;i++)f[i]=(short)((i&1)==0?(k<10?200:5000):-(k<10?200:5000));AudioRecord.frames.add(f);}
    long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);while(AudioRecord.reads.get()<24&&System.nanoTime()<until)Thread.sleep(1);
    check(AudioRecord.reads.get()==24,"real VAD receives synthetic frames");Handler.drain();scene(136,"listening");check(scenes()==1,"only VAD false-to-true onset IPC");
    for(int k=0;k<24;k++){short[] f=new short[512];for(int i=0;i<512;i++)f[i]=(short)((i&1)==0?200:-200);AudioRecord.frames.add(f);}
    NativeAsr.Call call=entered();Handler.drain();scene(141,"thinking");finish(call,null);idle();
    ((MicCapture)get("mic")).stop();until=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);while(AudioRecord.live.get()!=0&&System.nanoTime()<until)Thread.sleep(1);check(AudioRecord.live.get()==0,"recorder released");
   }else if(mode.equals("takeover")){
    for(int caps:new int[]{LocalProtocol.CAP_FACE,LocalProtocol.CAP_FACE|256}){
     hw.caps=caps;onset(s.captureEpoch(),SystemClock.time);Handler.drain();Bundle b=last();check(b.getInt("face")==136&&b.getString("text")==null,"legacy hardware never gets new mode field");check((caps&256)==0?b.getString("scene_mode")==null:"idle".equals(b.getString("scene_mode")),"256 is only legacy scene modes");Handler.advance(7000);
    }
    hw.caps=LocalProtocol.CAP_FACE|256|512;
    set("wakeAt",SystemClock.time);set("talkUntil",0L);set("quietUntil",0L);
    s.segment(new short[]{12,34});NativeAsr.Call c=entered();Handler.drain();scene(141,"thinking");Handler.advance(20000);idle();finish(c,null);
    long t=CoreLifecycleHarness.begin(true);CoreLifecycleHarness.event(t,LocalProtocol.STARTED);
    onset(s.captureEpoch(),SystemClock.time);Handler.drain();scene(136,"listening");Handler.advance(7000);check("music".equals(last().getString("scene_mode"))&&last().getString("text")==null,"timeout restores media display");
    onset(s.captureEpoch(),SystemClock.time);Handler.drain();CoreLifecycleHarness.controller.accept("暂停",CoreLifecycleHarness.controller.revision(),SystemClock.time,0,50);CoreLifecycleHarness.event(t,LocalProtocol.PAUSED);check("paused".equals(last().getString("scene_mode")),"audio paused owns display");int before=scenes();Handler.advance(30000);check(scenes()==before,"audio takeover cancels attention timeout");
   }else if(mode.equals("volume_restore")){
    s.segment(new short[]{12,34});NativeAsr.Call c=entered();Handler.drain();scene(141,"thinking");finish(c,"公子小哥音量小一点");idle();
   }else if(mode.equals("generation")){
    s.segment(new short[]{12,34});NativeAsr.Call c=entered();long t=CoreLifecycleHarness.begin(true);CoreLifecycleHarness.event(t,LocalProtocol.STARTED);int before=scenes();Handler.drain();check(scenes()==before,"old decode attention cannot override new output generation");finish(c,null);check(scenes()==before,"old completion cannot restore idle over current music");
   }else throw new AssertionError(mode);
  }finally{s.onDestroy();worker.shutdownNow();worker.awaitTermination(2,TimeUnit.SECONDS);}
  System.out.println("PASS "+a[0]);
 }
}'''

class VoiceAttentionTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='voice-attention-')
        cls.addClassCleanup(cls.temp.cleanup)
        cls.work = Path(cls.temp.name)
        for name, body in STUBS.items():
            p = cls.work/name; p.parent.mkdir(parents=True, exist_ok=True); p.write_text(body)
        (cls.work/'com/xiaobai/core/VoiceAttentionHarness.java').write_text(HARNESS)
        sources = list(cls.work.rglob('*.java')) + [ROOT/p for p in lifecycle.PRODUCTION]
        sources += [lifecycle.JAVA/'CoreLifecycleHarness.java']
        cls.cp = str(cls.work)+os.pathsep+str(lifecycle.JSON_JAR)
        p = subprocess.run(['javac','-encoding','UTF-8','-cp',str(lifecycle.JSON_JAR),'-d',str(cls.work),*map(str,sources)],capture_output=True,text=True,timeout=45)
        if p.returncode: raise AssertionError(p.stdout+p.stderr)
    def run_case(self, case):
        p = subprocess.run(['java','-Djava.io.tmpdir='+str(self.work),'-cp',self.cp,'com.xiaobai.core.VoiceAttentionHarness',case],capture_output=True,text=True,timeout=12)
        self.assertEqual(p.returncode,0,p.stdout+p.stderr)
        self.assertIn('PASS '+case,p.stdout)
    def test_onset(self): self.run_case('onset')
    def test_gates(self): self.run_case('gates')
    def test_lifecycle(self): self.run_case('lifecycle')
    def test_capture(self): self.run_case('capture')
    def test_takeover(self): self.run_case('takeover')
    def test_volume_restore(self): self.run_case('volume_restore')
    def test_generation(self): self.run_case('generation')

if __name__ == '__main__': unittest.main(verbosity=2)
