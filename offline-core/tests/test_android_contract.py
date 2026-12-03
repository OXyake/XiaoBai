"""Actual APK/Android boundary tests; host-only unless explicitly run elsewhere."""
from pathlib import Path
import subprocess
import unittest
import xml.etree.ElementTree as ET

ROOT=Path(__file__).resolve().parents[1]
SDK=Path('/opt/android-sdk')
SCRATCH=Path('/root/.hermes/cache/scratch/xiaobai-offline-android-tests')
A='{http://schemas.android.com/apk/res/android}'

class AndroidContract(unittest.TestCase):
    def test_manifest_has_no_network_motor_or_unprotected_commands(self):
        path=ROOT/'AndroidManifest.xml'
        self.assertTrue(path.is_file(),'offline standalone manifest missing')
        root=ET.parse(path).getroot()
        self.assertEqual(root.get('package'),'com.xiaobai.core')
        permissions={p.get(A+'name') for p in root.findall('uses-permission')}
        self.assertNotIn('android.permission.INTERNET',permissions)
        self.assertNotIn('android.permission.ACCESS_NETWORK_STATE',permissions)
        self.assertIn('android.permission.RECORD_AUDIO',permissions)
        for component in root.find('application'):
            if component.tag in ('service','receiver','activity'):
                name=component.get(A+'name')
                if name not in ('.CoreActivity','.CoreBootReceiver'):
                    self.assertEqual(component.get(A+'exported'),'false',name)
        boot=root.find("application/receiver[@"+A+"name='.CoreBootReceiver']")
        self.assertEqual(boot.get(A+'permission'),'android.permission.RECEIVE_BOOT_COMPLETED')

    def test_real_sdk19_classes_compile_and_exclude_host_cloud_motor(self):
        for name in ('CoreService.java','CoreActivity.java','CoreBootReceiver.java','MicCapture.java'):
            self.assertTrue((ROOT/'src/com/xiaobai/core'/name).is_file(),'missing Android integration: '+name)
        self.assertFalse((ROOT/'src/com/xiaobai/core/LocalSpeech.java').exists(),
                         'speech implementation belongs only to the audio module')
        source='\n'.join(p.read_text() for p in (ROOT/'src').rglob('*.java'))
        for value in ('java.net.','http://','https://','com.gowild','com.xiaobai.player','/data/local/tmp/xiaobai-config'):
            self.assertNotIn(value,source,'dependency outside offline boundary: '+value)
        import sys
        import tempfile
        sys.path.insert(0, str(ROOT.parent/'module-api/tests'))
        from test_android_modules import generate_aidl
        with tempfile.TemporaryDirectory(prefix='xiaobai-core-modules-sdk19-') as folder:
            folder=Path(folder)
            generate_aidl(folder/'generated')
            classes=folder/'classes'; classes.mkdir()
            sources=[p for base in ('offline-core/src','module-api/src','module-api/android-src')
                     for p in (ROOT.parent/base).rglob('*.java')]
            sources += list((folder/'generated').rglob('*.java'))
            p=subprocess.run(['javac','-source','8','-target','8','-Xlint:all,-options,-this-escape','-Werror',
                '-bootclasspath',str(SDK/'platforms/android-19/android.jar'),'-encoding','UTF-8','-d',str(classes),
                *map(str,sources)],capture_output=True,text=True,timeout=40)
            self.assertEqual(p.returncode,0,p.stdout+p.stderr)

if __name__=='__main__':
    unittest.main(verbosity=2)
