"""Offline Navi random/raw-stream tests using the real source, router and Service."""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest

from test_service_routing import HARNESS, STUBS

HERE = Path(__file__).resolve().parent
BILI = HERE.parent
ROOT = BILI.parent


class NaviRandomTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory(prefix='navi-random-tests-')
        cls.addClassCleanup(cls.tmp.cleanup)
        work = Path(cls.tmp.name)
        sources = []
        for name, body in STUBS.items():
            path = work / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(body, encoding='utf-8')
            sources.append(path)
        helper = work / 'ServiceRoutingHarness.java'
        helper.write_text(HARNESS, encoding='utf-8')
        sources += [helper, HERE / 'NaviRandomHarness.java']
        sources += sorted(p for p in (BILI / 'src').rglob('*.java')
                          if p.name not in ('IMusicModule.java', 'IMusicEvents.java'))
        sources += [ROOT / 'offline-core/src/com/xiaobai/core' / name
                    for name in ('LocalRouter.java', 'Decision.java')]
        jars = sorted((BILI / 'libs').glob('*.jar')) + [HERE / 'lib/android-json-0.0.20131108.vaadin1.jar']
        cls.cp = os.pathsep.join(map(str, [work] + jars))
        result = subprocess.run(
            ['javac', '--release', '8', '-encoding', 'UTF-8', '-cp', cls.cp,
             '-d', str(work), *map(str, sources)],
            capture_output=True, text=True, timeout=60)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def scenario(self, name):
        result = subprocess.run(
            ['java', '-cp', self.cp, 'NaviRandomHarness', name,
             str(HERE / 'fixtures/navidrome_random_response.json')],
            capture_output=True, text=True, timeout=15)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('PASS ' + name, result.stdout)

    def test_random_endpoint_auth_and_limits(self):
        self.scenario('request')

    def test_original_streams_for_search_and_random(self):
        self.scenario('original')

    def test_random_response_shapes_and_invalid_rows(self):
        self.scenario('parsing')

    def test_source_isolation_and_existing_title_routing(self):
        self.scenario('routing')

    def test_immutable_and_invalid_provider_results(self):
        self.scenario('provider_contract')

    def test_binder_random_success_and_failure(self):
        self.scenario('binder')

    def test_intent_random_path(self):
        self.scenario('intent')


if __name__ == '__main__':
    unittest.main(verbosity=2)
