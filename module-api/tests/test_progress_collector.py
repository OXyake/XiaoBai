"""Synthetic collector checks, never presented as device playback evidence."""
import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location('collector', Path(__file__).resolve().parents[2] / 'tools/collect_playback_progress.py')
collector = importlib.util.module_from_spec(spec)
spec.loader.exec_module(collector)


def samples(phase, positions):
    state = {'playing': 2, 'resumed': 4, 'paused': 3, 'stopped': 6, 'completed': 5}[phase]
    return [dict(elapsed_ms=1000 + i * 1000, generation=1, state=state,
                 position_ms=p, duration_ms=90000, playing=state in (2, 4),
                 preparing=False, paused=state == 3, has_player=state not in (5, 6),
                 muted=state not in (5, 6), gain=0) for i, p in enumerate(positions)]


class CollectorTests(unittest.TestCase):
    def test_progress(self):
        for phase in ('playing', 'resumed'):
            self.assertTrue(collector.assess(samples(phase, [100, 1100, 2100]), phase)['passed'])
            self.assertFalse(collector.assess(samples(phase, [100, 100, 100]), phase)['passed'])

    def test_stationary_and_released(self):
        for phase in ('paused', 'stopped', 'completed'):
            self.assertTrue(collector.assess(samples(phase, [2100, 2100, 2100]), phase)['passed'])
            self.assertFalse(collector.assess(samples(phase, [2100, 3100, 4100]), phase)['passed'])

    def test_mute_generation_and_stale(self):
        data = samples('playing', [100, 1100, 2100])
        data[1]['gain'] = .05
        self.assertFalse(collector.assess(data, 'playing')['passed'])
        data[1]['gain'] = 0
        data[1]['generation'] = 2
        self.assertFalse(collector.assess(data, 'playing')['passed'])
        with self.assertRaises(ValueError):
            collector.assess([data[0]] * 10, 'playing')
