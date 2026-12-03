"""Host differential oracle: output may lose only a zero suffix, never timing.

Baseline removes only the isolated trim block, leaving all existing gates intact.
The separate pinned WAV suite checks full acoustic energy and exact emitted PCM.
"""
import importlib.util
import json
from pathlib import Path
import subprocess
import tempfile
import unittest

HERE = Path(__file__).resolve().parent
SOURCE = HERE.parent / 'src/com/xiaobai/core/PcmVad.java'
EXPERIMENT = HERE.parents[1] / 'reports/current-audit/wake-tail-experiment.py'


class VadTailDifferentialTests(unittest.TestCase):
    def test_original_experiment_matrix_and_pcm_prefix(self):
        spec = importlib.util.spec_from_file_location('tail_experiment', EXPERIMENT)
        experiment = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(experiment)
        source = SOURCE.read_text()
        start = source.index('        // Endpoint timing stays unchanged.')
        end = source.index('        short[] result =', start)
        baseline = source[:start] + source[end:]
        # Use the original 32-case harness, additionally report complete PCM so
        # endpoint equality cannot hide a lost prefix or nonzero tail sample.
        harness = experiment.HARNESS.replace(
            '+result.length+"}");',
            '+result.length+",\\\"pcm\\\":"+Arrays.toString(result)+"}");')
        self.assertNotEqual(harness, experiment.HARNESS)
        cases = 0
        with tempfile.TemporaryDirectory(prefix='vad-tail-diff-') as tmp:
            for variant, text in [('baseline', baseline), ('current', source)]:
                folder = Path(tmp) / variant
                folder.mkdir()
                (folder / 'PcmVad.java').write_text(text)
                (folder / 'TailProbe.java').write_text(harness)
                subprocess.run(['javac', '-d', str(folder), str(folder / 'PcmVad.java'),
                                str(folder / 'TailProbe.java')], check=True, capture_output=True)
            for chunk in (256, 512, 1024, 4096):
                for media in (False, True):
                    for mode in ('speech', 'compound', 'burst', 'max'):
                        with self.subTest(chunk=chunk, media=media, mode=mode):
                            results = []
                            for variant in ('baseline', 'current'):
                                run = subprocess.run(['java', '-cp', str(Path(tmp) / variant),
                                    'com.xiaobai.core.TailProbe', str(chunk), str(media).lower(), mode],
                                    check=True, capture_output=True, text=True, timeout=15)
                                results.append(json.loads(run.stdout))
                            old, new = results
                            self.assertEqual([s['end'] for s in old], [s['end'] for s in new])
                            for a, b in zip(old, new):
                                self.assertEqual(b['pcm'], a['pcm'][:b['samples']])
                                self.assertTrue(all(x == 0 for x in a['pcm'][b['samples']:]))
                            if mode == 'burst':
                                self.assertEqual(new, [])
                            elif mode in ('speech', 'compound'):
                                self.assertEqual(len(new), 1)
                                # Endpoint rounds up to the current frame; the
                                # retained tail is exactly 2560 samples regardless.
                                expected_tail = ((10240 + chunk - 1) // chunk) * chunk
                                self.assertEqual(old[0]['samples'] - new[0]['samples'],
                                                 expected_tail - 2560)
                            else:
                                # Ongoing speech at a capacity cutoff is unchanged.
                                self.assertEqual(old[0], new[0])
                            cases += 1
        self.assertEqual(cases, 32)


if __name__ == '__main__':
    unittest.main(verbosity=2)
