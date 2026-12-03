"""Production host HTTP header seam, with explicit ASR double only."""
import json
import unittest
import test_brain_regressions as fixtures

class EdgeHttpHandoffRegression(fixtures.HttpSafetyRegression):
    def test_edge_header_returns_only_text_without_host_effects(self):
        self.b.asr.transcribe.return_value = '公子小哥明天早上8点叫我起床'
        code, body, _ = self.request('POST', '/api/voice_in', b'\x00\x00' * 16000,
            {'Content-Type': 'application/octet-stream', 'X-Sample-Rate': '16000', 'X-Edge-Routing': '1'})
        self.assertEqual(200, code)
        self.assertEqual({'ok': True, 'recognized_text': '公子小哥明天早上8点叫我起床'}, json.loads(body))
        self.b.chat.assert_not_called()
        self.b.synthesize.assert_not_called()
        self.b.turn_head.assert_not_called()
        self.b.send_face.assert_not_called()

for inherited in dir(fixtures.HttpSafetyRegression):
    if inherited.startswith('test_'):
        setattr(EdgeHttpHandoffRegression, inherited, None)

if __name__ == '__main__': unittest.main(verbosity=2)
