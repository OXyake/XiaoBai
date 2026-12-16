"""Reuse original face-home assertions with current Android framework fixtures."""
import unittest
import test_face_home as home
import test_voice_attention_hardware as display

# Only framework doubles are extended; production and assertions stay intact.
home.STUBS['android/os/SystemClock.java'] = display.STUBS['android/os/SystemClock.java']
home.STUBS['android/os/Bundle.java'] = display.STUBS['android/os/Bundle.java']
if 'setAction(String' not in home.STUBS['android/content/Intent.java']:
    home.STUBS['android/content/Intent.java'] = home.STUBS['android/content/Intent.java'].replace(
        'public String getAction(){return action;}',
        'public String getAction(){return action;}public Intent setAction(String a){action=a;return this;}')
home.STUBS['com/xiaobai/core/AndroidSteward.java'] = 'package com.xiaobai.core;public class AndroidSteward {public static final String RECOVER="recover";}'

# Installed boot now recovers alarms even with listening off, without launching UI.
assert home.HARNESS.count('off.starts==0&&off.services==0') == 1
home.HARNESS = home.HARNESS.replace('off.starts==0&&off.services==0', 'off.starts==0&&off.services==1&&!off.enabled')

class AttentionFaceHomeTests(home.FaceHomeTests):
    pass

# Avoid discovering the imported base a second time.
if __name__ == '__main__': unittest.main(verbosity=2)
