"""Factory face thumbnails use fixed resource names and bounded decode memory."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
ROOT=Path(__file__).resolve().parents[1]
STUBS={
'android/content/Context.java':'''package android.content;public class Context {
 public static final int CONTEXT_IGNORE_SECURITY=2;public static boolean missing=false;public android.content.res.Resources getResources(){return new android.content.res.Resources();}
 public Context createPackageContext(String p,int f)throws Exception{if(!"com.gowild.gif".equals(p))throw new AssertionError("fixed factory package only");if(missing)throw new Exception("absent");return this;}}
''',
'android/content/res/Resources.java':'''package android.content.res;public class Resources {
 public static String last="";public int getIdentifier(String n,String t,String p){last=n;if(!"drawable".equals(t)||!"com.gowild.gif".equals(p))throw new AssertionError("fixed drawable lookup only");return 1;}}
''',
'android/graphics/Bitmap.java':'''package android.graphics;public class Bitmap{public static int recycled=0;public boolean isRecycled(){return false;}public void recycle(){recycled++;}}''',
'android/graphics/BitmapFactory.java':'''package android.graphics;public class BitmapFactory{public static int decodes=0;public static class Options{public int inSampleSize;public boolean inScaled;}public static Bitmap decodeResource(android.content.res.Resources r,int id,Options o){if(o.inSampleSize!=4)throw new AssertionError("factory full-screen frames must be downsampled 4x");decodes++;return new Bitmap();}}''',
'android/graphics/Paint.java':'package android.graphics;public class Paint{public static final int ANTI_ALIAS_FLAG=1,FILTER_BITMAP_FLAG=2;public Paint(int n){}public void setAlpha(int n){}}',
'android/graphics/Rect.java':'package android.graphics;public class Rect{}',
'android/graphics/RectF.java':'package android.graphics;public class RectF{public float left,top,right,bottom;public RectF(){}public RectF(float a,float b,float c,float d){set(a,b,c,d);}public void set(float a,float b,float c,float d){left=a;top=b;right=c;bottom=d;}public float centerX(){return (left+right)/2;}public float centerY(){return (top+bottom)/2;}}',
'android/graphics/Canvas.java':'''package android.graphics;public class Canvas{public static int draws=0;public void save(){}public void restore(){}public void scale(float x,float y,float a,float b){}public void drawBitmap(Bitmap b,Rect s,RectF d,Paint p){draws++;}}''',
'FactoryMoodHarness.java':r'''import android.content.*;import android.graphics.*;import java.lang.reflect.*;
public class FactoryMoodHarness{
 public static void main(String[] args)throws Exception{
  Class<?> cl;try{cl=Class.forName("com.xiaobai.player.FactoryMoodIcon");}catch(ClassNotFoundException e){throw new AssertionError("visible factory mood renderer is missing");}
  Object icon=cl.getConstructor(Context.class).newInstance(new Context());Method set=cl.getMethod("setFace",int.class);Method draw=cl.getMethod("draw",Canvas.class,float.class,float.class,float.class,float.class,long.class);Method close=cl.getMethod("close");
  set.invoke(icon,121);if(!android.content.res.Resources.last.equals("sad_6"))throw new AssertionError("SAD must use verified factory sad frame");
  int decodes=BitmapFactory.decodes;for(int n=0;n<100;n++)set.invoke(icon,121);if(BitmapFactory.decodes!=decodes)throw new AssertionError("same title mood must not repeatedly allocate bitmaps");
  draw.invoke(icon,new Canvas(),1f,1f,160f,96f,1L);if(Canvas.draws!=1)throw new AssertionError("loaded original eye pixels must reach music canvas");
  set.invoke(icon,135);if(!android.content.res.Resources.last.equals("leftheart"))throw new AssertionError("HEARTBEAT must use verified original heart asset");
  draw.invoke(icon,new Canvas(),1f,1f,160f,96f,100L);if(Canvas.draws!=3)throw new AssertionError("heartbeat must render both native eyes");
  close.invoke(icon);if(Bitmap.recycled<2)throw new AssertionError("changing/destroying music mood must release bitmap memory");
  Context.missing=true;Object absent=cl.getConstructor(Context.class).newInstance(new Context());set.invoke(absent,100000);draw.invoke(absent,new Canvas(),0f,0f,160f,96f,0L);close.invoke(absent);
  System.out.println("PASS factory mood renderer");
 }
}'''
}
class FactoryMoodRegression(unittest.TestCase):
 def test_native_thumbnail_binding_memory_and_missing_package(self):
  with tempfile.TemporaryDirectory(prefix='xiaobai-native-mood-',dir=os.environ.get('TMPDIR','/root/.hermes/cache/scratch')) as d:
   src=[]
   for n,c in STUBS.items():
    p=Path(d)/n;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(c);src.append(str(p))
   source=ROOT/'player/src/com/xiaobai/player/FactoryMoodIcon.java'
   if source.exists():src.append(str(source))
   r=subprocess.run(['javac','-d',d,*src],capture_output=True,text=True,timeout=20);self.assertEqual(0,r.returncode,r.stderr)
   r=subprocess.run(['java','-cp',d,'FactoryMoodHarness'],capture_output=True,text=True,timeout=5);self.assertEqual(0,r.returncode,r.stdout+r.stderr)
if __name__=='__main__':unittest.main(verbosity=2)
