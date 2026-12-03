"""Compile the real module transport against SDK19, without installing it."""
from pathlib import Path
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
SDK = Path('/opt/android-sdk')
TOOLS = SDK / 'build-tools/34.0.0'
A = '{http://schemas.android.com/apk/res/android}'


def generate_aidl(folder):
    aidl = ROOT / 'module-api/aidl'
    files = sorted(aidl.rglob('*.aidl'))
    result = subprocess.run([str(TOOLS / 'aidl'), '--lang=java', '--min_sdk_version=19',
        '-I' + str(aidl), '-p' + str(SDK / 'platforms/android-19/framework.aidl'),
        '-o' + str(folder), *map(str, files)], capture_output=True, text=True, timeout=20)
    if result.returncode:
        raise AssertionError(result.stdout + result.stderr)


class AndroidModuleTests(unittest.TestCase):
    def test_hardware_provider_compiles_api19_dex035(self):
        with tempfile.TemporaryDirectory(prefix='xiaobai-hardware-sdk19-') as folder:
            folder = Path(folder)
            generate_aidl(folder / 'generated')
            classes = folder / 'classes'; classes.mkdir()
            sources = [p for base in ('module-api/src', 'module-api/android-src', 'hardware-module/src')
                       for p in (ROOT / base).rglob('*.java')]
            sources += list((folder / 'generated').rglob('*.java'))
            result = subprocess.run(['javac', '-source', '8', '-target', '8', '-Xlint:all,-options,-this-escape',
                '-Werror', '-bootclasspath', str(SDK / 'platforms/android-19/android.jar'),
                '-encoding', 'UTF-8', '-d', str(classes), *map(str, sources)],
                capture_output=True, text=True, timeout=40)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            dex = folder / 'dex'; dex.mkdir()
            result = subprocess.run([str(TOOLS / 'd8'), '--min-api', '19', '--lib',
                str(SDK / 'platforms/android-19/android.jar'), '--output', str(dex),
                *map(str, classes.rglob('*.class'))], capture_output=True, text=True, timeout=40)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            raw = (dex / 'classes.dex').read_bytes()
            self.assertEqual(raw[:8], b'dex\n035\x00')
            # Hardware DEX may reference exactly one sanctioned serial node
            # (calibrated head motor); every other tty path stays forbidden.
            checked = raw.replace(b'/dev/ttyS3', b'')
            for value in (b'com.gowild', b'/dev/tty', b'Ljava/net/', b'set_mark'):
                self.assertNotIn(value, checked)

    def test_discovered_signature_protected_audio_provider_compiles_api19_dex035(self):
        required = [ROOT / 'module-api/aidl/com/xiaobai/module/ILocalModule.aidl',
                    ROOT / 'module-api/aidl/com/xiaobai/module/ILocalEvents.aidl',
                    ROOT / 'module-api/android-src/com/xiaobai/module/ModuleClient.java',
                    ROOT / 'player/module-src/com/xiaobai/player/LocalAudioService.java',
                    ROOT / 'player/module-src/com/xiaobai/player/LocalSpeech.java',
                    ROOT / 'player/ModuleManifest.xml']
        for file in required:
            self.assertTrue(file.is_file(), 'missing local transport implementation: ' + str(file))
        manifest = ET.parse(ROOT / 'player/ModuleManifest.xml').getroot()
        declaration = manifest.find('permission')
        self.assertEqual(declaration.get(A + 'name'), 'com.xiaobai.permission.LOCAL_MODULE')
        self.assertEqual(declaration.get(A + 'protectionLevel'), 'signature')
        self.assertFalse(any(p.get(A + 'name') in ('android.permission.RECORD_AUDIO', 'android.permission.ACCESS_NETWORK_STATE')
            for p in manifest.findall('uses-permission')))
        service = manifest.find('application/service')
        self.assertEqual(service.get(A + 'permission'), 'com.xiaobai.permission.LOCAL_MODULE')
        self.assertEqual(service.get(A + 'exported'), 'true')
        self.assertEqual(service.find('intent-filter/action').get(A + 'name'), 'com.xiaobai.module.AUDIO_V1')
        source = (required[2]).read_text()
        for bound in ('com.xiaobai.player', 'com.gowild', 'LocalAudioService'):
            self.assertNotIn(bound, source, 'client binds to implementation rather than contract')
        provider = '\n'.join(p.read_text() for p in (ROOT / 'player/module-src').rglob('*.java'))
        for coupled in ('EarManager', 'StandaloneBrain', 'DeviceSteward', 'face_gif', 'set_mark', '/dev/tty'):
            self.assertNotIn(coupled, provider, 'player provider still drives unrelated subsystem')
        with tempfile.TemporaryDirectory(prefix='xiaobai-module-sdk19-') as folder:
            folder = Path(folder)
            generate_aidl(folder / 'generated')
            classes = folder / 'classes'
            classes.mkdir()
            sources = [p for base in ('module-api/src', 'module-api/android-src', 'player/module-src')
                       for p in (ROOT / base).rglob('*.java')]
            sources += list((folder / 'generated').rglob('*.java'))
            result = subprocess.run(['javac', '-source', '8', '-target', '8', '-Xlint:all,-options,-this-escape',
                '-Werror', '-bootclasspath', str(SDK / 'platforms/android-19/android.jar'),
                '-encoding', 'UTF-8', '-d', str(classes), *map(str, sources)],
                capture_output=True, text=True, timeout=40)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            dex = folder / 'dex'
            dex.mkdir()
            result = subprocess.run([str(TOOLS / 'd8'), '--min-api', '19', '--lib',
                str(SDK / 'platforms/android-19/android.jar'), '--output', str(dex),
                *map(str, classes.rglob('*.class'))], capture_output=True, text=True, timeout=40)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertEqual((dex / 'classes.dex').read_bytes()[:8], b'dex\n035\x00')


if __name__ == '__main__':
    unittest.main(verbosity=2)
