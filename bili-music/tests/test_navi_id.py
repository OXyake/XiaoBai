"""G09 stable-ID resolution. Production provider and in-memory transport; no network or device."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from test_service_routing import STUBS

HERE = Path(__file__).resolve().parent
MODULE = HERE.parent


class NaviIdTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory(prefix='navi-id-')
        cls.addClassCleanup(cls.tmp.cleanup)
        work = Path(cls.tmp.name)
        sources = [HERE / 'NaviIdHarness.java']
        for name, body in STUBS.items():
            if name == 'android/util/Log.java':
                body = body.replace('return 0;', 'System.err.println(s); return 0;')
            path = work / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(body, encoding='utf-8')
            sources.append(path)
        sources.extend(p for p in (MODULE / 'src').rglob('*.java')
                       if p.name not in ('IMusicModule.java', 'IMusicEvents.java'))
        jars = sorted((MODULE / 'libs').glob('*.jar')) + [HERE / 'lib/android-json-0.0.20131108.vaadin1.jar']
        cls.cp = os.pathsep.join(map(str, [work] + jars))
        subprocess.run(['javac', '--release', '8', '-Xlint:-options', '-encoding', 'UTF-8', '-cp', cls.cp,
                        '-d', str(work), *map(str, sources)], check=True, timeout=60)

    def scenario(self, name):
        result = subprocess.run(['java', '-cp', self.cp, 'com.xiaobai.bilimusic.NaviIdHarness', name, self.tmp.name],
                                capture_output=True, text=True, timeout=15)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual('PASS ' + name, result.stdout.strip())

    def test_resolves_original_recording_not_title(self):
        self.scenario('exact')

    def test_getsong_cannot_substitute_same_title_or_coerce_id(self):
        self.scenario('wrong_recording')

    def test_only_bounded_literal_ids_reach_transport(self):
        self.scenario('invalid_bookmarks')

    def test_refreshes_auth_from_current_private_settings(self):
        self.scenario('current_config')

    def test_binder_fails_closed_without_echoing_tokens(self):
        self.scenario('binder')

    def test_existing_navi_title_and_random_routes_stay_intact(self):
        self.scenario('ordinary')
