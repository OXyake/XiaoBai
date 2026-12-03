"""Regression checks that do not initialize Brain or actuate hardware."""
from datetime import datetime, timezone
from email.utils import parsedate_to_datetime
from pathlib import Path
import sys
import unittest
from urllib.parse import parse_qs, urlsplit

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import brain


class SignedClockRegression(unittest.TestCase):
    def test_asr_signed_date_is_utc(self):
        url = brain.XfyunASR('test-app', 'test-key', 'test-secret').create_url()
        signed = parsedate_to_datetime(parse_qs(urlsplit(url).query)['date'][0])
        self.assertLess(abs((signed - datetime.now(timezone.utc)).total_seconds()), 2)

    def test_tts_signed_date_is_utc(self):
        url = brain.XfyunTTS('test-app', 'test-key', 'test-secret').create_url()
        signed = parsedate_to_datetime(parse_qs(urlsplit(url).query)['date'][0])
        self.assertLess(abs((signed - datetime.now(timezone.utc)).total_seconds()), 2)


import json
import os
import threading
from unittest.mock import Mock, patch


class BrainFixture(unittest.TestCase):
    def setUp(self):
        self.b = brain.Brain.__new__(brain.Brain)
        self.b.config = {'device': {'serial': 'fixture-robot', 'wifi_ip': '192.0.2.7'},
                         'server': {'public_host': '192.0.2.8', 'port': 8765, 'token': 'fixture-token'},
                         'tts': {'engine': 'edge', 'voice': 'zh-CN-YunxiaNeural', 'rate': '+0%', 'pitch': '+0Hz', 'volume': '+0%'},
                         'llm': {'mock': True, 'api_key': 'fixture-key'}}
        self.b.device_serial = 'fixture-robot'
        self.b.is_awake = False
        self.b.wake_expire_time = 0
        self.b.playlist_cache = []
        self.b.playlist_index = 0
        self.b.local_phrases = json.loads((brain.ROOT / 'local_phrases.json').read_text())
        self.b.adb = Mock()
        self.b.adb.shell.return_value = (0, 'level: 17\nstatus: 2\nUSB powered: true\n', '')
        self.b.adb.devices.return_value = ([{'serial': 'fixture-robot', 'state': 'device'}], (0, '', ''))
        self.b.synthesize = Mock(return_value='fixture.mp3')
        self.b.chat = Mock(return_value='聊天回复')
        self.b.netease = Mock(return_value=[{'title': '测试曲目', 'url': 'https://example.com/audio.mp3'}])
        self.b.ximalaya = Mock(return_value=[])
        self.b.weather_svc = Mock()
        self.b.weather_svc.query.return_value = ('真实天气播报', 122)
        self.b.send_face = Mock()
        self.b.turn_head = Mock()
        self.b.control = Mock()
        self.b.play_url = Mock()

    def awake(self):
        self.b.is_awake = True
        self.b.wake_expire_time = brain.time.time() + 20


class WakePayloadRegression(BrainFixture):
    def test_compound_wake_preserves_xiaobaitu_title(self):
        self.b.process_voice('公子小哥，我想听小白兔的故事')
        self.b.netease.assert_called_once_with('小白兔 故事', limit=5)

    def test_short_alias_inside_title_does_not_wake_sleeping_robot(self):
        result = self.b.process_voice('我想听小白兔的故事')
        self.assertFalse(result['ok'])
        self.b.netease.assert_not_called()

    def test_short_alias_in_awake_payload_is_preserved(self):
        self.awake()
        self.b.process_voice('我想听小白兔的故事')
        self.b.netease.assert_called_once_with('小白兔 故事', limit=5)

    def test_suffix_wake_keeps_content(self):
        self.b.process_voice('我想听白雪公主的故事，公子小哥')
        self.b.netease.assert_called_once_with('白雪公主 故事', limit=5)

    def test_pure_wake_punctuation_and_filler_matrix(self):
        for text in ['公子小哥', ' 公子小哥！ ', '喂，公子小哥\t', '小哥小哥', '兔子小哥', '当时公子小哥']:
            with self.subTest(text=text):
                self.assertTrue(self.b.process_voice(text).get('wake'))
        self.b.chat.assert_not_called()

    def test_noise_never_consumes_or_refreshes_session(self):
        self.awake()
        expiry = self.b.wake_expire_time
        for text in ['', '。', '我', '嗯', '啊', '？？']:
            with self.subTest(text=text):
                self.assertFalse(self.b.process_voice(text)['ok'])
        self.assertEqual(expiry, self.b.wake_expire_time)


