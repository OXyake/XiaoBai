"""Real hardware Binder + Activity rendering with deterministic Android doubles.
No ADB, physical screen, microphone, network, volume or motor is used.
"""
from pathlib import Path
import subprocess
import tempfile
import unittest
from test_binder_boundary import STUBS as BASE

ROOT = Path(__file__).resolve().parents[2]
STUBS = dict(BASE)
STUBS.pop('BoundaryHarness.java')
STUBS['android/os/Handler.java'] = '''package android.os; public class Handler {
 public static java.util.List<Runnable> queue=new java.util.ArrayList<Runnable>();
 public static java.util.List<Runnable> delayed=new java.util.ArrayList<Runnable>();
 public Handler(Looper l){}public boolean post(Runnable r){queue.add(r);return true;}
 public boolean postDelayed(Runnable r,long ms){delayed.add(r);return true;}
 public void removeCallbacks(Runnable r){queue.remove(r);delayed.remove(r);}
 public void removeCallbacksAndMessages(Object t){queue.clear();delayed.clear();}
 public static void drain(){while(!queue.isEmpty())queue.remove(0).run();}
}'''
STUBS['android/os/SystemClock.java'] = '''package android.os; public class SystemClock {
 public static long time=1000; public static long elapsedRealtime(){return time;} public static long uptimeMillis(){return time;}
}'''
STUBS['android/content/Intent.java'] = '''package android.content;
public class Intent {
 public static final int FLAG_ACTIVITY_NEW_TASK=1, FLAG_ACTIVITY_SINGLE_TOP=2, FLAG_ACTIVITY_CLEAR_TOP=4;
 public static final String ACTION_SHUTDOWN="android.intent.action.ACTION_SHUTDOWN";
 private String action; public final android.os.Bundle extras=new android.os.Bundle();
 public Intent(){}public Intent(String a){action=a;}public Intent(Context c,Class<?> cl){}public String getAction(){return action;}
 public Intent setClassName(String p,String c){return this;}public Intent setFlags(int f){return this;}
 public Intent addFlags(int f){return this;}public Intent putExtra(String k,int v){extras.putInt(k,v);return this;}
 public Intent putExtra(String k,long v){extras.putLong(k,v);return this;}
 public Intent putExtra(String k,boolean v){extras.putBoolean(k,v);return this;}
 public Intent putExtra(String k,String v){extras.putString(k,v);return this;}
 public int getIntExtra(String k,int d){return extras.getInt(k,d);}public long getLongExtra(String k,long d){return extras.getLong(k,d);}
 public String getStringExtra(String k){return extras.getString(k);}public boolean hasExtra(String k){return extras.get(k)!=null;}
 public boolean getBooleanExtra(String k,boolean d){return extras.getBoolean(k,d);}
}'''
STUBS['android/content/BroadcastReceiver.java'] = '''package android.content; public abstract class BroadcastReceiver {
 public abstract void onReceive(Context context,Intent intent);
}'''
STUBS['android/content/IntentFilter.java'] = '''package android.content; public class IntentFilter {
 public IntentFilter(String action){}
}'''
STUBS['android/content/Context.java'] = '''package android.content; public class Context {
 public static final String AUDIO_SERVICE="audio";public static final String POWER_SERVICE="power";public static Intent launch;public static int launches;
 public void startActivity(Intent i){launch=i;launches++;}public Object getSystemService(String s){return "power".equals(s)?new android.os.PowerManager():new android.media.AudioManager();}
 public void enforceCallingOrSelfPermission(String p,String m){}
 public java.io.File getFilesDir(){java.io.File d=new java.io.File(System.getProperty("java.io.tmpdir"),"files");d.mkdirs();return d;}
 public android.content.pm.PackageManager getPackageManager(){return new android.content.pm.PackageManager();}
 public android.content.pm.ApplicationInfo getApplicationInfo(){return new android.content.pm.ApplicationInfo();}
 public Intent registerReceiver(BroadcastReceiver receiver,IntentFilter filter){return null;}
 public Intent registerReceiver(BroadcastReceiver receiver,IntentFilter filter,String p,android.os.Handler h){return null;}
 public void unregisterReceiver(BroadcastReceiver receiver){}
}'''
STUBS['android/content/pm/PackageManager.java'] = 'package android.content.pm; public class PackageManager {public static final int SIGNATURE_MATCH=0;public int checkSignatures(int a,int b){return a==999?-1:0;}public Object getPackageInfo(String s,int f)throws Exception{return null;}}'
STUBS['android/view/WindowManager.java'] = 'package android.view; public class WindowManager {public static class LayoutParams{public static final float BRIGHTNESS_OVERRIDE_NONE=-1.0f;public float screenBrightness=-1.0f;}}'
STUBS['android/view/Window.java'] = 'package android.view; public class Window {private final WindowManager.LayoutParams lp=new WindowManager.LayoutParams();public WindowManager.LayoutParams getAttributes(){return lp;}public void setAttributes(WindowManager.LayoutParams a){}}'
STUBS['android/os/PowerManager.java'] = '''package android.os; public class PowerManager {
 public static final int FULL_WAKE_LOCK=26,ACQUIRE_CAUSES_WAKEUP=0x10000000;
 public boolean screenOn=false;
 public boolean isScreenOn(){return screenOn;}
 public WakeLock newWakeLock(int flags,String tag){return new WakeLock();}
 public static class WakeLock {private boolean held;public void acquire(long ms){held=true;}public boolean isHeld(){return held;}public void release(){held=false;}}
}'''
STUBS['android/app/Activity.java'] = '''package android.app; public class Activity extends android.content.Context {
 private android.content.Intent intent;public android.view.View view;public boolean finished;
 public void onCreate(android.os.Bundle b){}public void onNewIntent(android.content.Intent i){}
 protected void onResume(){}protected void onPause(){}protected void onDestroy(){}
 public void setIntent(android.content.Intent i){intent=i;}public android.content.Intent getIntent(){return intent;}
 public void setContentView(android.view.View v){view=v;}public void finish(){finished=true;}public void overridePendingTransition(int a,int b){}
 private final android.view.Window window=new android.view.Window();public android.view.Window getWindow(){return window;}
}'''
assert STUBS['android/app/Service.java'].count('public void onDestroy()') == 1
STUBS['android/app/Service.java'] = STUBS['android/app/Service.java'].replace(
    'public void onDestroy()',
    'public static final int START_NOT_STICKY=2;public int onStartCommand(android.content.Intent i,int f,int s){return 2;}public void onDestroy()')
