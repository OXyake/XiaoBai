"""Host ASR-only handoff leaves routing, QA and timers on device."""
from unittest import mock
import unittest
from test_brain_regressions import BrainFixture

class EdgeHandoffRegression(BrainFixture):
    def setUp(self):
        super().setUp()
        self.b.asr = mock.Mock()

    def test_transcribe_only_does_not_route_or_synthesize(self):
        self.b.asr.transcribe = mock.Mock(return_value='公子小哥天为什么是蓝的')
        with mock.patch.object(self.b, 'process_voice') as route:
            result = self.b.process_audio(b'\0\0' * 16000, edge_only=True)
        self.assertEqual(result, {'ok': True, 'recognized_text': '公子小哥天为什么是蓝的'})
        route.assert_not_called()
        self.b.chat.assert_not_called()

    def test_empty_transcribe_is_silent_noise(self):
        self.b.asr.transcribe = mock.Mock(return_value='')
        with mock.patch.object(self.b, 'process_voice') as route:
            result = self.b.process_audio(b'\0\0' * 16000, edge_only=True)
        self.assertFalse(result['ok'])
        self.assertTrue(result['noise'])
        route.assert_not_called()

if __name__ == '__main__': unittest.main(verbosity=2)
