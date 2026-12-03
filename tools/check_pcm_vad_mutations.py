#!/usr/bin/env python3
"""Check VAD regressions against mutations in host-only source copies.

Every mutation must fail its named behavioral assertion after successful Java
compilation; setup errors do not count as detection. Never edits production.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "offline-core/src/com/xiaobai/core/PcmVad.java"
TESTS = ROOT / "offline-core/tests"
MUTATIONS = (
    ("restore-500ms", "short_tts_commands_emit_real_pcm",
     "MIN_VOICED_SAMPLES = 2560", "MIN_VOICED_SAMPLES = 8000",
     "AssertionError: 0 != 1"),
    ("count-padding-as-voice", "click_and_subminimum_bursts_are_negative",
     "short[] result = voiced >= MIN_VOICED_SAMPLES", "short[] result = used >= MIN_VOICED_SAMPLES",
     "AssertionError: Lists differ:"),
    ("remove-duration-gate", "click_and_subminimum_bursts_are_negative",
     "short[] result = voiced >= MIN_VOICED_SAMPLES", "short[] result = voiced >= 0",
     "AssertionError: Lists differ:"),
    ("remove-media-trigger", "media_trigger_stays_stricter",
     "media ? Math.max(noise * 1.7, 3500) : Math.max(noise * 1.7, 1200)",
     "Math.max(noise * 1.7, 1200)", "AssertionError: 1 != 0"),
    ("restore-short-speech-trail", "compound_pause_bridging_and_exact_endpoint_delay",
     "SPEECH_TRAIL_SAMPLES = 10240", "SPEECH_TRAIL_SAMPLES = 5120",
     "AssertionError: 2 != 1"),
    ("extend-speech-trail", "short_endpoint_delay_does_not_grow_with_preroll_or_silence",
     "SPEECH_TRAIL_SAMPLES = 10240", "SPEECH_TRAIL_SAMPLES = 15360",
     "AssertionError: 15360 != 10240"),
)


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    original = SOURCE.read_text()
    source_hash = digest(SOURCE)
    receipt = {"source": str(SOURCE.relative_to(ROOT)), "source_sha256": source_hash,
               "test_sha256": digest(TESTS / "test_pcm_vad_wav.py"),
               "device_test": False, "mutations": []}
    for name, case, old, new, assertion in MUTATIONS:
        if original.count(old) != 1:
            raise AssertionError("expected one mutation site: " + name)
        folder = output / name
        folder.mkdir()
        source = folder / "PcmVad.java"
        source.write_text(original.replace(old, new))
        env = dict(os.environ, XIAOBAI_PCM_VAD_SOURCE=str(source),
                   XIAOBAI_PCM_VAD_EVIDENCE=str(folder / "evidence"), PYTHONPATH=str(TESTS))
        test = "test_pcm_vad_wav.PcmVadWavTests.test_" + case
        command = [sys.executable, "-m", "unittest", "-v", test]
        result = subprocess.run(command, cwd=ROOT, env=env, capture_output=True, text=True, timeout=90)
        log = result.stdout + result.stderr
        logpath = folder / "test.log"
        logpath.write_text(log)
        compile_path = folder / "evidence/compile.json"
        compiled = compile_path.is_file() and json.loads(compile_path.read_text())["exit_code"] == 0
        detected = (compiled and result.returncode == 1 and "FAIL: test_" + case in log
                    and assertion in log and "FAILED (failures=" in log and "ERROR:" not in log)
        receipt["mutations"].append({"name": name, "test": test, "old": old, "new": new,
            "source_sha256": digest(source), "command": command, "compiled": compiled,
            "exit_code": result.returncode, "expected_assertion": assertion, "detected": detected,
            "log": str(logpath.relative_to(output)), "log_sha256": digest(logpath)})
        (output / "results.json").write_text(json.dumps(receipt, indent=2) + "\n")
        print(name + ": detected=" + str(detected), flush=True)
    receipt["source_unchanged"] = digest(SOURCE) == source_hash
    receipt["all_detected"] = receipt["source_unchanged"] and all(r["detected"] for r in receipt["mutations"])
    (output / "results.json").write_text(json.dumps(receipt, indent=2) + "\n")
    return 0 if receipt["all_detected"] else 1


if __name__ == "__main__":
    sys.exit(main())
