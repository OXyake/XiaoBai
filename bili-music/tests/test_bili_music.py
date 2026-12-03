#!/usr/bin/env python3
"""Comprehensive unit test suite for BiliMusic multi-source online music module."""
from pathlib import Path
import json
import os
import subprocess
import tempfile
import unittest

HERE = Path(__file__).resolve().parent
MODULE_DIR = HERE.parent
SRC_DIR = MODULE_DIR / "src"
LIBS_DIR = MODULE_DIR / "libs"
FIXTURES_DIR = HERE / "fixtures"
TEST_LIB = HERE / "lib/android-json-0.0.20131108.vaadin1.jar"


class BiliMusicUnitTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp_dir = tempfile.TemporaryDirectory(prefix="bili-tests-")
        cls.classes_dir = Path(cls.temp_dir.name)

        # Build classpath for test harness
        cp = os.pathsep.join([
            str(LIBS_DIR / "okhttp-3.2.0.jar"),
            str(LIBS_DIR / "okio-1.6.0.jar"),
            str(TEST_LIB)
        ])

        # Discover all Java sources under src (except Android Service / IPC stubs which require android.jar)
        java_sources = sorted(str(p) for p in SRC_DIR.rglob("*.java")
                              if p.name not in ("BiliMusicService.java", "IMusicModule.java", "IMusicEvents.java"))
        java_sources.append(str(HERE / "BiliMusicTestHarness.java"))

        cmd = [
            "javac", "-encoding", "UTF-8",
            "-cp", cp,
            "-d", str(cls.classes_dir),
            *java_sources
        ]
        res = subprocess.run(cmd, capture_output=True, text=True)
        if res.returncode != 0:
            raise RuntimeError(f"Failed to compile test harness: {res.stdout}\n{res.stderr}")

        cls.java_cp = os.pathsep.join([str(cls.classes_dir), cp])

    @classmethod
    def tearDownClass(cls):
        cls.temp_dir.cleanup()

    def run_harness(self, scenario):
        cmd = [
            "java", "-cp", self.java_cp,
            "BiliMusicTestHarness", scenario, str(FIXTURES_DIR)
        ]
        res = subprocess.run(cmd, capture_output=True, text=True, timeout=15)
        self.assertEqual(res.returncode, 0, f"Harness failed for {scenario}:\n{res.stdout}\n{res.stderr}")
        self.assertIn("PASS " + scenario, res.stdout)

    def test_01_search_parsing(self):
        """Verify Bilibili search JSON parsing, HTML tag stripping, and duration conversion."""
        self.run_harness("search_parsing")

    def test_02_dash_stream_extraction(self):
        """Verify DASH audio stream selection prefers the lowest-bandwidth AAC (decodable-first)."""
        self.run_harness("dash_stream_extraction")

    def test_03_audio_zone_resolution(self):
        """Verify audio zone sid resolution and CDN audio URL extraction."""
        self.run_harness("audio_zone_resolution")

    def test_04_anti_hotlinking_headers(self):
        """Verify User-Agent and Referer (https://www.bilibili.com) are constructed correctly."""
        self.run_harness("anti_hotlinking_headers")

    def test_05_interaction_lifecycle(self):
        """Verify facial expressions (104, 137, 102, 101, 120) and motion cues (gentle_sway, turn_center)."""
        self.run_harness("interaction_lifecycle")

    def test_06_stream_proxy_url(self):
        """Verify local streaming proxy binds to 127.0.0.1 and generates proxy URLs."""
        self.run_harness("stream_proxy_url")

    def test_07_error_degradation(self):
        """Verify robust error degradation for empty, malformed, or error responses."""
        self.run_harness("error_degradation")

    def test_08_tls_factory(self):
        """Verify BiliTls initializes modern SSLSocketFactory and trust manager with CA roots."""
        self.run_harness("tls_verification")

    @unittest.skipUnless(os.environ.get("BILI_MUSIC_TEST_APK") == "1",
                         "APK build is opt-in; run tests/run_tests.sh --with-apk")
    def test_09_apk_build_and_dex_verification(self):
        """Verify build script, DEX 035 header, and v1/v2 signature verification."""
        build_res = subprocess.run([str(MODULE_DIR / "build.py")], capture_output=True, text=True)
        self.assertEqual(build_res.returncode, 0, f"build.py failed: {build_res.stdout}\n{build_res.stderr}")

        receipt_path = MODULE_DIR / "build/build-receipt.json"
        self.assertTrue(receipt_path.is_file(), "build-receipt.json missing")
        receipt = json.loads(receipt_path.read_text(encoding="utf-8"))
        self.assertEqual(receipt.get("min_api"), 19)
        self.assertEqual(receipt.get("dex_version"), "035")
        self.assertTrue(receipt.get("v1_signature_verified"))
        self.assertTrue(receipt.get("v2_signature_verified"))
        self.assertTrue(receipt.get("network_permission"))
        self.assertEqual(receipt.get("package"), "com.xiaobai.bilimusic")

        # Verify APK exists and has non-zero size
        apk_path = Path(receipt["apk"])
        self.assertTrue(apk_path.is_file())
        self.assertGreater(apk_path.stat().st_size, 50000)

    def test_10_navidrome_source_parsing(self):
        """Verify Navidrome Subsonic 1.16.1 search response parsing, cover art and stream URLs."""
        self.run_harness("navidrome_parsing")

    def test_11_navidrome_auth_token(self):
        """Verify Subsonic token = md5(password + salt) and URL parameter construction."""
        self.run_harness("navidrome_auth_token")

    def test_12_netease_source_parsing(self):
        """Verify NetEase Cloud Music search parsing, artist join, and outer media stream URL."""
        self.run_harness("netease_parsing")

    def test_13_qqmusic_source_parsing(self):
        """Verify QQ Music search parsing, JSONP stripping, and C400 stream URL."""
        self.run_harness("qqmusic_parsing")

    def test_14_local_source_cache(self):
        """Verify Priority 1 local music file scanning and LRU memory cache lookup."""
        self.run_harness("local_source_cache")

    def test_15_waterfall_priority_fallback(self):
        """Verify strict priority waterfall: Local -> Bili -> Navidrome -> NetEase -> QQ Music."""
        self.run_harness("waterfall_priority_fallback")

    def test_16_credential_security(self):
        """Verify Navidrome credentials are never hardcoded and loaded dynamically from config."""
        self.run_harness("credential_security")

    def test_17_proxy_routing_policy(self):
        """Verify only Bilibili streams require loopback proxy, other sources direct play."""
        self.run_harness("proxy_routing_policy")

    def test_19_decodable_audio_selection(self):
        """The extractor must pick a decodable stream: lowest-bandwidth AAC,
        falling back to lowest overall when no AAC is offered."""
        import tempfile, json as _json
        src = """
package com.xiaobai.bilimusic;
import org.json.JSONObject;
import java.util.*;
public class DecodablePick {
  public static void main(String[] a) throws Exception {
    JSONObject hi = new JSONObject(); hi.put("codecs","mp4a.40.2"); hi.put("bandwidth",192000);
    JSONObject lo = new JSONObject(); lo.put("codecs","mp4a.40.2"); lo.put("bandwidth",64000);
    JSONObject at = new JSONObject(); at.put("codecs","atrc"); at.put("bandwidth",32000);
    List<JSONObject> list = new ArrayList<JSONObject>(); list.add(hi); list.add(lo); list.add(at);
    JSONObject pick = BiliMusicExtractor.selectDecodableAudio(list);
    List<JSONObject> list2 = new ArrayList<JSONObject>();
    JSONObject hi2 = new JSONObject(); hi2.put("codecs","atrc"); hi2.put("bandwidth",128000);
    list2.add(at); list2.add(hi2);
    JSONObject pick2 = BiliMusicExtractor.selectDecodableAudio(list2);
    if (pick.optInt("bandwidth")==64000 && pick2.optInt("bandwidth")==32000)
        System.out.println("PASS decodable audio selection");
    else
        System.out.println("PICK=" + pick.optInt("bandwidth") + " PICK2=" + pick2.optInt("bandwidth"));
  }
}
"""
        with tempfile.TemporaryDirectory(prefix='bili-pick-') as td:
            tdir = Path(td)
            (tdir / 'com' / 'xiaobai' / 'bilimusic').mkdir(parents=True)
            (tdir / 'com' / 'xiaobai' / 'bilimusic' / 'DecodablePick.java').write_text(src, encoding='utf-8')
            cp = os.pathsep.join([str(self.classes_dir), str(LIBS_DIR / "okhttp-3.2.0.jar"), str(LIBS_DIR / "okio-1.6.0.jar"), str(TEST_LIB)])
            c = subprocess.run(['javac','-cp',cp,'-d',tdir,str(tdir/'com/xiaobai/bilimusic/DecodablePick.java')],capture_output=True,text=True,timeout=60)
            self.assertEqual(c.returncode,0,c.stderr)
            r = subprocess.run(['java','-cp',os.pathsep.join([str(tdir),cp]),'com.xiaobai.bilimusic.DecodablePick'],capture_output=True,text=True,timeout=30)
            self.assertIn('PASS decodable audio selection', r.stdout, r.stdout + r.stderr)

    def test_18_navidrome_candidate_ranking(self):
        """Verify Navidrome candidate ranking: exact title match beats fuzzy server
        results such as 「しとど晴天大迷惑」 for a 「晴天」 request (offline fixture)."""
        self.run_harness("navidrome_candidate_ranking")


if __name__ == "__main__":
    unittest.main(verbosity=2)
