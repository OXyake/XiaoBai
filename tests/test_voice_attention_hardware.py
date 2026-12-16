"""Real signed hardware/display path. Motor double never opens a device node."""
from pathlib import Path
import importlib.util
import sys
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
fixtures = ROOT/'module-api/tests'
sys.path.insert(0, str(fixtures))
spec = importlib.util.spec_from_file_location('attention_display_fixtures', fixtures/'test_hardware_scene.py')
module = importlib.util.module_from_spec(spec); spec.loader.exec_module(module)
sys.path.pop(0)
STUBS = dict(module.STUBS)
STUBS.pop('HardwareSceneHarness.java')
assert 'public void onCreate()' in STUBS['android/app/Service.java']
STUBS['com/xiaobai/hardware/SerialMotor.java'] = '''package com.xiaobai.hardware;
public class SerialMotor {public static final int LEVEL_LEFT=2,LEVEL_RIGHT=1;public static int calls;
public boolean center(){calls++;return true;}public void sweep(){calls++;}public boolean look(int n){calls++;return true;}public void cancel(){}public void close(){}public void beginExclusive(){}public boolean endExclusive(){return true;}public void inhibit(){}public boolean inhibited(){return false;}public void park(){} }'''
STUBS['android/view/View.java'] = STUBS['android/view/View.java'].replace('frames.add(r);return true;', 'if(n!=50)throw new AssertionError("20fps only");frames.add(r);return true;')

HARNESS = r'''package com.xiaobai.hardware;
import android.os.*;import android.content.*;import android.graphics.*;import android.view.*;import com.xiaobai.module.*;
public class AttentionDisplayHarness {
 static ILocalModule remote;static long seq;static LocalHardwareService service;
 static void check(boolean b,String why){if(!b)throw new AssertionError(why);}
 static class Client implements ILocalEvents {final Binder b=new Binder();public IBinder asBinder(){return b;}public void onEvent(Bundle b){} }
 static Bundle req(int face,String attention,String cue){Bundle b=new Bundle();b.putInt("version",1);b.putString("session","attention");b.putLong("generation",1);b.putLong("sequence",++seq);b.putString("request_id","a-"+seq);b.putLong("deadline_ms",6000);b.putInt("op",LocalProtocol.SCENE);b.putInt("face",face);b.putString("scene_mode","idle");b.putString("motion_cue",cue);if(attention!=null)b.putString("text",attention);return b;}
 static void send(int face,String attention){check(remote.command(req(face,attention,"hold"),null),"attention accepted");Handler.drain();}
 static SceneActivity activity(){SceneActivity a=new SceneActivity();a.setIntent(Context.launch);a.onCreate(null);a.onResume();return a;}
 static String frame(SceneActivity a,long ms){SystemClock.time=ms;Canvas c=new Canvas();a.view.draw(c);return c.ops.toString();}
 static void update(SceneActivity a,int face,String attention){SystemClock.time=1000;send(face,attention);a.onNewIntent(Context.launch);}
 public static void main(String[] args){
  service=new LocalHardwareService();service.onCreate();remote=(ILocalModule)service.onBind(new Intent(LocalProtocol.HARDWARE_SERVICE));check(remote.open("attention",new Client()),"signed session");
  try {
   if(args[0].equals("attention")){
    check((remote.capabilities()&512)!=0,"independent attention capability");
    send(136,"listening");SceneActivity a=activity();check(!frame(a,1000).equals(frame(a,1150)),"listening visual animation");check(View.frames.size()==1,"single callback");
    Runnable old=View.frames.get(0);update(a,141,"thinking");old.run();check(View.frames.size()==1,"stale callback cannot duplicate");check(!frame(a,1000).equals(frame(a,1150)),"thinking visual animation");
    int before=Context.launches;check(!remote.command(req(136,"listening","turn_left"),null),"attention rejects motion");check(!remote.command(req(104,"thinking","hold"),null),"attention face validation");Handler.drain();check(Context.launches==before&&SerialMotor.calls==0,"no motor or invalid display effects");
    a.onPause();check(View.frames.isEmpty(),"background removes frames");old.run();check(View.frames.isEmpty(),"late callback quiet");a.onResume();check(View.frames.size()==1,"resume bounded");
    update(a,102,null);check(frame(a,1000).equals(frame(a,1150))&&View.frames.isEmpty(),"idle quiet static black face");a.onDestroy();check(View.frames.isEmpty(),"destroy cleanup");
   }else if(args[0].equals("expressions")){
    java.util.Set<String> shapes=new java.util.HashSet<String>();SceneActivity a=null;
    for(int f:new int[]{104,135,137,120,141,136}){if(a==null){send(f,null);a=activity();}else update(a,f,null);String rendered=frame(a,1000);check(rendered.startsWith("bg0"),"original black home background");check(shapes.add(rendered),"distinct expression face="+f);check(View.frames.isEmpty(),"idle expression has no resident timer");}
    a.onDestroy();
   }else throw new AssertionError(args[0]);
  }finally{service.onDestroy();}
  System.out.println("PASS "+args[0]);
 }
}'''

class AttentionHardwareTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='voice-attention-hardware-'); cls.addClassCleanup(cls.temp.cleanup)
        cls.work = Path(cls.temp.name)
        for name, body in STUBS.items():
            p = cls.work/name; p.parent.mkdir(parents=True, exist_ok=True); p.write_text(body)
        (cls.work/'AttentionDisplayHarness.java').write_text(HARNESS)
        sources = list(cls.work.rglob('*.java')) + [ROOT/p for p in (
            'hardware-module/src/com/xiaobai/hardware/SceneActivity.java',
            'hardware-module/src/com/xiaobai/hardware/LocalHardwareService.java',
            'hardware-module/src/com/xiaobai/hardware/MotorFeedback.java',
            'module-api/android-src/com/xiaobai/module/LocalModuleService.java',
            'module-api/src/com/xiaobai/module/LocalProtocol.java',
            'module-api/src/com/xiaobai/module/CommandGate.java')]
        p = subprocess.run(['javac','-encoding','UTF-8','-d',str(cls.work),*map(str,sources)],capture_output=True,text=True,timeout=30)
        if p.returncode: raise AssertionError(p.stdout+p.stderr)
    def scenario(self, name):
        p = subprocess.run(['java','-cp',str(self.work),'com.xiaobai.hardware.AttentionDisplayHarness',name],capture_output=True,text=True,timeout=10)
        self.assertEqual(p.returncode,0,p.stdout+p.stderr); self.assertIn('PASS '+name,p.stdout)
    def test_attention(self): self.scenario('attention')
    def test_expressions(self): self.scenario('expressions')

if __name__ == '__main__': unittest.main(verbosity=2)
