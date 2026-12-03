"""Real MusicActivity receives the visible mood on create and track update."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from test_player_regressions import STUBS as BASE
ROOT=Path(__file__).resolve().parents[1]
STUBS={k:v for k,v in BASE.items() if k.startswith('android/') and not k.startswith('android/media/')}
STUBS.update({
'android/os/Bundle.java':'package android.os;public class Bundle{}',
'android/view/View.java':'package android.view;public class View {public interface OnClickListener{void onClick(View v);}}',
'android/view/Window.java':'package android.view;public class Window {public static final int FEATURE_NO_TITLE=1;public void setType(int t){}public void setFlags(int a,int b){}public void addFlags(int a){}}',
'android/view/WindowManager.java':'package android.view;public class WindowManager {public static class LayoutParams{public static final int TYPE_SYSTEM_ALERT=2003,FLAG_FULLSCREEN=1,FLAG_KEEP_SCREEN_ON=2;}}',
'android/app/Activity.java':'''package android.app;public class Activity extends android.content.Context{
 private android.content.Intent intent=new android.content.Intent("initial");protected void onCreate(android.os.Bundle b){}protected void onNewIntent(android.content.Intent i){}protected void onDestroy(){}
 public android.content.Intent getIntent(){return intent;}public void setIntent(android.content.Intent i){intent=i;}public void requestWindowFeature(int x){}public android.view.Window getWindow(){return new android.view.Window();}public void setContentView(android.view.View v){}public void finish(){}
}''',
'com/xiaobai/player/PlayerService.java':'package com.xiaobai.player;public class PlayerService {public static final String ACTION_STOP="stop";}',
'com/xiaobai/player/VisualizerView.java':'''package com.xiaobai.player;public class VisualizerView extends android.view.View{public static int face;public static String title;public static boolean stopped;
 public VisualizerView(android.content.Context c){}public void setTitle(String t){title=t;}public void setEmotion(int f){face=f;}public void setOnClickListener(android.view.View.OnClickListener l){}public void stopAnimation(){stopped=true;}}
''',
'com/xiaobai/player/MoodActivityHarness.java':'''package com.xiaobai.player;public class MoodActivityHarness extends MusicActivity {
 public static void main(String[] args){MoodActivityHarness a=new MoodActivityHarness();a.setIntent(new android.content.Intent("play").putExtra("title","离别").putExtra("emotion",121));a.onCreate(null);
 if(VisualizerView.face!=121)throw new AssertionError("real music overlay must draw selected native SAD face on create");
 a.onNewIntent(new android.content.Intent("play").putExtra("title","甜蜜").putExtra("emotion",135));if(VisualizerView.face!=135)throw new AssertionError("track update must change visible HEARTBEAT face");
 a.onDestroy();if(!VisualizerView.stopped)throw new AssertionError("destroy must stop face and visualizer animation");System.out.println("PASS mood UI");}}
'''})
# The activity boundary does not use audio; Context's AudioManager type remains a harmless stub.
STUBS['android/media/AudioManager.java']=BASE['android/media/AudioManager.java']
class MusicEmotionUiRegression(unittest.TestCase):
 def test_activity_applies_and_updates_visible_native_face(self):
  with tempfile.TemporaryDirectory(prefix='xiaobai-mood-ui-',dir=os.environ.get('TMPDIR','/root/.hermes/cache/scratch')) as d:
   sources=[]
   for n,c in STUBS.items():
    p=Path(d)/n;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(c);sources.append(str(p))
   sources.append(str(ROOT/'player/src/com/xiaobai/player/MusicActivity.java'))
   r=subprocess.run(['javac','-encoding','UTF-8','-d',d,*sources],capture_output=True,text=True,timeout=20);self.assertEqual(0,r.returncode,r.stderr)
   r=subprocess.run(['java','-cp',d,'com.xiaobai.player.MoodActivityHarness'],capture_output=True,text=True,timeout=5);self.assertEqual(0,r.returncode,r.stdout+r.stderr)
if __name__=='__main__':unittest.main(verbosity=2)
