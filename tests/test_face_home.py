"""Real Activity/boot code with small Android UI doubles; no device operations."""
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
STUBS = {
'android/content/Context.java': '''package android.content; public class Context {
 public static final int BIND_AUTO_CREATE=1,MODE_PRIVATE=0; public static final String POWER_SERVICE="power"; public int starts,services; public boolean enabled;
 public Intent startService(Intent i){services++;return i;} public void startActivity(Intent i){if(i!=null&&i.component!=null&&i.component.contains("hardware.SceneActivity"))throw new IllegalStateException("no display module");starts++;}
 public boolean bindService(Intent i,ServiceConnection c,int f){return true;} public void unbindService(ServiceConnection c){}
 public SharedPreferences getSharedPreferences(String s,int m){return new SharedPreferences(enabled);}
 public Object getSystemService(String k){return null;}
 public Intent registerReceiver(BroadcastReceiver r,IntentFilter f){return null;}
 public void unregisterReceiver(BroadcastReceiver r){}
}''',
'android/content/SharedPreferences.java': 'package android.content; public class SharedPreferences {boolean b;public SharedPreferences(boolean b){this.b=b;}public boolean getBoolean(String k,boolean d){return b;}}',
'android/content/BroadcastReceiver.java': 'package android.content; public abstract class BroadcastReceiver {public abstract void onReceive(Context c,Intent i);}',
'android/content/Intent.java': '''package android.content; public class Intent {
 public static final int FLAG_ACTIVITY_NEW_TASK=1,FLAG_ACTIVITY_SINGLE_TOP=2,FLAG_ACTIVITY_CLEAR_TOP=4,FLAG_ACTIVITY_REORDER_TO_FRONT=8; public static final String ACTION_BOOT_COMPLETED="BOOT";
 String action; int face=102; String component; public Intent(){} public Intent(Context c,Class<?> t){} public Intent(String a){action=a;}
 public String getAction(){return action;} public Intent addFlags(int f){return this;}public void putExtra(String s,int i){face=i;}
 public void putExtra(String s,long v){}public void putExtra(String s,boolean v){}public void putExtra(String s,String v){}
 public Intent setClassName(String p,String c){component=c;return this;}public Intent setFlags(int f){return this;}
 public boolean hasExtra(String s){return false;}public long getLongExtra(String s,long d){return d;}
 public boolean getBooleanExtra(String s,boolean d){return d;}
 public String getStringExtra(String s){return null;}
 public int getIntExtra(String s,int d){return face;}
}''',
'android/content/IntentFilter.java': 'package android.content; public class IntentFilter {public IntentFilter(String a){}}',
'android/view/WindowManager.java': 'package android.view; public class WindowManager {public static class LayoutParams{public static final float BRIGHTNESS_OVERRIDE_NONE=-1.0f;public float screenBrightness=-1.0f;}}',
'android/view/Window.java': 'package android.view; public class Window {private final WindowManager.LayoutParams lp=new WindowManager.LayoutParams();public WindowManager.LayoutParams getAttributes(){return lp;}public void setAttributes(WindowManager.LayoutParams a){}}',
'android/os/PowerManager.java': '''package android.os; public class PowerManager {
 public static final int FULL_WAKE_LOCK=26,ACQUIRE_CAUSES_WAKEUP=0x10000000;
 public boolean screenOn=false;
 public boolean isScreenOn(){return screenOn;}
 public WakeLock newWakeLock(int flags,String tag){return new WakeLock();}
 public static class WakeLock {private boolean held;public void acquire(long ms){held=true;}public boolean isHeld(){return held;}public void release(){held=false;}}
}''',
'android/content/ComponentName.java': 'package android.content; public class ComponentName {}',
'android/content/ServiceConnection.java': 'package android.content; import android.os.IBinder; public interface ServiceConnection {void onServiceConnected(ComponentName n,IBinder b);void onServiceDisconnected(ComponentName n);}',
'android/os/IBinder.java': 'package android.os; public interface IBinder {}',
'android/os/Bundle.java': 'package android.os; public class Bundle {}',
'android/os/SystemClock.java': 'package android.os; public class SystemClock {public static long now=1000;public static long elapsedRealtime(){return now;}public static long uptimeMillis(){return now;}}',
'android/app/Activity.java': '''package android.app; import android.content.*; import android.os.*;import android.view.*;
 public class Activity extends Context {public View content;public boolean finished;Intent intent=new Intent();
 public void onCreate(Bundle b){}public void onNewIntent(Intent i){}protected void onDestroy(){}protected void onStop(){}protected void onResume(){}protected void onPause(){}
 public void onBackPressed(){finished=true;}public void finish(){finished=true;}public void setContentView(View v){content=v;}
 public void overridePendingTransition(int a,int b){}
 private final Window window=new Window();public Window getWindow(){return window;}
 public Intent getIntent(){return intent;}public void setIntent(Intent i){intent=i;}
}''',
'android/view/View.java': '''package android.view; import android.content.Context;import android.graphics.Canvas;
 public class View {public interface OnClickListener{void onClick(View v);}public interface OnLongClickListener{boolean onLongClick(View v);}public static final int VISIBLE=0;
 public OnClickListener click;public OnLongClickListener longClick;public boolean keep,enabled=true;public String description;int id;
 public View(Context c){}public void setOnClickListener(OnClickListener l){click=l;}public void setOnLongClickListener(OnLongClickListener l){longClick=l;}
 public void setContentDescription(String s){description=s;}public void setKeepScreenOn(boolean b){keep=b;}public void setId(int i){id=i;}public int getId(){return id;}
 public void setEnabled(boolean b){enabled=b;}public void invalidate(){}protected void onDraw(Canvas c){}public void draw(Canvas c){onDraw(c);}
 public int getWidth(){return 800;}public int getHeight(){return 480;}public Object getWindowToken(){return null;}
 public boolean postDelayed(Runnable r,long ms){return true;}public boolean removeCallbacks(Runnable r){return true;}public void postInvalidateDelayed(long ms){}
 protected void onAttachedToWindow(){}protected void onDetachedFromWindow(){}protected void onWindowVisibilityChanged(int v){}
}''',
'android/view/Gravity.java': 'package android.view;public class Gravity {public static final int CENTER=1;}',
'android/widget/TextView.java': 'package android.widget;import android.view.View;import android.content.Context;public class TextView extends View {public String text;public TextView(Context c){super(c);}public void setText(String s){text=s;}public void setTextSize(int i){}public CharSequence getText(){return text==null?"":text;}}',
'android/widget/Button.java': 'package android.widget;import android.content.Context;public class Button extends TextView {public Button(Context c){super(c);}}',
'android/widget/ScrollView.java': 'package android.widget;import android.content.Context;import android.view.View;public class ScrollView extends View {public View child;public ScrollView(Context c){super(c);}public void addView(View v){child=v;}public View getChildAt(int i){return child;}}',
'android/widget/EditText.java': 'package android.widget;import android.content.Context;public class EditText extends TextView {public EditText(Context c){super(c);}public void setSingleLine(boolean b){}public void setHint(String s){}}',
'android/widget/LinearLayout.java': '''package android.widget;import android.content.Context;import android.view.View;import java.util.*;
 public class LinearLayout extends View {public static final int VERTICAL=1;public List<View> children=new ArrayList<View>();public LinearLayout(Context c){super(c);}
 public static class LayoutParams{public LayoutParams(int a,int b){}}public void setOrientation(int i){}public void setGravity(int i){}public void setPadding(int a,int b,int c,int d){}
 public void addView(View v){children.add(v);}public void addView(View v,LayoutParams p){children.add(v);}
}''',
'android/graphics/Color.java': 'package android.graphics;public class Color{public static final int BLACK=0,CYAN=1,MAGENTA=2;public static int rgb(int r,int g,int b){return (r<<16)|(g<<8)|b;}}',
'android/graphics/Paint.java': '''package android.graphics;public class Paint{public static final int ANTI_ALIAS_FLAG=1;public enum Style{STROKE,FILL}public enum Cap{ROUND,BUTT}
 public Paint(int i){}public void setColor(int i){}public void setStrokeWidth(float f){}public void setStrokeCap(Cap c){}public void setStyle(Style s){}
 public void setAlpha(int a){}public int getAlpha(){return 255;}}''',
'android/graphics/RectF.java': 'package android.graphics;public class RectF{public RectF(){}public RectF(float a,float b,float c,float d){}public void set(float a,float b,float c,float d){}}',
'android/graphics/Path.java': '''package android.graphics;public class Path{public void reset(){}public void moveTo(float x,float y){}public void lineTo(float x,float y){}public void quadTo(float a,float b,float c,float d){}public void close(){}}''',
'android/graphics/Canvas.java': '''package android.graphics;public class Canvas{public int arcs,ovals;public void drawColor(int c){}public void drawArc(RectF r,float a,float b,boolean c,Paint p){arcs++;}public void drawOval(RectF r,Paint p){ovals++;}public void drawCircle(float a,float b,float c,Paint p){}public void drawRect(float a,float b,float c,float d,Paint p){}public void drawRoundRect(RectF r,float a,float b,Paint p){}public void drawPath(Path x,Paint p){}public void drawLine(float a,float b,float c,float d,Paint p){}}''',
'android/util/Log.java':'package android.util;public class Log{public static int i(String a,String b){return 0;}}',
'com/xiaobai/core/AndroidSteward.java': 'package com.xiaobai.core;public class AndroidSteward {public static final String RECOVER="recover";}',
'com/xiaobai/core/CoreService.java': '''package com.xiaobai.core;import android.os.IBinder;public class CoreService{
 public interface Observer{void status(String s);}public static class LocalBinder implements IBinder{final CoreService s;LocalBinder(CoreService s){this.s=s;}CoreService service(){return s;}}
 static void consoleVisible(Object owner,boolean visible){} boolean enabled=true;int changes,stops,texts;Observer observer;void observe(Observer o){observer=o;o.status("fixture status");}void clearObserver(Observer o){if(observer==o)observer=null;}
 boolean listening(){return enabled;}void setListening(boolean b){enabled=b;changes++;}void physicalStop(){stops++;}void text(String s){texts++;}
 static class WeatherSettings {String city="",timezone="Asia/Shanghai";boolean coordinates,malformed;}
 static class WeatherSettingsResult {WeatherSettings settings=new WeatherSettings();boolean accepted,persisted;String message="";}
 WeatherSettings weatherSettings(){return new WeatherSettings();}
 boolean networkWeatherEnabled(){return false;}
 WeatherSettingsResult setNetworkWeather(boolean b){return new WeatherSettingsResult();}
 WeatherSettingsResult saveWeatherSettings(String c,String z){return new WeatherSettingsResult();}
 WeatherSettingsResult clearWeatherSettings(){return new WeatherSettingsResult();}
}'''
}
HARNESS = '''package com.xiaobai.core;
import android.view.*;import android.widget.*;import android.content.*;import android.graphics.*;import java.lang.reflect.*;
public class FaceHomeHarness {
 static void check(boolean b,String m){if(!b)throw new AssertionError(m);}
 static View panel(View v){return v instanceof ScrollView?((ScrollView)v).getChildAt(0):v;}
 static View button(View v,int id){v=panel(v);if(v.getId()==id)return v;if(v instanceof LinearLayout)for(View c:((LinearLayout)v).children){View f=button(c,id);if(f!=null)return f;}return null;}
 static void face(CoreActivity a){check(a.content.getClass().getSimpleName().equals("HomeFace"),"default face");check(a.content.keep,"screen on");}
 public static void main(String[]args)throws Exception{
 CoreActivity a=new CoreActivity();CoreService s=new CoreService();a.onCreate(null);face(a);
 a.onServiceConnected(null,new CoreService.LocalBinder(s));check(s.changes==0&&s.stops==0&&s.texts==0,"quiet startup");
 String c=args[0];
 if(c.equals("draw")){Canvas cv=new Canvas();Method m=a.content.getClass().getDeclaredMethod("onDraw",Canvas.class);m.setAccessible(true);m.invoke(a.content,cv);check(cv.arcs==3,"two eyes and mouth");}
 if(c.equals("controls")||c.equals("return")||c.equals("stop")||c.equals("disconnect")||c.equals("background")){
 check(a.onLongClick(a.content),"consume long press");check(panel(a.content) instanceof LinearLayout,"explicit console");check(s.changes==0&&s.stops==0,"long press quiet");
 if(c.equals("controls")){a.onClick(button(a.content,1));check(!s.enabled&&s.changes==1,"explicit listen");a.onClick(button(a.content,3));check(s.texts==1,"explicit text");}
 if(c.equals("return")){a.onClick(button(a.content,4));face(a);a.onLongClick(a.content);a.onBackPressed();face(a);check(!a.finished,"back stays face");}
 if(c.equals("stop")){a.onClick(button(a.content,2));check(s.stops==1,"stop console");a.onBackPressed();a.onClick(a.content);check(s.stops==2,"stop face");}
 if(c.equals("disconnect")){a.onServiceDisconnected(null);check(!button(a.content,1).enabled,"disable listening button");a.onClick(button(a.content,4));face(a);a.onClick(a.content);}
 if(c.equals("background")){a.onStop();face(a);}
 }
 if(c.equals("status")){a.status("new status");face(a);}
 if(c.equals("destroy")){a.onDestroy();check(s.observer==null,"observer released");}
 if(c.equals("boot")){CoreBootReceiver b=new CoreBootReceiver();Context off=new Context();b.onReceive(off,new Intent(Intent.ACTION_BOOT_COMPLETED));check(off.starts==0&&off.services==0,"off preference");Context on=new Context();on.enabled=true;b.onReceive(on,new Intent("OTHER"));check(on.starts==0,"action filter");b.onReceive(on,new Intent(Intent.ACTION_BOOT_COMPLETED));check(on.starts==1&&on.services==1&&on.enabled,"quiet home boot");}
 if(c.equals("hardware")){com.xiaobai.hardware.SceneActivity h=new com.xiaobai.hardware.SceneActivity();h.onCreate(null);check(h.content.keep&&h.content.longClick!=null,"hardware exit accessible");check(h.onLongClick(h.content)&&h.starts==1&&!h.finished,"long press hands off to local console");}
 check(s.texts==0||c.equals("controls"),"no implicit text");System.out.println("PASS "+c);
 }
}'''

class FaceHomeTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='xiaobai-face-home-')
        cls.base = Path(cls.temp.name)
        for name, content in STUBS.items():
            p = cls.base / name; p.parent.mkdir(parents=True, exist_ok=True); p.write_text(content)
        p = cls.base/'com/xiaobai/core/FaceHomeHarness.java'; p.write_text(HARNESS)
        sources = list(cls.base.rglob('*.java')) + [ROOT/p for p in (
            'offline-core/src/com/xiaobai/core/CoreActivity.java',
            'offline-core/src/com/xiaobai/core/CoreBootReceiver.java',
            'hardware-module/src/com/xiaobai/hardware/SceneActivity.java',
            'module-api/src/com/xiaobai/module/LocalProtocol.java')]
        proc = subprocess.run(['javac','-encoding','UTF-8','-d',str(cls.base),*map(str,sources)],capture_output=True,text=True)
        if proc.returncode: raise AssertionError(proc.stdout+proc.stderr)
    @classmethod
    def tearDownClass(cls): cls.temp.cleanup()
    def run_case(self, case):
        p = subprocess.run(['java','-cp',str(self.base),'com.xiaobai.core.FaceHomeHarness',case],capture_output=True,text=True,timeout=10)
        self.assertEqual(p.returncode,0,p.stdout+p.stderr)
        self.assertIn('PASS '+case,p.stdout)

for case in ('draw','controls','return','stop','disconnect','background','status','destroy','boot','hardware'):
    def test(self, case=case): self.run_case(case)
    setattr(FaceHomeTests,'test_'+case,test)

if __name__=='__main__': unittest.main(verbosity=2)
