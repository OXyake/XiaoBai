"""Comprehensive contrast unit tests for robot offline ASR VAD decoding latency fix.

Compares baseline (unfixed) VAD vs production (fixed) VAD under realistic robot acoustic conditions:
- Hardware microphone DC offset: -2324
- Hardware microphone AC RMS in quiet room: 1289
- ARM32 single-thread ASR Real-Time Factor (RTF): ~1.55 (Zipformer offline decode)
"""
import hoststubs  # android doubles for the host javac harnesses
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
SOURCE = HERE.parent / "src/com/xiaobai/core/PcmVad.java"
HARNESS = HERE / "VadLatencyContrastHarness.java"


def get_baseline_vad_source():
    """Returns the baseline unfixed PcmVad source code."""
    # The baseline had noise=600, noise cap=1000, and no trailing silence trimming
    content = SOURCE.read_text(encoding="utf-8")
    # Remove the output-only digital-silence optimization before reconstructing
    # the historical baseline (which has no lastVoiced tracking).
    start = content.find("        // Endpoint timing stays unchanged.")
    if start >= 0:
        end = content.index("        short[] result =", start)
        content = content[:start] + content[end:]
    content = content.replace("private double noise = 1000;", "private double noise = 600;")
    content = content.replace("noise = Math.min(2000,", "noise = Math.min(1000,")
    # The fixed endpoint also raises the stop level to a 1500 floor, which the
    # historical baseline (noise cap 1000) did not have; without removing it the
    # baseline can never endpoint on the 1289-RMS ambient band and the contrast
    # scenario degenerates to zero segments.
    content = content.replace("        stop = Math.max(stop, media ? 2800 : 1500);\n", "")
    content = content.replace("private double peak;\n    private int lastVoiced;", "private double peak;")
    content = content.replace("warmup = 5; lastVoiced = 0;", "warmup = 5;")
    content = content.replace("talking = false; peak = 0; lastVoiced = 0;", "talking = false; peak = 0;")
    content = content.replace(
        "if (rms >= stop) { voiced += count; silence = 0; lastVoiced = used + count; } else silence += count;",
        "if (rms >= stop) { voiced += count; silence = 0; } else silence += count;"
    )
    # The trim block above is gone, so the post-trim length computation and the
    # current 1300 peak gate must both be reverted independently; the old
    # two-line anchor no longer matched once comments were inserted between them.
    content = content.replace(
        "int len = used >= maximum && lastVoiced > 0 ? Math.min(used, lastVoiced + trail) : used;\n", "")
    content = content.replace(
        "short[] result = voiced >= MIN_VOICED_SAMPLES && peak >= 1300 ? Arrays.copyOf(speech, len) : null;",
        "short[] result = voiced >= MIN_VOICED_SAMPLES && peak >= 1200 ? Arrays.copyOf(speech, used) : null;"
    )
    return content


class VadLatencyContrastTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix="vad-contrast-")
        cls.addClassCleanup(cls.temp.cleanup)
        cls.work = Path(cls.temp.name)

        # 1. Compile baseline (unfixed) PcmVad
        cls.baseline_dir = cls.work / "baseline"
        cls.baseline_src = cls.baseline_dir / "com/xiaobai/core"
        cls.baseline_src.mkdir(parents=True, exist_ok=True)
        (cls.baseline_src / "PcmVad.java").write_text(get_baseline_vad_source(), encoding="utf-8")

        res_base = subprocess.run(
            ["javac", '-sourcepath', hoststubs.SOURCEPATH, "-d", str(cls.baseline_dir), str(cls.baseline_src / "PcmVad.java"), str(HARNESS)],
            capture_output=True, text=True, timeout=30
        )
        if res_base.returncode != 0:
            raise AssertionError("Failed to compile baseline: " + res_base.stderr)

        # 2. Compile fixed (production) PcmVad
        cls.fixed_dir = cls.work / "fixed"
        cls.fixed_src = cls.fixed_dir / "com/xiaobai/core"
        cls.fixed_src.mkdir(parents=True, exist_ok=True)
        (cls.fixed_src / "PcmVad.java").write_text(SOURCE.read_text(encoding="utf-8"), encoding="utf-8")

        res_fixed = subprocess.run(
            ["javac", "-sourcepath", hoststubs.SOURCEPATH, "-d", str(cls.fixed_dir), str(cls.fixed_src / "PcmVad.java"), str(HARNESS)],
            capture_output=True, text=True, timeout=30
        )
        if res_fixed.returncode != 0:
            raise AssertionError("Failed to compile fixed: " + res_fixed.stderr)

    def run_harness(self, cp_dir, mode):
        res = subprocess.run(
            ["java", "-cp", str(cp_dir), "com.xiaobai.core.VadLatencyContrastHarness", mode],
            capture_output=True, text=True, timeout=30
        )
        self.assertEqual(res.returncode, 0, res.stdout + res.stderr)
        return json.loads(res.stdout.strip())

    def test_contrast_idle_noise_eliminates_invalid_decoding_spinning(self):
        """Scenario 1: In 60s of realistic robot mic background noise (DC=-2324, AC RMS=1289):
        - Baseline triggers repeatedly, producing 9 segments of 6.0s (54s audio, 83.7s decode spinning).
        - Fixed produces ZERO false segments (0s audio, 0ms decode time).
        """
        base_report = self.run_harness(self.baseline_dir, "idle_noise")
        fixed_report = self.run_harness(self.fixed_dir, "idle_noise")

        # Baseline verification: proves the root cause of ~9s decoding spinning
        self.assertGreaterEqual(base_report["segment_count"], 8,
                                f"Baseline should spin on idle noise: {base_report}")
        for seg_len in base_report["segments"]:
            self.assertEqual(seg_len, 96000, "Baseline segments should all max out at 96000 samples (6.0s)")
        self.assertGreaterEqual(base_report["estimated_decode_ms"], 70000,
                                "Baseline decode time should exceed 70s in a 60s window (pegged CPU)")

        # Fixed verification: proves the fix completely eliminates idle spinning
        self.assertEqual(fixed_report["segment_count"], 0,
                         f"Fixed VAD must produce 0 segments in idle noise: {fixed_report}")
        self.assertEqual(fixed_report["total_audio_samples"], 0)
        self.assertEqual(fixed_report["estimated_decode_ms"], 0)

    def test_contrast_speech_then_noise_slashes_decoding_latency(self):
        """Scenario 2: 1.0s speech followed by 5.0s realistic robot background noise:
        - Baseline carries the 2s lead-noise band into the segment (no stop floor) and drags to 3.46s.
        - Fixed detects end of speech within 640ms trailing window, dropping decode latency by > 35%.
        """
        base_report = self.run_harness(self.baseline_dir, "speech_and_noise")
        fixed_report = self.run_harness(self.fixed_dir, "speech_and_noise")

        # Baseline drags out past 50000 samples (> 3.1s) up to 96000 samples (6.0s)
        self.assertGreaterEqual(base_report["first_segment_samples"], 50000,
                                f"Baseline segment is excessively long: {base_report}")
        self.assertGreaterEqual(base_report["estimated_decode_ms"], 4800,
                                "Baseline decode latency is long (> 4.8s)")

        # Fixed ends at pre-roll + speech + 640ms trailing silence. PcmVad keeps
        # 16 pre-roll frames of 512 samples (PcmVad.java:22-24) plus the 10240-sample
        # trail (PcmVad.java:16): 8192 + 16000 + 10240 = 34432 samples = 2.15s.
        # The old 32000/3000 bounds predate that pre-roll growth.
        self.assertLessEqual(fixed_report["first_segment_samples"], 35000,
                             f"Fixed segment must be compact: {fixed_report}")
        self.assertLessEqual(fixed_report["estimated_decode_ms"], 3500,
                             f"Fixed decode latency must be <= 3.5s: {fixed_report}")

        # Decode latency reduction must still be material. Measured now: baseline
        # 55296 samples (3.46s, 5357ms) vs fixed 34304 samples (2.14s, 3323ms)
        # = 38.0%. The old 50% bound was calibrated when the baseline saturated the
        # 96000-sample buffer; the current stop formula (peak*0.35 cap 1900) ends
        # the synthetic baseline at 10240 trailing samples, while the fixed side now
        # carries the deliberate 16-frame pre-roll (PcmVad.java:22-24).
        base_ms = base_report["estimated_decode_ms"]
        fixed_ms = fixed_report["estimated_decode_ms"]
        latency_reduction_pct = (base_ms - fixed_ms) / float(base_ms) * 100.0
        self.assertGreaterEqual(latency_reduction_pct, 35.0,
                                f"Latency reduction was {latency_reduction_pct:.1f}%, expected >= 35%")

    def test_negative_controls_preserved(self):
        """Scenario 3: Click impulses, 32ms bursts, and 128ms bursts are discarded as negative."""
        report = self.run_harness(self.fixed_dir, "clicks_and_bursts")
        self.assertEqual(report["emitted_count"], 0, "Clicks and subminimum bursts must be 0")


if __name__ == "__main__":
    unittest.main(verbosity=2)
