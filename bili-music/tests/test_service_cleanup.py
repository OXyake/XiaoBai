"""Guard the installed service set against duplicate and retired providers."""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
ANDROID = "{http://schemas.android.com/apk/res/android}"


class ServiceCleanupTests(unittest.TestCase):
    def test_music_provider_is_generic_and_has_no_bilibili_implementation(self):
        module = ROOT / "bili-music"
        manifest = ET.parse(module / "AndroidManifest.xml").getroot()
        self.assertEqual("com.xiaobai.music", manifest.get("package"))
        services = manifest.find("application").findall("service")
        self.assertEqual(1, len(services))
        self.assertEqual(".MusicSourceService", services[0].get(ANDROID + "name"))
        self.assertIn("com.xiaobai.module.MUSIC_V1", (module / "AndroidManifest.xml").read_text())
        java = list((module / "src").rglob("*.java"))
        self.assertTrue(java)
        forbidden = ("Bili", "bilibili", "B站", "哔哩", "bili_enabled", "SOURCE_BILI")
        for path in java:
            text = path.read_text(encoding="utf-8")
            for token in forbidden:
                self.assertNotIn(token, text, f"{token} remains in {path}")

    def test_watchdog_does_not_start_a_second_player_or_retired_bili_service(self):
        watchdog = (ROOT / "device/watchdog/watchdog.sh").read_text()
        boot = (ROOT / "device/install-recovery.sh").read_text()
        self.assertNotIn("com.xiaobai.player/.PlayerService", watchdog + boot)
        self.assertNotIn("com.xiaobai.bilimusic", watchdog + boot)
        self.assertNotIn("com.xiaobai.musicshow", watchdog + boot)
        self.assertIn("com.xiaobai.weather/.WeatherService", watchdog)
        self.assertIn("com.xiaobai.player/.LocalAudioService", watchdog)

    def test_core_no_longer_routes_to_bilibili_or_legacy_service_package(self):
        production = [ROOT / "offline-core/src", ROOT / "module-api/src", ROOT / "module-api/aidl"]
        forbidden = ("BiliMusicContract", "BiliMusicService", "com.xiaobai.bilimusic",
                     "BILI_MUSIC_V1")
        for base in production:
            for path in base.rglob("*"):
                if path.is_file() and path.suffix in (".java", ".aidl"):
                    text = path.read_text(encoding="utf-8")
                    for token in forbidden:
                        self.assertNotIn(token, text, f"{token} remains in {path}")

    def test_player_manifest_has_one_local_audio_service(self):
        manifest = ET.parse(ROOT / "player/ModuleManifest.xml").getroot()
        services = manifest.find("application").findall("service")
        self.assertEqual([".LocalAudioService"], [s.get(ANDROID + "name") for s in services])


if __name__ == "__main__":
    unittest.main(verbosity=2)