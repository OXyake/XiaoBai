"""Real production PcmVad + pinned TTS WAVs and deterministic PCM negative controls.

Host JDK only; no Android runtime, microphone, device, ASR or network. Optional
XIAOBAI_PCM_VAD_SOURCE selects a preserved/mutated PcmVad.java for red checks.
XIAOBAI_PCM_VAD_EVIDENCE retains inputs, actual emitted WAVs and JSON results in
an explicitly new directory; normal discovery uses an isolated temporary folder.
"""
import array
import hashlib
import json
import math
import os
from pathlib import Path
import random
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
import wave

HERE = Path(__file__).resolve().parent
SOURCE = HERE.parent / "src/com/xiaobai/core/PcmVad.java"
FIXTURES = HERE / "fixtures/pcm-vad"
RATE = 16000


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def read_wav(path):
    with wave.open(str(path), "rb") as wav:
        assert (wav.getnchannels(), wav.getsampwidth(), wav.getframerate(), wav.getcomptype()) == (1, 2, RATE, "NONE")
        samples = array.array("h", wav.readframes(wav.getnframes()))
    if sys.byteorder != "little":
        samples.byteswap()
    return list(samples)


def write_wav(path, samples):
    pcm = array.array("h", samples)
    if sys.byteorder != "little":
        pcm.byteswap()
    with wave.open(str(path), "wb") as wav:
        wav.setnchannels(1)
        wav.setsampwidth(2)
        wav.setframerate(RATE)
        wav.writeframes(pcm.tobytes())


def tone(count, amplitude=6000, dc=0):
    return [round(dc + amplitude * math.sin(2 * math.pi * 250 * i / RATE)) for i in range(count)]


def surrounded(samples):
    # Explicit acoustic lead/trail, not an invented accept()/flush API.
    return [0] * 5120 + samples + [0] * 16000


def _constant(text, pattern, name):
    match = re.search(pattern, text)
    if not match:
        raise AssertionError("PcmVad source lost the " + name + " constant")
    return int(match.group(1))


def acoustic_end(samples):
    # Independent, fixed 10ms / RMS >= 200 annotation of the input WAV.
    # This is an acoustic endpoint proxy, not VAD state or a human label.
    end = None
    for start in range(0, len(samples), 160):
        frame = samples[start:start + 160]
        dc = sum(frame) / len(frame)
        if sum((x - dc) ** 2 for x in frame) / len(frame) >= 200 ** 2:
            end = start + len(frame)
    return end


class PcmVadWavTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if os.environ.get("XIAOBAI_PCM_VAD_EVIDENCE"):
            cls.work = Path(os.environ["XIAOBAI_PCM_VAD_EVIDENCE"]).resolve()
            cls.work.mkdir(parents=True, exist_ok=False)
        else:
            cls.temp = tempfile.TemporaryDirectory(prefix="pcm-vad-wav-")
            cls.addClassCleanup(cls.temp.cleanup)
            cls.work = Path(cls.temp.name)
        cls.source = Path(os.environ.get("XIAOBAI_PCM_VAD_SOURCE", SOURCE)).resolve()
        cls.source_hash = digest(cls.source)
        # Derive pre-roll/tail expectations from the production constants so a
        # deliberate change in PcmVad.java cannot silently invalidate them.
        text = cls.source.read_text()
        cls.pre_roll_frames = _constant(text, r"preRoll = new short\[(\d+)\]", "preRoll ring size")
        cls.warmup_calls = _constant(text, r"private int warmup = (\d+);", "warmup")
        cls.retain_tail = _constant(text, r"lastVoiced \+ (\d+)\); // retain", "retained tail")
        cls.fixtures = json.loads((FIXTURES / "manifest.json").read_text())
        if len(cls.fixtures) != 7 or len({r["name"] for r in cls.fixtures}) != 7:
            raise AssertionError("expected seven distinct pinned TTS WAVs")
        for row in cls.fixtures:
            if digest(FIXTURES / row["wav"]) != row["sha256"]:
                raise AssertionError("fixture digest mismatch: " + row["name"])
            read_wav(FIXTURES / row["wav"])
        cls.classes = cls.work / "classes"
        cls.classes.mkdir()
        command = ["javac", "-encoding", "UTF-8", "-d", str(cls.classes),
                   str(cls.source), str(HERE / "PcmVadWavHarness.java")]
        result = subprocess.run(command, capture_output=True, text=True, timeout=45)
        (cls.work / "compile.json").write_text(json.dumps({"command": command,
            "source_sha256": cls.source_hash, "harness_sha256": digest(HERE / "PcmVadWavHarness.java"),
            "exit_code": result.returncode, "stdout": result.stdout, "stderr": result.stderr}, indent=2) + "\n")
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    @classmethod
    def tearDownClass(cls):
        if digest(cls.source) != cls.source_hash:
            raise AssertionError("source changed during WAV regression")

    def run_wav(self, name, samples=None, fixture=None, media=False, chunks="512", reset_at=-1):
        folder = self.work / name
        folder.mkdir()
        wav = folder / "input.wav"
        if fixture:
            shutil.copyfile(FIXTURES / (fixture + ".wav"), wav)
        else:
            write_wav(wav, samples)
        command = ["java", "-cp", str(self.classes), "com.xiaobai.core.PcmVadWavHarness",
                   str(wav), str(folder), str(media).lower(), chunks, str(reset_at)]
        result = subprocess.run(command, capture_output=True, text=True, timeout=15)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        report = json.loads(result.stdout)
        report.update(name=name, command=command, source_sha256=self.source_hash,
                      input_sha256=digest(wav), media=media, chunks=chunks, reset_at=reset_at)
        endpoint = acoustic_end(read_wav(wav))
        report["input_acoustic_end_samples"] = endpoint
        report["endpoint_method"] = "last 10ms input window with DC-corrected RMS >= 200"
        for segment in report["segments"]:
            emitted = folder / segment["wav"]
            segment["sha256"] = digest(emitted)
            segment["delay_from_input_acoustic_end_ms"] = (
                (segment["end"] - endpoint) * 1000 / RATE if endpoint is not None else None)
            self.assertEqual(len(read_wav(emitted)), segment["samples"])
        (folder / "result.json").write_text(json.dumps(report, indent=2) + "\n")
        self.assertEqual(report["input_samples"], len(read_wav(wav)))
        return report, folder

    def pre_roll(self, lead, chunk):
        """Zero samples the segment carries before speech that follows silence.

        PcmVad.accept() returns before writing the ring for the first `warmup`
        calls, keeps the last `preRoll.length` below-trigger frames and appends
        the triggering frame afterwards. That trigger frame is the first speech
        frame, so only the retained silent frames form the zero prefix.
        """
        frames = lead // chunk
        return min(self.pre_roll_frames, max(0, frames - self.warmup_calls)) * chunk

    def full_pre_roll(self, chunk):
        return self.pre_roll_frames * chunk

    def assert_quiet(self, report):
        self.assertEqual(report["segments"], [], report)
        self.assertFalse(report["talking"], report)

    def assert_single(self, report):
        self.assertEqual(len(report["segments"]), 1, report)
        self.assertFalse(report["talking"], report)
        self.assertLessEqual(report["segments"][0]["samples"], 96000)

    def assert_pcm_equal(self, actual, expected, where=""):
        """Compare PCM lists without unittest's difflib.

        assertEqual on two 96k-sample lists asks difflib to diff multi-megabyte
        reprs, which looks exactly like a hung test (discovery stalled until the
        external timeout). Report a bounded, actionable mismatch instead.
        """
        if actual == expected:
            return
        prefix = (where + " ") if where else ""
        if len(actual) != len(expected):
            raise AssertionError("%slength %d != expected %d (head %r vs %r)"
                                 % (prefix, len(actual), len(expected),
                                    actual[:8], expected[:8]))
        for i, (got, want) in enumerate(zip(actual, expected)):
            if got != want:
                lo = max(0, i - 4)
                raise AssertionError("%sfirst mismatch at sample %d: got %r want %r"
                                     % (prefix, i, actual[lo:i + 5], expected[lo:i + 5]))
        raise AssertionError("%sdiffers without an index mismatch" % prefix)

    def test_zero_tail_trim_preserves_capture_endpoint_and_exact_prefix(self):
        for media in (False, True):
            report, folder = self.run_wav("trim-zero-" + str(media),
                surrounded(tone(7680)), media=media, chunks="320")
            self.assert_single(report)
            segment = report["segments"][0]
            self.assertEqual(segment["end"], 5120 + 7680 + 10240)
            self.assert_pcm_equal(read_wav(folder / segment["wav"]),
                                  [0] * self.pre_roll(5120, 320) + tone(7680) + [0] * 2560,
                                  "zero-tail")

    def test_nonzero_discard_region_preserves_weak_tail(self):
        for media in (False, True):
            # Even a single +/-1 pair beyond the retained 160ms prevents trim;
            # energy below the stop threshold is not proof of silence.
            for amplitude in (1, 900):
                tail = [0] * 3200 + [amplitude, -amplitude] + [0] * (10240 - 3202)
                report, folder = self.run_wav("weak-tail-" + str(media) + "-" + str(amplitude),
                    [0] * 5120 + tone(7680) + tail, media=media, chunks="320")
                self.assert_single(report)
                self.assertEqual(report["segments"][0]["end"], 5120 + 7680 + 10240)
                self.assert_pcm_equal(read_wav(folder / report["segments"][0]["wav"]),
                                      [0] * self.pre_roll(5120, 320) + tone(7680) + tail, "weak-tail")

    def test_capacity_cutoff_keeps_full_tail_before_endpoint(self):
        for media, maximum in ((False, 96000), (True, 64000)):
            # Capacity fills before the ordinary 640ms endpoint is established,
            # so the buffer is cut at its maximum; the prefix is still the
            # retained pre-roll ring, not the whole 5120-sample lead.
            voice = tone(maximum - 1280 - 5120)
            report, folder = self.run_wav("trim-capacity-" + str(media),
                [0] * 5120 + voice + [0] * 5120, media=media, chunks="320")
            self.assert_single(report)
            expected = ([0] * self.pre_roll(5120, 320) + voice + [0] * 5120)[:maximum]
            self.assert_pcm_equal(read_wav(folder / report["segments"][0]["wav"]),
                                  expected, "capacity-cutoff media=%s" % media)

    def test_short_tts_commands_emit_real_pcm(self):
        for name in ("next", "previous", "resume"):
            with self.subTest(name=name):
                report, folder = self.run_wav("short-" + name, fixture=name)
                self.assert_single(report)
                # Verify exact output PCM, including DC correction, pre-roll and tail;
                # a nonempty placeholder or silence-only segment is not a pass.
                segment = report["segments"][0]
                original = read_wav(folder / "input.wav")
                cleaned = []
                for start in range(0, len(original), 512):
                    frame = original[start:start + 512]
                    dc = int(sum(frame) / len(frame))  # Java truncates toward zero.
                    cleaned.extend(max(-32768, min(32767, x - dc)) for x in frame)
                expected = cleaned[segment["start"]:segment["start"] + segment["samples"]]
                output = read_wav(folder / segment["wav"])
                self.assert_pcm_equal(output, expected, "short-" + name)
                self.assertGreater(math.sqrt(sum(x*x for x in output) / len(output)), 500)
                # Retain most of the whole WAV's acoustic energy, not just a click.
                self.assertGreater(sum(x*x for x in output) / sum(x*x for x in cleaned), .90)

    def assert_complete_pcm(self, report, folder):
        self.assert_single(report)
        original = read_wav(folder / "input.wav")
        chunks = [int(n) for n in report["chunks"].split(",")]
        cleaned = []
        offset = calls = 0
        while offset < len(original):
            count = min(chunks[calls % len(chunks)], len(original) - offset)
            frame = original[offset:offset + count]
            dc = int(sum(frame) / count)
            cleaned.extend(max(-32768, min(32767, x - dc)) for x in frame)
            offset += count
            calls += 1
        segment = report["segments"][0]
        start = segment["start"]
        end = start + segment["samples"]
        output = read_wav(folder / segment["wav"])
        self.assert_pcm_equal(output, cleaned[start:end], "complete-pcm")
        retained = sum(x*x for x in output) / sum(x*x for x in cleaned)
        (folder / "quality.json").write_text(json.dumps({"retained_energy": retained,
            "exact_dc_corrected_pcm": True, "start": start, "end": end}, indent=2) + "\n")
        self.assertGreater(retained, .98, report)
        self.assertGreaterEqual(end, report["input_acoustic_end_samples"], report)

    def test_all_seven_pinned_tts_emit_one_complete_segment_with_bounded_delay(self):
        # Includes wake word + command and weather compounds. The oracle is a
        # whole utterance, not merely some nonempty output from a sentence fragment.
        for row in self.fixtures:
            for chunks in ("512", "256", "320", "137,512,79,320"):
                with self.subTest(name=row["name"], chunks=chunks):
                    report, folder = self.run_wav("corpus-" + row["name"] + "-" + chunks,
                                                fixture=row["name"], chunks=chunks)
                    self.assert_complete_pcm(report, folder)
                    delay = report["segments"][0]["delay_from_input_acoustic_end_ms"]
                    self.assertGreaterEqual(delay, 300, report)
                    self.assertLessEqual(delay, 700, report)

    def test_compound_pause_bridging_and_exact_endpoint_delay(self):
        # Known sample endpoints, independent of the VAD's stop/voiced counters.
        # A 600ms intra-utterance pause must survive, then a 640ms tail ends it.
        for media in (False, True):
            for chunks in ("512", "256", "320", "137,512,79,320"):
                with self.subTest(media=media, chunks=chunks):
                    samples = [0] * 5120 + tone(7680) + [0] * 9600 + tone(6400, 8000)
                    endpoint = len(samples)
                    report, folder = self.run_wav("compound-" + str(media) + "-" + chunks,
                        samples + [0] * 16000, media=media, chunks=chunks)
                    self.assert_complete_pcm(report, folder)
                    delay = report["segments"][0]["end"] - endpoint
                    largest = max(int(n) for n in chunks.split(","))
                    self.assertGreaterEqual(delay, 10240 - largest, report)
                    self.assertLess(delay, 10240 + 2 * largest, report)
                    if chunks == "320":
                        self.assertEqual(delay, 10240, report)

    def test_exact_640ms_pause_separates_independent_phrases(self):
        for media in (False, True):
            with self.subTest(media=media):
                lead, first, second = [0] * 5120, tone(7680), tone(6400, 8000)
                samples = lead + first + [0] * 10240 + second + [0] * 16000
                report, folder = self.run_wav("separation-" + str(media), samples,
                                            media=media, chunks="320")
                self.assertEqual(len(report["segments"]), 2, report)
                self.assertFalse(report["talking"], report)
                a, b = report["segments"]
                self.assertEqual(a["end"], len(lead) + len(first) + 10240)
                self.assertEqual(b["end"], len(lead) + len(first) + 10240 + len(second) + 10240)
                self.assert_pcm_equal(read_wav(folder / a["wav"]),
                                      [0] * self.pre_roll(5120, 320) + first + [0] * 2560,
                                      "reset-a")
                self.assert_pcm_equal(read_wav(folder / b["wav"]),
                                      second + [0] * 2560, "reset-b")

    def test_short_endpoint_delay_does_not_grow_with_preroll_or_silence(self):
        for count in (2560, 7680, 19200, 32000):
            for media in (False, True):
                with self.subTest(count=count, media=media):
                    endpoint = 5120 + count
                    report, _ = self.run_wav("tail-" + str(count) + "-" + str(media),
                        surrounded(tone(count)), media=media, chunks="320")
                    self.assert_single(report)
                    self.assertEqual(report["segments"][0]["end"] - endpoint, 10240, report)

    def test_short_tts_with_leading_silence_and_partial_reads(self):
        for chunks in ("256", "320", "137,512,79,320"):
            for name in ("next", "previous", "resume"):
                with self.subTest(name=name, chunks=chunks):
                    samples = surrounded(read_wav(FIXTURES / (name + ".wav")))
                    report, _ = self.run_wav("partial-" + name + "-" + chunks, samples, chunks=chunks)
                    self.assert_single(report)

    def test_silence_dc_and_low_amplitude_noise_are_negative(self):
        rng = random.Random(173)
        controls = {"silence": [0] * 48000, "dc": [-2700] * 48000,
                    "noise": [rng.randint(-400, 400) for _ in range(48000)],
                    "dc-noise": [-2700 + rng.randint(-400, 400) for _ in range(48000)]}
        for name, samples in controls.items():
            for media in (False, True):
                with self.subTest(name=name, media=media):
                    report, _ = self.run_wav("negative-" + name + str(media), samples, media=media)
                    self.assert_quiet(report)

    def test_click_and_subminimum_bursts_are_negative(self):
        controls = {"click": [32767] + [0] * 511,
                    "32ms": tone(512), "96ms": tone(1536), "128ms": tone(2048)}
        for name, samples in controls.items():
            for media in (False, True):
                with self.subTest(name=name, media=media):
                    report, _ = self.run_wav("burst-" + name + str(media), surrounded(samples), media=media)
                    self.assert_quiet(report)

    def test_160ms_boundary_counts_voice_not_padding(self):
        # 320-sample reads make the 160ms (2560 samples) boundary exact.
        for count, expected in ((2240, 0), (2560, 1)):
            report, _ = self.run_wav("boundary-" + str(count), surrounded(tone(count)), chunks="320")
            self.assertEqual(len(report["segments"]), expected, report)
            self.assertFalse(report["talking"])

    def test_separated_clicks_do_not_accumulate(self):
        samples = [0] * 5120 + (tone(512) + [0] * 8192) * 12 + [0] * 16000
        for media in (False, True):
            with self.subTest(media=media):
                report, _ = self.run_wav("separate-clicks-" + str(media), samples, media=media)
                self.assert_quiet(report)
                self.assertEqual(len(report["candidates"]), 12)
                # Subminimum candidates still expire at 320ms, even when an
                # accepted speech candidate gets a longer pause budget.
                for i, candidate in enumerate(report["candidates"]):
                    endpoint = 5120 + i * (512 + 8192) + 512
                    self.assertEqual(candidate["end"] - endpoint, 5120)

    def test_media_trigger_stays_stricter(self):
        # RMS around 2100: ordinary speech path passes, media background stays out.
        for media, expected in ((False, 1), (True, 0)):
            report, _ = self.run_wav("media-gate-" + str(media), surrounded(tone(8192, 3000)), media=media)
            self.assertEqual(len(report["segments"]), expected, report)
            self.assertFalse(report["talking"])
        report, _ = self.run_wav("media-loud-short", surrounded(tone(3584)), media=True)
        self.assert_single(report)

    def test_warmup_still_discards_initial_transient(self):
        report, _ = self.run_wav("warmup", tone(2560) + [0] * 16000)
        self.assert_quiet(report)
        self.assertEqual(report["candidates"], [])

    def test_reset_discards_pending_speech_then_accepts_new_phrase(self):
        reset_at = 5120 + 8192
        prefix = [0] * 5120 + tone(8192)
        report, _ = self.run_wav("reset-drop", prefix + [0] * 16000, reset_at=reset_at)
        self.assert_quiet(report)
        report, _ = self.run_wav("reset-new", prefix + surrounded(tone(3584)), reset_at=reset_at)
        self.assert_single(report)
        self.assertEqual(report["segments"][0]["samples"],
                         self.pre_roll(5120, 512) + 3584 + 2560)

    def test_two_short_phrases_emit_once_each_without_stale_pcm(self):
        first_input = surrounded(tone(3584))
        first_input += [0] * (-len(first_input) % 512)
        samples = first_input + surrounded(tone(4096, 8000))
        report, folder = self.run_wav("two-phrases", samples)
        self.assertEqual(len(report["segments"]), 2, report)
        self.assertFalse(report["talking"])
        first, second = [read_wav(folder / s["wav"]) for s in report["segments"]]
        self.assertLess(max(first), max(second))
        self.assertEqual(len(first), self.pre_roll(5120, 512) + 3584 + 2560)
        # The gap between the two phrases is continuous silence, so the ring
        # refills completely and the second segment carries a full pre-roll.
        self.assertEqual(len(second), self.full_pre_roll(512) + 4096 + 2560)

    def test_existing_long_speech_and_dc_removal(self):
        report, folder = self.run_wav("long-dc", surrounded(tone(12288, dc=-2700)))
        self.assert_single(report)
        output = read_wav(folder / report["segments"][0]["wav"])
        self.assertLess(abs(sum(output) / len(output)), 10)

    def test_persistent_energy_is_bounded_in_both_modes(self):
        for media in (False, True):
            with self.subTest(media=media):
                report, _ = self.run_wav("bounded-" + str(media), surrounded(tone(128000)), media=media)
                self.assertGreater(len(report["segments"]), 0)
                self.assertFalse(report["talking"])
                for segment in report["segments"]:
                    # Existing media cutoff is evaluated after a <=512-sample append.
                    self.assertLessEqual(segment["samples"], 64000 + 511 if media else 96000)

    def test_last_partial_frame_is_processed_with_actual_count(self):
        report, _ = self.run_wav("last-partial", surrounded(tone(3584)) + [0] * 17)
        self.assert_single(report)
        self.assertEqual(report["calls"], math.ceil(report["input_samples"] / 512))


if __name__ == "__main__":
    unittest.main(verbosity=2)
