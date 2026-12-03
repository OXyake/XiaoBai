"""Weather regressions: real WeatherService; only ADB/network I/O doubled."""
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from weather import WeatherService


class WeatherRegression(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(dir=os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))
        self.addCleanup(self.tmp.cleanup)
        self.adb = Mock()
        self.svc = WeatherService(self.adb, 'fixture-robot:5555')
        self.svc.CACHE_FILE = Path(self.tmp.name) / 'location.json'
        self.svc.WEATHER_CACHE_FILE = Path(self.tmp.name) / 'weather_cache.json'

    def test_robot_location_reads_adb_tuple_and_caches_real_coordinates(self):
        payload = {'status': 'success', 'city': '广州', 'regionName': '广东省', 'lat': 23.13, 'lon': 113.26}
        self.adb.shell.return_value = (0, json.dumps(payload), '')
        loc = self.svc.get_location()
        self.assertEqual('广州', loc['city'])
        self.assertEqual(23.13, loc['lat'])
        self.assertEqual('robot_ip', loc['source'])
        self.assertEqual(loc, self.svc.get_location())
        self.adb.shell.assert_called_once()

    def test_location_failure_never_caches_synthetic_shanghai(self):
        self.adb.shell.return_value = (1, '', 'fixture error')
        self.assertFalse(self.svc.get_location())
        self.assertFalse(self.svc.CACHE_FILE.exists())

    def test_old_default_cache_is_not_a_real_location(self):
        import time
        self.svc.CACHE_FILE.write_text(json.dumps({'source': 'default', 'city': '上海', 'lat': 31.2, 'lon': 121.4, 'updated_at': time.time()}))
        self.adb.shell.return_value = (1, '', '')
        self.assertFalse(self.svc.get_location())


    def test_named_city_geocode_failure_never_queries_shanghai(self):
        with patch.object(self.svc, 'geocode', return_value=(None, None, '北京')), patch.object(self.svc, '_fallback_wttr', return_value=('北京天气暂时无法查询', 101)) as fallback, patch('weather.urllib.request.urlopen') as http:
            self.assertIn('北京', self.svc.query('北京天气')[0])
            http.assert_not_called()
            fallback.assert_called_once_with('北京')

    def test_unknown_location_reports_failure_not_weather(self):
        self.adb.shell.return_value = (1, '', '')
        with patch('weather.urllib.request.urlopen') as http:
            speech, _ = self.svc.query('天气')
            self.assertIn('定位', speech)
            self.assertNotIn('20度', speech)
            http.assert_not_called()

    def test_empty_forecast_falls_back_instead_of_inventing_defaults(self):
        response = Mock()
        response.__enter__ = Mock(return_value=response)
        response.__exit__ = Mock(return_value=False)
        response.read.return_value = b'{}'
        with patch.object(self.svc, 'get_location', return_value={'lat': 0, 'lon': 0, 'city': '测试城市'}), patch('weather.urllib.request.urlopen', return_value=response), patch.object(self.svc, '_fallback_wttr', return_value=('天气暂时无法查询', 101)) as fallback:
            speech, _ = self.svc.query('天气')
            self.assertNotIn('20度', speech)
            fallback.assert_called_once_with('测试城市')

    def test_fallback_really_fetches_observed_weather(self):
        response = Mock()
        response.__enter__ = Mock(return_value=response)
        response.__exit__ = Mock(return_value=False)
        response.read.return_value = json.dumps({'current_condition': [{'temp_C': '8', 'FeelsLikeC': '6', 'humidity': '72', 'lang_zh': [{'value': '小雨'}]}]}).encode()
        with patch('weather.urllib.request.urlopen', return_value=response) as http:
            speech, face = self.svc._fallback_wttr('北京')
            http.assert_called_once()
            self.assertIn('8度', speech)
            self.assertIn('72', speech)
            self.assertEqual(122, face)

    def test_all_weather_sources_failing_is_honest(self):
        with patch('weather.urllib.request.urlopen', side_effect=OSError('offline')):
            speech, _ = self.svc._fallback_wttr('北京')
            self.assertIn('无法', speech)
            self.assertNotIn('晴朗', speech)


    def test_location_timeout_is_honest_not_an_uncaught_exception(self):
        import subprocess
        self.adb.shell.side_effect = subprocess.TimeoutExpired('fixture', 1)
        try:
            result = self.svc.get_location()
        except subprocess.TimeoutExpired:
            self.fail('device location timeout escaped')
        self.assertFalse(result)

    def test_invalid_forecast_container_falls_back(self):
        response = Mock(__enter__=Mock(), __exit__=Mock(return_value=False))
        response.__enter__.return_value = response
        response.read.return_value = b'[]'
        with patch.object(self.svc, 'get_location', return_value={'lat': 23.1, 'lon': 113.2, 'city': '广州'}), patch('weather.urllib.request.urlopen', return_value=response), patch.object(self.svc, '_fallback_wttr', return_value=('无法查询', 101)) as fallback:
            try:
                self.svc.query('天气')
            except AttributeError:
                self.fail('invalid forecast container escaped')
            fallback.assert_called_once()

    def test_daily_weather_cached_and_reused_without_network(self):
        forecast_payload = {
            'current': {'weather_code': 0, 'temperature_2m': 22, 'apparent_temperature': 20, 'relative_humidity_2m': 50, 'precipitation': 0, 'wind_speed_10m': 3},
            'daily': {'weather_code': [0], 'temperature_2m_max': [25], 'temperature_2m_min': [18]}
        }
        response = Mock(__enter__=Mock(), __exit__=Mock(return_value=False))
        response.__enter__.return_value = response
        response.read.return_value = json.dumps(forecast_payload).encode()

        with patch.object(self.svc, 'get_location', return_value={'lat': 31.2, 'lon': 121.4, 'city': '上海'}), patch('weather.urllib.request.urlopen', return_value=response) as http:
            # 1. 首次查询：拉取并缓存
            speech1, face1 = self.svc.query('天气')
            self.assertIn('22度', speech1)
            self.assertEqual(1, http.call_count)
            self.assertTrue(self.svc.WEATHER_CACHE_FILE.exists())

            # 2. 第二次查询：命中本地今日缓存，不发生任何网络请求
            speech2, face2 = self.svc.query('天气')
            self.assertIn('22度', speech2)
            self.assertEqual(face1, face2)
            self.assertEqual(1, http.call_count)  # 仍然是1次，说明命中本地缓存

    def test_stale_weather_cache_fallback_when_offline(self):
        import time
        cache_data = {
            '北京': {
                'date': '2026-11-06',
                'updated_at': int(time.time() - 86400),
                'speech': '北京今天晴天，当前气温20度。',
                'face': 104
            }
        }
        self.svc.WEATHER_CACHE_FILE.write_text(json.dumps(cache_data))
        with patch.object(self.svc, 'geocode', return_value=(39.9, 116.4, '北京')), patch('weather.urllib.request.urlopen', side_effect=OSError('network down')):
            speech, face = self.svc.query('北京天气')
            self.assertIn('20度', speech)
            self.assertIn('本地', speech)
            self.assertEqual(104, face)


if __name__ == '__main__':
    unittest.main(verbosity=2)