class ControlPresetRegression(BrainFixture):
    def test_volume_complaints_return_single_edge_actions(self):
        for text, action in [('声音太大', 'vol_down'), ('声音太小', 'vol_up'), ('音量增加', 'vol_up'), ('小点声', 'vol_down')]:
            with self.subTest(text=text):
                result = self.b.process_voice('公子小哥，' + text)
                self.assertEqual(action, result.get('action'))
                self.assertTrue(result.get('reply'))
        self.b.control.assert_not_called()
        self.b.adb.shell.assert_not_called()

    def test_pause_and_stop_are_distinct_without_adb_writes(self):
        for text, action in [('暂停', 'pause'), ('停止', 'stop'), ('别说了', 'stop'), ('停一下', 'pause')]:
            with self.subTest(text=text):
                self.assertEqual(action, self.b.process_voice(text).get('action'))
        self.b.control.assert_not_called()

    def test_turn_and_sleep_stay_motion_free_without_reverse_adb(self):
        for text in ('向左看', '向右看', '回正', '去睡觉吧'):
            with self.subTest(text=text):
                result = self.b.process_voice('公子小哥，' + text)
                self.assertNotIn('turn', result)
                self.assertTrue(result.get('audio'))
                if text != '去睡觉吧':
                    self.assertTrue(result.get('motion_blocked'))
        self.b.turn_head.assert_not_called()
        self.assertFalse(self.b.is_awake)

    def test_longest_local_phrase_praise_beats_greeting(self):
        result = self.b.process_voice('公子小哥，你好聪明')
        self.assertIn('/praise_', result['audio'])

    def test_next_track_bypasses_wake_only_for_known_playlist(self):
        result = self.b.process_voice('下一首')
        self.assertFalse(result['ok'])
        self.b.playlist_cache = [{'title': '第一首', 'url': 'https://example.com/1.mp3'}, {'title': '第二首', 'url': 'https://example.com/2.mp3'}]
        result = self.b.process_voice('下一首')
        self.assertEqual('第二首', result.get('title'))
        self.assertFalse(self.b.is_awake)

    def test_greeting_identity_joke_ability_presets_stay_local(self):
        for text, intent in [('你好', 'greet'), ('你是谁', 'identity'), ('讲个笑话', 'joke'), ('能做什么', 'ability')]:
            with self.subTest(text=text):
                result = self.b.process_voice('公子小哥，' + text)
                self.assertIn('/' + intent + '_', result['audio'])
        self.b.chat.assert_not_called()
        self.b.synthesize.assert_not_called()


class UtilityRegression(BrainFixture):
    def test_battery_reads_tuple_real_level_and_usb_charging(self):
        result = self.b.process_voice('还有多少电')
        self.assertIn('百分之17', result['reply'])
        self.assertIn('充电', result['reply'])
        self.assertEqual(133, result['face'])

    def test_battery_failure_does_not_invent_65(self):
        self.b.adb.shell.return_value = (1, '', 'offline')
        result = self.b.process_voice('电量')
        self.assertIn('无法', result['reply'])
        self.assertNotIn('65', result['reply'])

    def test_all_dispatched_utility_aliases_bypass_wake(self):
        for text in ['报时', '今天几日', '礼拜几', '充满了吗', '气温', '带伞吗']:
            with self.subTest(text=text):
                self.b.is_awake = False
                self.assertTrue(self.b.process_voice(text)['ok'])
        self.b.chat.assert_not_called()

    def test_clock_uses_shanghai_and_midnight_is_12(self):
        fixed = datetime(2026, 11, 7, 0, 5, tzinfo=timezone.utc)
        with patch('brain.datetime') as clock:
            clock.now.return_value = fixed
            result = self.b.process_voice('现在几点')
            clock.now.assert_called_once()
            self.assertEqual('Asia/Shanghai', str(clock.now.call_args.args[0]))
            self.assertIn('12点5分', result['reply'])

    def test_child_genre_keeps_classic_erge_query(self):
        self.b.process_voice('公子小哥，放点儿歌听听看')
        self.b.netease.assert_called_once_with('经典儿歌', limit=5)

    def test_web_text_uses_same_router_and_keeps_voice_reply(self):
        with patch.object(brain.Http, 'get', side_effect=OSError('offline')):
            reply, audio = self.b.process_text('北京天气怎么样')
        self.b.weather_svc.query.assert_called_once()
        self.assertEqual('真实天气播报', reply)
        self.b.play_url.assert_called_once_with(audio, reply[:80])

    def test_configured_robot_never_falls_back_to_unrelated_device(self):
        self.b.adb.devices.return_value = ([{'serial': 'unrelated', 'state': 'device'}], (0, '', ''))
        self.assertIsNone(self.b.serial())


