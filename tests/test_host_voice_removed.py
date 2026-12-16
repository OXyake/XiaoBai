"""Guard: robot voice must not call the retired host services (8765 / 8790)."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
FORBIDDEN = ('192.168.124.200', ':8765', '/api/voice_in', '/api/touch_wake',
             ':8790', 'llm_proxy')


class HostVoiceRemoval(unittest.TestCase):
    def test_legacy_player_sources_have_no_host_voice_endpoint(self):
        for name in ('EarManager.java', 'TouchReceiver.java', 'PlayerService.java'):
            text = (ROOT / 'player/src/com/xiaobai/player' / name).read_text(encoding='utf-8')
            for marker in FORBIDDEN:
                self.assertNotIn(marker, text, f'{name} still references {marker}')

    def test_legacy_ear_and_touch_do_not_import_network_clients(self):
        for name in ('EarManager.java', 'TouchReceiver.java'):
            text = (ROOT / 'player/src/com/xiaobai/player' / name).read_text(encoding='utf-8')
            self.assertNotIn('java.net', text)
            self.assertNotIn('HttpURLConnection', text)
            self.assertNotIn('org.json', text)

    def test_active_robot_provider_sources_have_no_host_voice_endpoint(self):
        roots = [
            ROOT / 'offline-core/src',
            ROOT / 'module-api/src',
            ROOT / 'player/module-src',
            ROOT / 'voice-module/src',
            ROOT / 'weather-module/src',
            ROOT / 'hardware-module/src',
            ROOT / 'input-module/src',
            ROOT / 'bili-music/src',
            ROOT / 'player/src',
        ]
        for base in roots:
            for path in base.rglob('*'):
                if path.suffix not in ('.java', '.xml', '.aidl') or not path.is_file():
                    continue
                text = path.read_text(encoding='utf-8', errors='ignore')
                for marker in FORBIDDEN:
                    self.assertNotIn(marker, text, f'{path.relative_to(ROOT)} still references {marker}')

    def test_retired_host_services_and_assets_are_removed(self):
        for rel in ('brain.py', 'services/llm_proxy.py', 'start.sh', 'start.bat',
                    'web/index.html', 'web/app.js', 'web/style.css', 'weather.py',
                    'tests/test_brain_regressions.py', 'tests/test_edge_http.py', 'tests/test_edge_handoff.py',
                    'tests/test_weather_regressions.py'):
            self.assertFalse((ROOT / rel).exists(), f'retired host file still present: {rel}')
        self.assertTrue((ROOT / 'web/device-panel/index.html').is_file())
        for unit in ('xiaobai-brain.service', 'xiaobai-llm-proxy.service'):
            self.assertFalse((Path('/etc/systemd/system') / unit).exists(), f'retired unit still present: {unit}')


if __name__ == '__main__':
    unittest.main(verbosity=2)
