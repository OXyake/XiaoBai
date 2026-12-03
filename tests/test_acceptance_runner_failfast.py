"""Host-only runner regression: fail fast, never invoke real ADB."""
import contextlib
import io
import json
from pathlib import Path
import runpy
import subprocess
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
RUNNER = ROOT / 'device/tests/run_acceptance.py'

class RunnerFailFastTests(unittest.TestCase):
    def run_runner(self, output_text, group='weather', failure=True):
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp) / 'results'
            response = subprocess.CompletedProcess([], 0, output_text, '')
            with patch('sys.argv', [str(RUNNER), '--output', str(output), '--group', group]), \
                 patch('subprocess.run', return_value=response) as command, \
                 contextlib.redirect_stdout(io.StringIO()):
                if failure:
                    with self.assertRaises(SystemExit) as raised:
                        runpy.run_path(str(RUNNER), run_name='__main__')
                    self.assertEqual(raised.exception.code, 1)
                else:
                    runpy.run_path(str(RUNNER), run_name='__main__')
            data = json.loads((output / 'results.json').read_text())
            self.assertEqual(command.call_count, data['observed_count'])
            self.assertEqual(command.call_args.kwargs['timeout'], 190)
            return data

    def test_first_failure_ends_batch(self):
        result = self.run_runner('INSTRUMENTATION_RESULT: failure=location_unavailable\n')
        self.assertEqual(result['observed_count'], 1)
        self.assertEqual(result['expected_count'], 6)
        self.assertFalse(result['all_passed'])

    def test_error_clip_never_counts_as_success(self):
        text = ('INSTRUMENTATION_RESULT: execution=finished\n'
                'INSTRUMENTATION_RESULT: assertions=2\n'
                'INSTRUMENTATION_STATUS: event=本地声音暂未准备好\n'
                'INSTRUMENTATION_STATUS: event=独立模块播放本地回复\n')
        result = self.run_runner(text, 'utilities')
        self.assertEqual(result['observed_count'], 1)
        self.assertFalse(result['results'][0]['passed'])

    def test_all_success_keeps_full_batch(self):
        result = self.run_runner('INSTRUMENTATION_RESULT: execution=finished\n'
                                 'INSTRUMENTATION_RESULT: assertions=2\n', failure=False)
        self.assertEqual(result['observed_count'], 6)
        self.assertTrue(result['all_passed'])

if __name__ == '__main__':
    unittest.main()
