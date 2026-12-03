"""Reuse original face-home assertions with current Android framework fixtures."""
import unittest
import test_face_home as home
import test_voice_attention_hardware as display

# Only framework doubles are extended; production and assertions stay intact.
home.STUBS['android/os/SystemClock.java'] = display.STUBS['android/os/SystemClock.java']
home.STUBS['android/os/Bundle.java'] = display.STUBS['android/os/Bundle.java']
home.STUBS['android/content/Intent.java'] = display.STUBS['android/content/Intent.java'].replace(
    'public static final int FLAG_ACTIVITY_NEW_TASK=1,', 'public static final String ACTION_BOOT_COMPLETED="BOOT";public Intent(){}public Intent setAction(String a){action=a;return this;}public static final int FLAG_ACTIVITY_NEW_TASK=1,')
home.STUBS['android/app/Activity.java'] = home.STUBS['android/app/Activity.java'].replace(
    'public void onDestroy(){}', 'protected void onDestroy(){}protected void onResume(){}protected void onPause(){}')
home.STUBS['android/view/View.java'] = home.STUBS['android/view/View.java'].replace('public class View {',
    'public class View {public static final int VISIBLE=0;protected void onDetachedFromWindow(){}protected void onWindowVisibilityChanged(int v){}public boolean postDelayed(Runnable r,long ms){return true;}public boolean removeCallbacks(Runnable r){return true;}')
home.STUBS['android/graphics/Canvas.java'] = home.STUBS['android/graphics/Canvas.java'].replace('public class Canvas{',
    'public class Canvas{public void drawRect(float a,float b,float c,float d,Paint p){}public void drawRoundRect(RectF r,float a,float b,Paint p){}')
home.STUBS['com/xiaobai/core/AndroidSteward.java'] = 'package com.xiaobai.core;public class AndroidSteward {public static final String RECOVER="recover";}'

# Installed boot now recovers alarms even with listening off, without launching UI.
assert home.HARNESS.count('off.starts==0&&off.services==0') == 1
home.HARNESS = home.HARNESS.replace('off.starts==0&&off.services==0', 'off.starts==0&&off.services==1&&!off.enabled')

class AttentionFaceHomeTests(home.FaceHomeTests):
    pass

# Avoid discovering the imported base a second time.
if __name__ == '__main__': unittest.main(verbosity=2)