class TtsRegression(BrainFixture):
    def setUp(self):
        super().setUp()
        import tempfile
        self.temp = tempfile.TemporaryDirectory(dir=os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))
        self.addCleanup(self.temp.cleanup)
        self.directory = Path(self.temp.name)
        self.addCleanup(patch.stopall)
        patch('brain.TTS_DIR', self.directory).start()
        self.b.xfyun_tts = Mock()
        self.b.tts_bin = Mock(return_value='fixture-edge-tts')

    def test_edge_engine_honors_parameters_and_reuses_deterministic_cache(self):
        def execute(args, **kwargs):
            Path(args[args.index('--write-media') + 1]).write_bytes(b'ID3fixture-audio')
            return Mock(returncode=0)
        with patch('brain.subprocess.run', side_effect=execute) as run:
            first = brain.Brain.synthesize(self.b, '测试语音')
            second = brain.Brain.synthesize(self.b, '测试语音')
            self.assertEqual(first, second)
            run.assert_called_once()
            args = run.call_args.args[0]
            for option, value in [('--rate', '+0%'), ('--pitch', '+0Hz'), ('--volume', '+0%')]:
                self.assertIn(option + '=' + value, args)
            self.b.xfyun_tts.synthesize.assert_not_called()
            self.b.config['tts']['pitch'] = '+2Hz'
            self.assertNotEqual(first, brain.Brain.synthesize(self.b, '测试语音'))

    def test_failed_edge_process_removes_partial_file(self):
        def execute(args, **kwargs):
            Path(args[args.index('--write-media') + 1]).write_bytes(b'partial')
            raise brain.subprocess.TimeoutExpired('fixture', 1)
        with patch('brain.subprocess.run', side_effect=execute):
            with self.assertRaises(RuntimeError):
                brain.Brain.synthesize(self.b, '失败测试')
        self.assertEqual([], list(self.directory.iterdir()))

    def test_xfyun_partial_audio_is_not_success(self):
        import websocket
        def factory(url, **callbacks):
            class Socket:
                def run_forever(self, **kwargs):
                    callbacks['on_message'](self, json.dumps({'code': 0, 'data': {'audio': 'cGFydGlhbA==', 'status': 1}}))
                    callbacks['on_close'](self)
                def close(self):
                    pass
            return Socket()
        with patch.object(websocket, 'WebSocketApp', side_effect=factory):
            engine = brain.XfyunTTS('fixture', 'fixture', 'fixture')
            self.assertFalse(engine.synthesize('测试', self.directory / 'partial.mp3'))
        self.assertFalse((self.directory / 'partial.mp3').exists())


class HttpSafetyRegression(BrainFixture):
    def setUp(self):
        super().setUp()
        from http.server import ThreadingHTTPServer
        self.b.device_status = Mock(return_value={'connected': False})
        self.b.asr = Mock()
        self.b.asr.transcribe.return_value = ''
        self.diagnostic_patch = patch('wave.open', return_value=Mock(__enter__=Mock(return_value=Mock()), __exit__=Mock(return_value=False)))
        self.diagnostic_patch.start()
        self.addCleanup(self.diagnostic_patch.stop)
        self.server = ThreadingHTTPServer(('127.0.0.1', 0), brain.Handler)
        self.server.brain, self.server.config = self.b, self.b.config
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)

    def request(self, method, path, body=None, headers=None):
        import http.client
        conn = http.client.HTTPConnection('127.0.0.1', self.server.server_port, timeout=2)
        conn.request(method, path, body=body, headers=headers or {})
        response = conn.getresponse()
        result = response.status, response.read(), dict(response.getheaders())
        conn.close()
        return result

    def test_status_requires_token_and_redacts_credentials(self):
        self.assertEqual(401, self.request('GET', '/api/status')[0])
        status, body, _ = self.request('GET', '/api/status', headers={'X-Token': 'fixture-token'})
        self.assertEqual(200, status)
        self.assertNotIn(b'fixture-key', body)
        self.assertIn('tts', json.loads(body))

    def test_health_is_cheap_and_secret_free(self):
        status, body, _ = self.request('GET', '/api/health')
        self.assertEqual(200, status)
        self.assertNotIn(b'fixture-key', body)
        self.b.device_status.assert_not_called()

    def test_voice_rejects_odd_pcm_and_wrong_sample_rate(self):
        self.assertEqual(400, self.request('POST', '/api/voice_in', b'123')[0])
        self.assertEqual(400, self.request('POST', '/api/voice_in', b'1234', {'X-Sample-Rate': '8000'})[0])
        self.b.asr.transcribe.assert_not_called()

    def test_voice_rejects_oversize_without_asr(self):
        self.assertEqual(413, self.request('POST', '/api/voice_in', b'0' * (brain.VOICE_LIMIT + 2))[0])
        self.b.asr.transcribe.assert_not_called()

    def test_media_traversal_and_head(self):
        status, _, _ = self.request('GET', '/media/../../brain.py')
        self.assertEqual(404, status)
        status, body, headers = self.request('HEAD', '/app.js')
        self.assertEqual(200, status)
        self.assertEqual(b'', body)
        self.assertGreater(int(headers['Content-Length']), 0)

    def test_stream_blocks_local_file_and_private_host(self):
        with patch('brain.urlopen', side_effect=OSError('offline')) as http:
            for target in ['file:///etc/passwd', 'http://127.0.0.1/private', 'http://192.168.1.1/', 'http://169.254.169.254/']:
                with self.subTest(target=target):
                    self.assertEqual(400, self.request('GET', '/stream?url=' + brain.quote(target))[0])
            http.assert_not_called()


