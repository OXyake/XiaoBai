"""Host packaging checks; no device actions or network calls."""
from pathlib import Path
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[1]
MODELS = Path('/root/work/xiaobai-ai/releases/checklist-next-20261110/source/model-input')
if not MODELS.is_dir():
    MODELS = Path('/root/.hermes/cache/scratch/xiaobai-offline-core-api19-20261109-143323/models/sherpa-ncnn-streaming-zipformer-zh-14M-2023-02-23')


class PackagingTests(unittest.TestCase):
    def test_staged_catalog_contains_every_referenced_audio_and_model(self):
        script = ROOT / 'package_assets.py'
        self.assertTrue(script.is_file(), 'asset packaging entrypoint missing')
        with tempfile.TemporaryDirectory(prefix='xiaobai-package-') as folder:
            output = Path(folder) / 'assets'
            result = subprocess.run([sys.executable, str(script), '--model-dir', str(MODELS),
                '--output', str(output)], capture_output=True, text=True, timeout=30)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            catalog_path = output / 'bundle.json'
            self.assertTrue(catalog_path.is_file(), 'runtime bundle.json missing')
            self.assertLessEqual(catalog_path.stat().st_size, 32768)
            catalog = json.loads(catalog_path.read_text())
            entries = catalog['files']
            names = [entry['file'] for entry in entries]
            self.assertEqual(len(names), 28)
            self.assertEqual(catalog['qa'], {'schema_version': 1, 'file': 'knowledge/qa.tsv', 'rows': 345, 'aliases': 761})
            self.assertEqual(len(names), len(set(names)))
            source = '\n'.join(p.read_text() for p in (ROOT / 'src').rglob('*.java'))
            referenced = set(re.findall(r'"((?:prompts|stories)/[A-Za-z0-9_.-]+\.mp3)"', source))
            self.assertTrue(referenced.issubset(set(names)), sorted(referenced - set(names)))
            self.assertEqual(sum(name.startswith('models/') for name in names), 7)
            self.assertEqual(sum(name.startswith('stories/') for name in names), 5)
            self.assertEqual(sum(name.startswith('prompts/') for name in names), 13)
            self.assertEqual({song['title']: song['file'] for song in catalog['music']},
                {'小星星': 'music/twinkle.mp3', '两只老虎': 'music/two_tigers.mp3'})
            for entry in entries:
                asset = output / entry['file']
                raw = asset.read_bytes()
                self.assertGreater(len(raw), 0)
                self.assertLessEqual(len(raw), 24000000)
                self.assertEqual(len(raw), entry['bytes'], entry['file'])
                self.assertEqual(hashlib.sha256(raw).hexdigest(), entry['sha256'], entry['file'])
            weather = catalog['weather']
            original = json.loads((ROOT.parent / 'weather_cache.json').read_text())[weather['city']]
            self.assertEqual(weather['date'], original['date'])
            self.assertEqual(weather['city'], '上海')
            for word in ('今天', '今日', '实时', '自动定位', '现在', '当前'):
                self.assertNotIn(word, weather['summary'])
            # The live cache is an input, not a fixed historical weather fixture.
            patterns = (r'今天([^，。]{1,32})，当前气温', r'当前气温(-?\d+(?:\.\d+)?)度',
                        r'体感(-?\d+(?:\.\d+)?)度', r'最高(-?\d+(?:\.\d+)?)度',
                        r'最低(-?\d+(?:\.\d+)?)度', r'相对湿度百分之(\d+)')
            facts = []
            for pattern in patterns:
                match = re.search(pattern, original['speech'])
                self.assertIsNotNone(match, 'weather source fact missing: ' + pattern)
                facts.append(match.group(1))
            condition, temp, feels, high, low, humidity = facts
            self.assertEqual(weather['summary'],
                f'{condition}，气温{temp}度，体感{feels}度，最高{high}度，最低{low}度，相对湿度百分之{humidity}')

    @unittest.skipUnless(os.environ.get('XIAOBAI_TEST_APK') == '1', 'opt-in real APK build')
    def test_build_produces_v1_signed_api19_apk_with_complete_assets(self):
        build = ROOT / 'build.py'
        self.assertTrue(build.is_file(), 'standalone APK build entrypoint missing')
        native = MODELS.parents[1] / 'native-api19/lib/libxiaobai_asr.so'
        tools = Path('/opt/android-sdk/build-tools/34.0.0')
        with tempfile.TemporaryDirectory(prefix='xiaobai-apk-') as folder:
            out = Path(folder) / 'build'
            result = subprocess.run([sys.executable, str(build), '--model-dir', str(MODELS),
                '--native-library', str(native), '--output', str(out)],
                capture_output=True, text=True, timeout=100)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            apk = out / 'xiaobai-offline-core.apk'
            self.assertTrue(apk.is_file(), 'installable APK missing')
            verify = subprocess.run([str(tools / 'apksigner'), 'verify', '--verbose',
                '--min-sdk-version', '19', str(apk)], capture_output=True, text=True, timeout=30)
            self.assertEqual(verify.returncode, 0, verify.stdout + verify.stderr)
            self.assertIn('Verified using v1 scheme (JAR signing): true', verify.stdout)
            badging = subprocess.run([str(tools / 'aapt'), 'dump', 'badging', str(apk)],
                capture_output=True, text=True, timeout=15)
            self.assertEqual(badging.returncode, 0, badging.stdout + badging.stderr)
            self.assertIn("package: name='com.xiaobai.core'", badging.stdout)
            self.assertIn("versionCode='2'", badging.stdout)
            self.assertIn("sdkVersion:'19'", badging.stdout)
            self.assertNotIn('android.permission.INTERNET', badging.stdout)
            with zipfile.ZipFile(apk) as archive:
                names = archive.namelist()
                self.assertEqual(len(names), len(set(names)))
                self.assertEqual(archive.read('classes.dex')[:8], b'dex\n035\x00')
                catalog = json.loads(archive.read('assets/bundle.json'))
                self.assertEqual(len(catalog['files']), 27)
                self.assertEqual(catalog['qa']['rows'], 345)
                self.assertEqual(catalog['qa']['aliases'], 761)
                for entry in catalog['files']:
                    raw = archive.read('assets/' + entry['file'])
                    self.assertEqual(len(raw), entry['bytes'])
                    self.assertEqual(hashlib.sha256(raw).hexdigest(), entry['sha256'])
                raw = archive.read('lib/armeabi-v7a/libxiaobai_asr.so')
                self.assertEqual(hashlib.sha256(raw).hexdigest(), hashlib.sha256(native.read_bytes()).hexdigest())
                dex = archive.read('classes.dex')
                self.assertIn(b'com.xiaobai.module.AUDIO_V1', dex)
                self.assertIn(b'com.xiaobai.module.HARDWARE_V1', dex)
                for forbidden in (b'com.gowild', b'com.xiaobai.player', b'/dev/tty',
                                  b'Landroid/media/MediaPlayer;', b'LocalSpeech'):
                    self.assertNotIn(forbidden, dex)
            receipt = json.loads((out/'build-receipt.json').read_text())
            self.assertEqual(receipt['version_code'], 2)
            self.assertTrue(receipt['local_module_contract'])


if __name__ == '__main__':
    unittest.main(verbosity=2)