STUBS['android/view/View.java'] = '''package android.view;
public class View {
 public interface OnLongClickListener {boolean onLongClick(View v);}public static final int VISIBLE=0;
 public static final java.util.List<Runnable> frames=new java.util.ArrayList<Runnable>();public int invalidations;
 public View(android.content.Context c){}public void setKeepScreenOn(boolean b){}public void setContentDescription(String s){}
 public void setOnLongClickListener(OnLongClickListener l){}public int getWidth(){return 800;}public int getHeight(){return 480;}
 public void invalidate(){invalidations++;}public boolean postDelayed(Runnable r,long n){frames.add(r);return true;}
 public boolean removeCallbacks(Runnable r){while(frames.remove(r)){}return true;}
 public int getWindowVisibility(){return VISIBLE;}
 protected void onAttachedToWindow(){}protected void onDetachedFromWindow(){}protected void onWindowVisibilityChanged(int v){}
 public Object getWindowToken(){return null;}public void postInvalidateDelayed(long ms){}
 protected void onDraw(android.graphics.Canvas c){}public void draw(android.graphics.Canvas c){onDraw(c);}
}'''
STUBS['android/graphics/Color.java'] = 'package android.graphics; public class Color {public static final int BLACK=0,CYAN=1,MAGENTA=2;public static int rgb(int r,int g,int b){return (r<<16)|(g<<8)|b;}}'
STUBS['android/graphics/Path.java'] = '''package android.graphics; public class Path {
 public void reset(){}public void moveTo(float x,float y){}public void lineTo(float x,float y){}
 public void quadTo(float x1,float y1,float x2,float y2){}public void close(){}
}'''
STUBS['android/graphics/Paint.java'] = '''package android.graphics;public class Paint {
 public static final int ANTI_ALIAS_FLAG=1;public enum Style{STROKE,FILL}public enum Cap{ROUND,BUTT}public int color;public Style style;public int alpha=255;
 public Paint(int f){}public void setColor(int c){color=c;}public void setStrokeWidth(float f){}public void setStyle(Style s){style=s;}
 public void setStrokeCap(Cap c){}public void setAlpha(int a){alpha=a;}public int getAlpha(){return alpha;}
}'''
STUBS['android/graphics/RectF.java'] = '''package android.graphics;public class RectF {
 public float l,t,r,b;public RectF(){}public RectF(float l,float t,float r,float b){set(l,t,r,b);}
 public void set(float l,float t,float r,float b){this.l=l;this.t=t;this.r=r;this.b=b;}
 public String toString(){return l+","+t+","+r+","+b;}
}'''
STUBS['android/graphics/Canvas.java'] = '''package android.graphics;public class Canvas {
 public final StringBuilder ops=new StringBuilder();private void add(String s,Paint p){ops.append(s).append('/').append(p.color).append('/').append(p.style).append(';');}
 public void drawColor(int c){ops.append("bg"+c);}public void drawOval(RectF r,Paint p){add("oval"+r,p);}
 public void drawCircle(float x,float y,float r,Paint p){add("circle"+x+","+y+","+r,p);}
 public void drawArc(RectF r,float start,float sweep,boolean center,Paint p){add("arc"+r+","+start+","+sweep,p);}
 public void drawRoundRect(RectF r,float x,float y,Paint p){add("round"+r,p);}
 public void drawRect(float l,float t,float r,float b,Paint p){add("rect"+l+","+t+","+r+","+b,p);}
 public void drawPath(Path x,Paint p){add("path",p);}
 public void drawLine(float a,float b,float c,float d,Paint p){add("line"+a+","+b+","+c+","+d,p);}
}'''
STUBS['android/util/Log.java'] = 'package android.util;public class Log {public static int i(String t,String s){System.out.println(t+":"+s);return 0;}}'
STUBS['android/media/AudioManager.java'] = '''package android.media;public class AudioManager {
 public static final int STREAM_MUSIC=3,STREAM_NOTIFICATION=5;public int getStreamMaxVolume(int s){return 15;}public int getStreamVolume(int s){return 7;}
 public void setStreamVolume(int s,int v,int f){}public void setStreamMute(int s,boolean m){}public boolean isMusicActive(){return false;}
}'''
STUBS['HardwareSceneHarness.java'] = r'''package com.xiaobai.hardware;
import android.os.*;import android.content.*;import android.view.*;import android.graphics.*;import com.xiaobai.module.*;
public class HardwareSceneHarness {
 static void check(boolean b,String s){if(!b)throw new AssertionError(s);}
 static class Client implements ILocalEvents {final Binder binder=new Binder();public IBinder asBinder(){return binder;}
  public void onEvent(Bundle b){check(!b.getString("reason").contains("motor_enabled"),"no motion success");}}
 static long seq;static ILocalModule remote;static Client client=new Client();
 static Bundle req(int face,String mode,String cue){Bundle b=new Bundle();b.putInt("version",1);b.putString("session","scene-test");
  b.putLong("generation",1);b.putLong("sequence",++seq);b.putString("request_id","r-"+seq);b.putLong("deadline_ms",6000);
  b.putInt("op",LocalProtocol.SCENE);b.putInt("face",face);if(mode!=null)b.putString("scene_mode",mode);
  if(cue!=null)b.putString("motion_cue",cue);return b;}
 static void send(int face,String mode,String cue){check(remote.command(req(face,mode,cue),null),"scene accepted: "+mode);Handler.drain();}
 static void life(SceneActivity a,String method){try{java.lang.reflect.Method m=android.app.Activity.class.getDeclaredMethod(method);m.setAccessible(true);m.invoke(a);}catch(Exception e){throw new AssertionError(e);}}
 static SceneActivity activity() {SceneActivity a=new SceneActivity();a.setIntent(Context.launch);a.onCreate(null);life(a,"onResume");return a;}
 static String frame(SceneActivity a,long ms){SystemClock.time=ms;Canvas c=new Canvas();a.view.draw(c);return c.ops.toString();}
 static void update(SceneActivity a,int face,String mode){SystemClock.time=1000;send(face,mode,"hold");a.onNewIntent(Context.launch);}
 public static void main(String[] args) {
  LocalHardwareService provider=new LocalHardwareService();remote=(ILocalModule)provider.onBind(new Intent(LocalProtocol.HARDWARE_SERVICE));
  check(remote.open("scene-test",client),"signed session");
  // Since 2026-11-11 calibrated motion is a sanctioned capability; SerialMotor
  // must stay file-inert in this host test (no /dev/ttyS3 exists on the JVM).
  check((remote.capabilities()&LocalProtocol.CAP_MOTION)!=0,"calibrated motion capability advertised");
  check(LocalProtocol.CAP_SCENE_MODE==256&&(remote.capabilities()&256)!=0,"scene mode capability advertised");
  String mode=args[0];
  if("binder".equals(mode)){
   for(String m:new String[]{"music","speech","paused","idle"})for(String cue:new String[]{"hold","gentle_sway","turn_center","turn_left","turn_right"})send(135,m,cue);
   int before=Context.launches;
   check(!remote.command(req(104,"dance","hold"),null),"unknown mode rejected");
   Bundle invalid=req(104,null,"hold");invalid.putInt("scene_mode",1);check(!remote.command(invalid,null),"wrong field type rejected");
   check(!remote.command(req(104,"music","raw_motor"),null),"unknown cue rejected");
   check(!remote.command(req(9999,"music","hold"),null),"unknown face rejected");
   Bundle raw=req(104,"music","hold");raw.putString("packet","1234");check(!remote.command(raw,null),"raw packet rejected");
   Handler.drain();check(Context.launches==before,"reject without display side effects");
   Bundle audioMode=req(104,"music","hold");audioMode.putInt("op",LocalProtocol.PLAY);
   check(!remote.command(audioMode,null),"scene_mode cannot leak into audio op");
   Bundle nullMode=req(104,null,"hold");nullMode.putString("scene_mode",null);
   check(!remote.command(nullMode,null),"explicit null is not a legacy omission");
  }else if("legacy".equals(mode)){
   for(int face:new int[]{101,102,103,104,106,118,119,120,121,122,130,133,135,136,137,139,140,141,1003})send(face,null,"hold");
   SceneActivity a=activity();check(!frame(a,1000).equals(frame(a,1150)),"legacy speech face animates");
   update(a,135,null);check(frame(a,1000).equals(frame(a,1150)),"legacy selected face stays compatible");
   send(104,null,null);
  }else if("animation".equals(mode)){
   send(135,"music","gentle_sway");SceneActivity a=activity();
   check(!frame(a,1000).equals(frame(a,1150)),"music frames must visibly change");
   check(View.frames.size()==1,"one bounded animation callback");
   int invalidations=a.view.invalidations;
   for(int i=0;i<100;i++){View.frames.remove(0).run();check(View.frames.size()==1,"frame loop remains bounded");}
   check(a.view.invalidations==invalidations+100,"frame callbacks really invalidate");
   Runnable retired=View.frames.get(0);
   update(a,135,"speech");retired.run();check(View.frames.size()==1,"old mode callback cannot duplicate new loop");
   check(!frame(a,1000).equals(frame(a,1150)),"speech mode animates even with face135");
   update(a,1003,"paused");check(frame(a,1000).equals(frame(a,1150)),"paused overrides legacy speaking face");
   check(View.frames.isEmpty(),"paused removes callback");
   update(a,1003,"idle");check(frame(a,1000).equals(frame(a,1150)),"explicit idle overrides face1003");
   update(a,102,"music");check(!frame(a,1000).equals(frame(a,1150)),"mode chooses animation independently of face");
  }else if("lifecycle".equals(mode)){
   send(104,"music","hold");SceneActivity a=activity();Runnable late=View.frames.get(0);
   life(a,"onPause");check(View.frames.isEmpty(),"pause cancels frame task");late.run();check(View.frames.isEmpty(),"late frame cannot restart hidden view");
   life(a,"onResume");check(View.frames.size()==1,"resume has one callback");life(a,"onResume");check(View.frames.size()==1,"no duplicate callback");
   update(a,104,"speech");check(View.frames.size()==1,"mode replacement bounded");
   a.onLongClick(a.view);check(View.frames.isEmpty(),"long press cancels immediately");life(a,"onDestroy");check(View.frames.isEmpty(),"destroy cleanup");
  }else if("reset".equals(mode)){
   send(104,"music","hold");SceneActivity a=activity();client.binder.death.binderDied();Handler.drain();
   check(a.finished&&View.frames.isEmpty(),"client death stops and closes scene");
   SceneActivity late=activity();check(late.finished&&View.frames.isEmpty(),"queued launch cannot resurrect after reset");
  }else if("stale".equals(mode)){
   send(104,"music","hold");Intent old=Context.launch;send(136,"idle","hold");SceneActivity a=activity();
   String before=frame(a,1000);a.onNewIntent(old);check(before.equals(frame(a,1000))&&View.frames.isEmpty(),"late intent cannot restore music");
  }else throw new AssertionError("unknown case");
  provider.onDestroy();System.out.println("PASS "+mode);
 }
}'''


class HardwareSceneTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='hardware-scene-')
        cls.addClassCleanup(cls.temp.cleanup)
        cls.work = Path(cls.temp.name)
        sources = []
        for name, body in STUBS.items():
            file = cls.work / name
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_text(body, encoding='utf-8')
            sources.append(file)
        sources += list((ROOT / 'hardware-module/src').rglob('*.java'))
        sources += [ROOT / 'module-api/android-src/com/xiaobai/module/LocalModuleService.java',
                    ROOT / 'module-api/src/com/xiaobai/module/LocalProtocol.java',
                    ROOT / 'module-api/src/com/xiaobai/module/CommandGate.java']
        result = subprocess.run(['javac', '-encoding', 'UTF-8', '-d', str(cls.work), *map(str, sources)],
                                capture_output=True, text=True, timeout=30)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def scenario(self, name):
        result = subprocess.run(['java', '-cp', str(self.work), 'com.xiaobai.hardware.HardwareSceneHarness', name],
                                capture_output=True, text=True, timeout=10)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('PASS ' + name, result.stdout)


for case in ('binder', 'legacy', 'animation', 'lifecycle', 'reset', 'stale'):
    setattr(HardwareSceneTests, 'test_' + case, lambda self, case=case: self.scenario(case))

if __name__ == '__main__':
    unittest.main(verbosity=2)
