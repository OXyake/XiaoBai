"""Real build-input mutation regressions; only private host fixtures change."""
from contextlib import contextmanager, redirect_stdout
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch
import hashlib
import importlib.util
import io
import json
import os
import shutil
import sys
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[2]
NATIVE_ROOT = Path('/root/.hermes/cache/scratch/xiaobai-offline-core-api19-20261109-143323')
MODELS = NATIVE_ROOT/'models/sherpa-ncnn-streaming-zipformer-zh-14M-2023-02-23'
NATIVE = NATIVE_ROOT/'native-api19/lib/libxiaobai_asr.so'


def digest(data):
    return hashlib.sha256(data).hexdigest()


def load_builder(kind):
    path = ROOT/('offline-core/build.py' if kind == 'core' else 'module-api/build_provider.py')
    sys.path.insert(0, str(path.parent))
    try:
        spec = importlib.util.spec_from_file_location('fixture_builder_'+kind, path)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        return module
    finally:
        sys.path.pop(0)


@contextmanager
def build_fixture(kind):
    """Copy production source inputs so race injection never edits production."""
    with tempfile.TemporaryDirectory(prefix='xiaobai-build-snapshot-') as folder:
        repo = Path(folder)/'repo'
        for relative in ('offline-core/src', 'module-api/src', 'module-api/android-src',
                         'module-api/aidl', 'player/module-src', 'hardware-module/src'):
            shutil.copytree(ROOT/relative, repo/relative)
        for relative in ('offline-core/AndroidManifest.xml', 'offline-core/build.py',
                         'offline-core/package_assets.py', 'player/ModuleManifest.xml',
                         'hardware-module/AndroidManifest.xml', 'module-api/build_provider.py',
                         'module-api/build_snapshot.py', 'device/data/xiaobai-qa.json'):
            source = ROOT/relative
            if source.is_file():
                target = repo/relative; target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(source, target)
        native = repo/'native/libxiaobai_asr.so'
        native.parent.mkdir(); shutil.copyfile(NATIVE, native)
        module = load_builder(kind)
        module.ROOT = repo/'offline-core' if kind == 'core' else repo
        module.MODULE = repo/'module-api'
        if kind != 'core':
            module.__file__ = str(repo/'module-api/build_provider.py')
        args = SimpleNamespace(output=Path(folder)/'output', sdk=Path('/opt/android-sdk'),
            build_tools='34.0.0', keystore=ROOT/'player/keys/debug.keystore',
            model_dir=MODELS, native_library=native, provider=kind if kind != 'core' else 'audio')
        yield repo, module, args


class BuildSnapshotTests(unittest.TestCase):
    @unittest.skipUnless(os.environ.get('XIAOBAI_TEST_APK') == '1', 'opt-in real APK build')
    def test_jdk21_inner_constructor_metadata_is_accepted_by_api19_d8(self):
        with build_fixture('core') as (repo, module, args):
            # javac 21 emits unnamed mandated parameters for inner constructors
            # unless parameter metadata is requested; old D8 trips over null names.
            source = repo/'offline-core/src/com/xiaobai/core/InnerFixture.java'
            source.write_text('package com.xiaobai.core;\n'
                'public final class InnerFixture {\n'
                '  private final class Link { }\n'
                '  public Object link() { return new Link(); }\n'
                '}\n', encoding='utf-8')
            with redirect_stdout(io.StringIO()):
                module.build(args)
            with zipfile.ZipFile(args.output/'xiaobai-offline-core.apk') as archive:
                dex = archive.read('classes.dex')
                self.assertEqual(dex[:8], b'dex\n035\x00')
                self.assertIn(b'InnerFixture$Link', dex)

    @unittest.skipUnless(os.environ.get('XIAOBAI_TEST_APK') == '1', 'opt-in real APK build')
    def test_native_input_swap_does_not_change_validated_packaged_bytes(self):
        with build_fixture('core') as (repo, module, args):
            original = args.native_library.read_bytes()
            original_run = module.run
            swapped = []

            def run_with_swap(argv, env=None):
                result = original_run(argv, env=env)
                if Path(str(argv[0])).name == 'd8':
                    args.native_library.write_bytes(original+b'fixture-mutation-after-dex')
                    swapped.append(True)
                return result

            with patch.object(module, 'run', run_with_swap), redirect_stdout(io.StringIO()):
                module.build(args)
            self.assertEqual(swapped, [True], 'mutation hook did not run')
            receipt = json.loads((args.output/'build-receipt.json').read_text())
            apk = Path(receipt['apk'])
            with zipfile.ZipFile(apk) as archive:
                packaged = archive.read('lib/armeabi-v7a/libxiaobai_asr.so')
            self.assertEqual(digest(packaged), digest(original),
                             'native input was reopened after validation instead of using fixed bytes')
            self.assertEqual(receipt['native_sha256'], digest(packaged))
            self.assertEqual(receipt['bytes'], apk.stat().st_size)
            self.assertEqual(receipt['sha256'], digest(apk.read_bytes()))

    @unittest.skipUnless(os.environ.get('XIAOBAI_TEST_APK') == '1', 'opt-in real APK build')
    def test_java_source_change_after_compile_keeps_compiled_snapshot_digest(self):
        with build_fixture('core') as (repo, module, args):
            relative = 'offline-core/src/com/xiaobai/core/CoreState.java'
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
                             'receipt describes post-compile source rather than compiler input')
            self.assertTrue(compiled_paths, 'compiler mutation hook did not run')
            self.assertTrue(all(path.is_relative_to(args.output.parent) and not path.is_relative_to(repo)
                                for path in compiled_paths), 'javac still reads mutable production paths')
            snapshot = args.output/'input-snapshot'/relative
            self.assertEqual(snapshot.read_bytes(), original)
            self.assertTrue(receipt['source_snapshot_verified'])


if __name__ == '__main__':
    unittest.main(verbosity=2)
