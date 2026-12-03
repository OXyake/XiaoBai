"""Real signed provider APK builds; no device actions."""
from pathlib import Path
import hashlib
import json
import os
import subprocess
import sys
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[2]
TOOLS = Path('/opt/android-sdk/build-tools/34.0.0')


class ProviderPackagingTests(unittest.TestCase):
    @unittest.skipUnless(os.environ.get('XIAOBAI_TEST_APK') == '1', 'opt-in real APK build')
    def test_provider_source_change_after_compile_keeps_snapshot_digest(self):
        from contextlib import redirect_stdout
        from unittest.mock import patch
        import io
        sys.path.insert(0, str(ROOT/'offline-core/tests'))
        try:
            from test_build_snapshot import build_fixture, digest
        finally:
            sys.path.pop(0)
        for kind, relative in (
            ('audio', 'player/module-src/com/xiaobai/player/LocalPlaybackEngine.java'),
            ('hardware', 'hardware-module/src/com/xiaobai/hardware/LocalHardwareService.java')):
            with self.subTest(provider=kind), build_fixture(kind) as (repo, module, args):
                source = repo/relative
                original = source.read_bytes()
                original_run = module.run
                compiled_paths = []

                def run_with_source_change(argv, env=None):
                    result = original_run(argv, env=env)
                    if Path(str(argv[0])).name == 'javac':
                        compiled_paths.extend(Path(str(x)) for x in argv if str(x).endswith('.java'))
                        source.write_bytes(original+b'\n// fixture change after javac\n')
                    return result

                with patch.object(module, 'run', run_with_source_change), redirect_stdout(io.StringIO()):
                    module.build(args)
                receipt = json.loads((args.output/'build-receipt.json').read_text())
                self.assertEqual(receipt['source_sha256'][relative], digest(original),
                                 'provider receipt uses post-compile source bytes')
                self.assertTrue(compiled_paths)
                self.assertTrue(all(not path.is_relative_to(repo) for path in compiled_paths),
                                'provider compiler still reads mutable production paths')
                self.assertEqual((args.output/'input-snapshot'/relative).read_bytes(), original)
                self.assertTrue(receipt['source_snapshot_verified'])

    @unittest.skipUnless(os.environ.get('XIAOBAI_TEST_APK') == '1', 'opt-in real APK build')
    def test_two_providers_are_separate_v1_api19_apks_with_shared_signer(self):
        builder = ROOT/'module-api/build_provider.py'
        self.assertTrue(builder.is_file(), 'provider APK build entrypoint missing')
        certificates = set()
        with tempfile.TemporaryDirectory(prefix='xiaobai-provider-apks-') as folder:
            for kind, package, filename, service_action in (
                ('audio', 'com.xiaobai.player', 'xiaobai-local-audio.apk', b'com.xiaobai.module.AUDIO_V1'),
                ('hardware', 'com.xiaobai.hardware', 'xiaobai-local-hardware.apk', b'com.xiaobai.module.HARDWARE_V1')):
                with self.subTest(provider=kind):
                    output = Path(folder)/kind
                    result = subprocess.run([sys.executable, str(builder), '--provider', kind,
                        '--output', str(output)], capture_output=True, text=True, timeout=100)
                    self.assertEqual(result.returncode, 0, result.stdout+result.stderr)
                    apk = output/filename
                    receipt = json.loads((output/'build-receipt.json').read_text())
                    self.assertEqual(receipt['package'], package)
                    self.assertEqual(receipt['sha256'], hashlib.sha256(apk.read_bytes()).hexdigest())
                    self.assertFalse(receipt['installed'])
                    self.assertEqual(receipt['network_permission'], kind == 'audio')
                    self.assertFalse(receipt['motor_interface'])
                    verification = subprocess.run([str(TOOLS/'apksigner'), 'verify', '--verbose',
                        '--print-certs', '--min-sdk-version', '19', str(apk)],
                        capture_output=True, text=True, timeout=30)
                    self.assertEqual(verification.returncode, 0, verification.stdout+verification.stderr)
                    self.assertIn('Verified using v1 scheme (JAR signing): true', verification.stdout)
                    cert = next(line for line in verification.stdout.splitlines()
                                if 'certificate SHA-256 digest:' in line)
                    certificates.add(cert)
                    badging = subprocess.run([str(TOOLS/'aapt'), 'dump', 'badging', str(apk)],
                        capture_output=True, text=True, timeout=20)
                    self.assertEqual(badging.returncode, 0, badging.stdout+badging.stderr)
                    self.assertIn("package: name='"+package+"'", badging.stdout)
                    self.assertIn("sdkVersion:'19'", badging.stdout)
                    self.assertEqual('android.permission.INTERNET' in badging.stdout, kind == 'audio')
                    self.assertNotIn('android.permission.RECORD_AUDIO', badging.stdout)
                    with zipfile.ZipFile(apk) as archive:
                        self.assertEqual(len(archive.namelist()), len(set(archive.namelist())))
                        self.assertIsNone(archive.testzip())
                        dex = archive.read('classes.dex')
                        self.assertEqual(dex[:8], b'dex\n035\x00')
                        self.assertIn(service_action, dex)
                        for value in (b'EarManager', b'StandaloneBrain', b'DeviceSteward',
                                      b'face_gif', b'/dev/tty', b'set_mark'):
                            self.assertNotIn(value, dex)
            self.assertEqual(len(certificates), 1, 'local signature permission needs the same signer')


if __name__ == '__main__':
    unittest.main(verbosity=2)