class SessionConcurrencyRegression(BrainFixture):
    def test_active_request_blocks_watchdog_expiry(self):
        self.awake()
        self.b.wake_expire_time = 1
        self.b._processing_count = 1
        self.assertTrue(callable(getattr(self.b, '_expire_session', None)))
        self.assertFalse(self.b._expire_session())
        self.assertTrue(self.b.is_awake)
        self.b._processing_count = 0
        self.assertTrue(self.b._expire_session())
        self.assertFalse(self.b.is_awake)

    def test_parallel_voice_is_bounded_and_does_not_double_asr(self):
        entered, release = threading.Event(), threading.Event()
        self.b.asr = Mock()
        def transcribe(pcm):
            entered.set()
            release.wait(2)
            return '公子小哥'
        self.b.asr.transcribe.side_effect = transcribe
        diagnostic = patch('brain.save_audio_diagnostic')
        diagnostic.start()
        self.addCleanup(diagnostic.stop)
        self.assertTrue(callable(getattr(self.b, 'process_audio', None)))
        thread = threading.Thread(target=lambda: self.b.process_audio(b'1234'))
        thread.start()
        self.assertTrue(entered.wait(1))
        result = self.b.process_audio(b'1234')
        release.set()
        thread.join(2)
        self.assertFalse(result['ok'])
        self.assertEqual('busy', result['message'])
        self.b.asr.transcribe.assert_called_once()
        self.assertEqual(0, self.b._processing_count)


class PersistenceRegression(unittest.TestCase):
    def test_config_save_is_atomic_preserves_previous_on_failure(self):
        import tempfile
        with tempfile.TemporaryDirectory(dir=os.environ.get('TMPDIR', '/root/.hermes/cache/scratch')) as directory:
            target = Path(directory) / 'config.json'
            target.write_text('{"old": true}')
            with patch('brain.CONFIG_PATH', target), patch('brain.os.replace', side_effect=OSError('fixture failure')):
                with self.assertRaises(OSError):
                    brain.save_config({'new': True})
            self.assertEqual({'old': True}, json.loads(target.read_text()))
            self.assertEqual([target], list(Path(directory).iterdir()))

    def test_pcm_diagnostic_is_private_project_file_and_atomic(self):
        import tempfile
        with tempfile.TemporaryDirectory(dir=os.environ.get('TMPDIR', '/root/.hermes/cache/scratch')) as directory:
            self.assertTrue(callable(getattr(brain, 'save_audio_diagnostic', None)))
            with patch('brain.DATA_DIR', Path(directory)):
                brain.save_audio_diagnostic(b'1234')
            target = Path(directory) / 'diagnostics/live_audio.wav'
            self.assertTrue(target.is_file())
            self.assertEqual(0o600, target.stat().st_mode & 0o777)
            import wave
            with wave.open(str(target)) as audio:
                self.assertEqual(16000, audio.getframerate())
                self.assertEqual(b'1234', audio.readframes(2))


class AdditionalPresetRegression(BrainFixture):
    def test_stop_and_volume_deliver_local_confirmation(self):
        for text in ['停止', '声音太大', '声音太小']:
            with self.subTest(text=text):
                result = self.b.process_voice('公子小哥，' + text)
                self.assertTrue(result.get('audio'))
                self.assertIn(result['audio'].rsplit('/', 1)[-1], [p.name for p in (brain.DATA_DIR / 'prompts').glob('*.mp3')])
        self.b.control.assert_not_called()

    def test_local_story_replaces_stale_playlist(self):
        self.b.playlist_cache = [{'title': '旧曲目', 'url': 'https://example.com/old.mp3'}]
        result = self.b.process_voice('公子小哥，讲小红帽的故事')
        self.assertIn('小红帽', self.b.playlist_cache[0]['title'])
        self.assertEqual(result['audio'], self.b.playlist_cache[0]['url'])

    def test_story_network_failure_returns_truthful_response(self):
        self.b.netease.side_effect = OSError('offline')
        self.b.ximalaya.return_value = []
        try:
            result = self.b.process_voice('公子小哥，讲白雪公主的故事')
        except OSError:
            self.fail('media source exception escaped instead of honest reply')
        self.assertIn('无法', result['reply'])
        self.assertNotIn('先听首歌', result['reply'])


if __name__ == '__main__':
    unittest.main(verbosity=2)
