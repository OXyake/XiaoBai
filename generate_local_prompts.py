#!/usr/bin/env python3
"""Generate local prompt MP3s (Yunxia voice) and push them to the robot.

Every prompt is loudness-normalised to TARGET_LUFS (integrated, EBU R128) so
canned replies match TTS speech level. Peaks are limited to keep headroom.
"""
import json
import os
import re
import shutil
import subprocess
import tempfile
from pathlib import Path

PHRASES_FILE = "/root/work/xiaobai-ai/local_phrases.json"
OUT_DIR = "/root/work/xiaobai-ai/data/prompts"
BIN_TTS = "/opt/xiaobai-venv/bin/edge-tts"
VOICE = "zh-CN-YunxiaNeural"
FFMPEG = shutil.which("ffmpeg") or "/root/.hermes/tools/ffmpeg-9.0.1-linux-x64/bin/ffmpeg"
TARGET_LUFS = -16.0
TOLERANCE_LUFS = 0.6
LIMITER = 0.65  # linear peak ceiling (-3.7 dBFS); level=false keeps the ceiling

os.makedirs(OUT_DIR, exist_ok=True)
data = json.load(open(PHRASES_FILE, 'r', encoding='utf-8'))

generated = 0
for group in data:
    intent = group.get('intent')
    for resp in group.get('responses', []):
        fname = resp.get('file')
        text = resp.get('text')
        out_path = os.path.join(OUT_DIR, fname)
        if not os.path.exists(out_path):
            print(f"Generating [{intent}] {fname} -> '{text}'")
            cmd = [BIN_TTS, "--voice", VOICE, "--text", text, "--write-media", out_path]
            subprocess.run(cmd, check=True)
            generated += 1
        else:
            print(f"Already exists: {fname}")

print(f"\nAll {generated} new prompt files generated.")


def integrated_lufs(path):
    out = subprocess.run(
        [FFMPEG, "-hide_banner", "-nostats", "-i", path, "-af", "ebur128", "-f", "null", "-"],
        capture_output=True, text=True).stderr
    lines = [l for l in out.splitlines() if re.match(r'^\s+I:\s', l)]
    if not lines:
        return None
    m = re.search(r'(-?\d+\.\d+)', lines[-1])
    return float(m.group(1)) if m else None


def normalise(path):
    """Bring one file to TARGET_LUFS; returns (before, after) or None if skipped."""
    before = integrated_lufs(path)
    if before is None or abs(before - TARGET_LUFS) <= TOLERANCE_LUFS:
        return None
    gain = 0.0
    after = before
    tmp = path + ".norm.mp3"
    for _ in range(4):
        af = (f"volume={gain:.2f}dB,"
              f"alimiter=limit={LIMITER}:attack=5:release=80:level=false")
        subprocess.run(
            [FFMPEG, "-hide_banner", "-loglevel", "error", "-y", "-i", path,
             "-af", af, "-c:a", "libmp3lame", "-b:a", "128k", tmp], check=True)
        after = integrated_lufs(tmp) or after
        if abs(after - TARGET_LUFS) <= 0.4:
            break
        gain += TARGET_LUFS - after
    os.replace(tmp, path)
    return before, after


# Normalise every prompt file, not just the ones generated in this run.
changed = 0
for p in sorted(Path(OUT_DIR).glob("*.mp3")):
    try:
        res = normalise(str(p))
    except subprocess.CalledProcessError as e:
        print(f"normalise failed for {p.name}: {e}")
        continue
    if res:
        changed += 1
        print(f"Normalised {p.name}: {res[0]:.1f} -> {res[1]:.1f} LUFS")
print(f"Normalised {changed} prompt files to {TARGET_LUFS} LUFS.")

# Push to device
print("Pushing prompts to robot flash: /data/local/tmp/prompts/ ...")
subprocess.run(["adb", "-s", "192.168.124.47:5555", "push", f"{OUT_DIR}/.", "/data/local/tmp/prompts/"], check=True)
print("Push complete!")
