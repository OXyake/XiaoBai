"""Core/module architecture and frozen local-only hardware boundary."""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
A = '{http://schemas.android.com/apk/res/android}'


class CoreModuleTests(unittest.TestCase):
    def test_core_delegates_playback_and_hardware_without_implementation_binding(self):
        source = (ROOT / 'offline-core/src/com/xiaobai/core/CoreService.java').read_text()
        self.assertFalse((ROOT / 'offline-core/src/com/xiaobai/core/LocalSpeech.java').exists(),
                         'vendor speech implementation must live only in the audio provider')
        self.assertIn('ModuleClient', source, 'core still owns playback implementation')
        self.assertIn('LocalProtocol.AUDIO_SERVICE', source)
        self.assertIn('LocalProtocol.HARDWARE_SERVICE', source)
        self.assertIn('ParcelFileDescriptor', source, 'private audio must cross processes as read-only descriptors')
        for dependency in ('MediaPlayer', 'LocalSpeech', 'com.xiaobai.player', 'com.gowild',
                           'setStreamVolume', 'face_gif', '/dev/tty'):
            self.assertNotIn(dependency, source, dependency)
        manifest = ET.parse(ROOT / 'offline-core/AndroidManifest.xml').getroot()
        self.assertTrue(any(p.get(A+'name') == 'com.xiaobai.permission.LOCAL_MODULE'
                            for p in manifest.findall('uses-permission')))
        self.assertFalse(any(p.get(A+'name') == 'android.permission.MODIFY_AUDIO_SETTINGS'
                             for p in manifest.findall('uses-permission')))

    def test_hardware_provider_has_internal_display_and_single_owner_motor(self):
        folder = ROOT / 'hardware-module/src/com/xiaobai/hardware'
        for name in ('LocalHardwareService.java', 'SceneActivity.java', 'SerialMotor.java'):
            self.assertTrue((folder / name).is_file(), 'hardware local API missing: ' + name)
        source = '\n'.join(p.read_text() for p in folder.glob('*.java'))
        # Vendor namespaces, raw vendor intents and shell execution stay forbidden.
        for forbidden in ('com.gowild', 'face_gif', 'set_mark', 'java.net.', 'Runtime.getRuntime', 'ProcessBuilder'):
            self.assertNotIn(forbidden, source, forbidden)
        # Exactly one sanctioned serial node; every other tty path stays forbidden.
        self.assertEqual(source.count('/dev/ttyS3'), 1, 'serial node must appear once')
        self.assertNotIn('/dev/ttyS0', source)
        self.assertNotIn('/dev/ttyS2', source)
        self.assertNotIn('/dev/ttyUSB', source)
        stripped = source.replace('/dev/ttyS3', '')
        self.assertNotIn('/dev/tty', stripped, 'no other tty path may be used')
        service = (folder / 'LocalHardwareService.java').read_text()
        self.assertIn('LocalProtocol.CAP_FACE', service)
        # Calibrated motion is sanctioned since 2026-11-11 (user request); it
        # must stay inside SerialMotor as the single owner, never in core.
        self.assertIn('LocalProtocol.CAP_MOTION', service)
        self.assertIn('class SerialMotor', (folder / 'SerialMotor.java').read_text())
        manifest = ET.parse(ROOT / 'hardware-module/AndroidManifest.xml').getroot()
        self.assertEqual(manifest.find('application/service').get(A+'permission'), 'com.xiaobai.permission.LOCAL_MODULE')
        self.assertEqual(manifest.find('application/activity').get(A+'exported'), 'false')


if __name__ == '__main__':
    unittest.main(verbosity=2)
