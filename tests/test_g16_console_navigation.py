"""Run the production CoreActivity against recording Android/UI doubles, without a device."""
from pathlib import Path
import subprocess
import tempfile
import unittest

from test_face_home import STUBS as FACE_STUBS

ROOT = Path(__file__).resolve().parents[1]
ACTIVITY = ROOT / 'offline-core/src/com/xiaobai/core/CoreActivity.java'

INTENT = '''package android.content;
import java.util.HashMap;
public class Intent {
 public static final int FLAG_ACTIVITY_NEW_TASK=0x10000000, FLAG_ACTIVITY_REORDER_TO_FRONT=0x20000;
 public String pkg, cls; private final HashMap<String,Object> extras=new HashMap<>();
 public Intent(){} public Intent(Context c,Class<?> type){}
 public Intent setClassName(String p,String c){pkg=p;cls=c;return this;} public Intent setFlags(int f){return this;}
 public Intent putExtra(String k,boolean v){extras.put(k,v);return this;}
 public Intent putExtra(String k,int v){extras.put(k,v);return this;}
 public Intent putExtra(String k,String v){extras.put(k,v);return this;}
 public boolean getBooleanExtra(String k,boolean d){return extras.containsKey(k)?(Boolean)extras.get(k):d;}
 public int getIntExtra(String k,int d){return extras.containsKey(k)?(Integer)extras.get(k):d;}
 public String getStringExtra(String k){return (String)extras.get(k);}
}'''

CONTEXT = '''package android.content;
public class Context {
 public static final int BIND_AUTO_CREATE=1;
 public boolean displayAvailable; public int launches,services,binds; public Intent lastLaunch;
 public void startActivity(Intent i){launches++;lastLaunch=i;if(!displayAvailable)throw new IllegalStateException("no display module");}
 public ComponentName startService(Intent i){services++;return null;}
 public boolean bindService(Intent i,ServiceConnection c,int flags){binds++;return true;}
 public void unbindService(ServiceConnection c){}
}'''

HARNESS = '''package com.xiaobai.core;
import android.content.Intent;
import android.view.View;
import android.widget.*;
public class ConsoleNavigation {
 static void check(boolean ok,String reason){if(!ok)throw new AssertionError(reason);}
 static View button(View v,int id){
   if(v.getId()==id)return v;
   if(v instanceof ScrollView)return button(((ScrollView)v).getChildAt(0),id);
   if(v instanceof LinearLayout)for(View child:((LinearLayout)v).children){View b=button(child,id);if(b!=null)return b;}
   return null;
 }
 public static void main(String[] args){
   String exit=args[0]; boolean available=Boolean.parseBoolean(args[1]);
   CoreActivity a=new CoreActivity(); CoreService s=new CoreService(); a.displayAvailable=available;
   if(!exit.equals("ordinary"))a.setIntent(new Intent().putExtra("console",true));
   a.onCreate(null); a.onServiceConnected(null,new CoreService.LocalBinder(s));
   if(!exit.equals("ordinary")){
     check(a.content instanceof ScrollView && a.launches==0 && !a.finished,"explicit console did not open settings");
     check(button(a.content,5).enabled,"weather settings unavailable");
     if(exit.equals("button")){View back=button(a.content,4);back.click.onClick(back);}
     else if(exit.equals("back"))a.onBackPressed();
     else if(exit.equals("stop"))a.onStop();
     else throw new AssertionError(exit);
   }
   check(a.launches==1,exit+": expected one face handoff, got "+a.launches);
   Intent out=a.lastLaunch;
   check("com.xiaobai.hardware".equals(out.pkg) && "com.xiaobai.hardware.SceneActivity".equals(out.cls)
       && out.getIntExtra("face",-1)==102 && "idle".equals(out.getStringExtra("scene_mode")),"not the quiet idle face");
   if(available)check(a.finished,"display took over but console did not finish");
   else check(!a.finished && a.content.getClass().getSimpleName().equals("HomeFace") && a.content.keep,"no fallback face");
   a.onStop(); check(a.launches==1,"stopping after exit relaunched the display");
   check(a.superStops==(exit.equals("stop")?2:1),"onStop skipped its superclass");
   check(a.services==1 && a.binds==1 && s.changes==0 && s.stops==0 && s.texts==0,"navigation changed service state");
 }
}'''


class ConsoleNavigationTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        temp = tempfile.TemporaryDirectory(prefix='g16-console-')
        cls.addClassCleanup(temp.cleanup)
        cls.work = Path(temp.name)
        stubs = dict(FACE_STUBS)
        stubs['android/app/Activity.java'] = stubs['android/app/Activity.java'].replace(
            'protected void onStop(){}', 'public int superStops; protected void onStop(){superStops++;}')
        stubs.update({'android/content/Context.java': CONTEXT, 'android/content/Intent.java': INTENT,
                      'com/xiaobai/core/ConsoleNavigation.java': HARNESS})
        sources = [ACTIVITY]
        for name, body in stubs.items():
            path = cls.work / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(body, encoding='utf-8')
            sources.append(path)
        subprocess.run(['javac', '--release', '8', '-Xlint:-options', '-encoding', 'UTF-8', '-d', str(cls.work),
                        *map(str, sources)], check=True, timeout=30)

    def run_exit(self, exit_path):
        for available in ('true', 'false'):
            with self.subTest(exit=exit_path, display_available=available):
                run = subprocess.run(['java', '-cp', str(self.work), 'com.xiaobai.core.ConsoleNavigation',
                                      exit_path, available], capture_output=True, text=True, timeout=10)
                self.assertEqual(0, run.returncode, run.stdout + run.stderr)

    def test_console_return_button(self): self.run_exit('button')
    def test_console_back(self): self.run_exit('back')
    def test_console_stop(self): self.run_exit('stop')
    def test_ordinary_launch(self): self.run_exit('ordinary')


if __name__ == '__main__': unittest.main()
