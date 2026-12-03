"""Routine face/QA/wake must preserve manual head direction.

Only production text routing runs; Android/ASR/network are explicit doubles.
No robot, microphone, native codec, or network request is used.
"""
import unittest
import test_standalone_regressions as standalone


class ManualHeadBoundaryRegression(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        standalone.StandaloneRegression.setUpClass.__func__(cls)

    @classmethod
    def tearDownClass(cls):
        standalone.StandaloneRegression.tearDownClass.__func__(cls)

    run_case = standalone.StandaloneRegression.run_case

    def test_latent_center_helper_cannot_bypass_isolation(self):
        events = self.run_case('latent_head_helper')
        self.assertFalse(any(e.startswith('EMIT|com.gowild.action.turn') for e in events), events)
        self.assertFalse(any(e.startswith(('REQUEST|', 'UNSCOPED|')) for e in events), events)

    def test_requested_head_motion_is_refused_without_false_success_or_network(self):
        for text in ('向左看', '左转', '看看左边', '向右看', '右转', '看看右边',
                     '回正', '向前看', '看着我', '回中', '转头'):
            with self.subTest(text=text):
                events = self.run_case('utterance', '公子小哥，' + text)
                turns = [e for e in events if e.startswith('EMIT|com.gowild.action.turn')]
                self.assertEqual([], turns, 'requested motion remains isolated until physical acceptance')
                self.assertTrue(any(e.startswith('TTS|') and '头部运动暂时关闭' in e for e in events), events)
                self.assertFalse(any(e.startswith(('REQUEST|', 'UNSCOPED|')) for e in events), events)
                self.assertFalse(any('头已经回正' in e or '向左边看看！' in e or '右边巡视一下！' in e
                                     for e in events), events)

    def test_unrequested_head_motion_is_not_part_of_daily_answers(self):
        for text in ('公子小哥', '公子小哥，你真聪明', '公子小哥，天空为什么是蓝',
                     '现在几点', '还有多少电', '停止'):
            with self.subTest(text=text):
                events = self.run_case('utterance', text)
                turns = [e for e in events if e.startswith('EMIT|com.gowild.action.turn')]
                self.assertEqual([], turns, 'unverified calibration must not receive routine recenter/gesture commands')


if __name__ == '__main__':
    import unittest
    unittest.main(verbosity=2)
