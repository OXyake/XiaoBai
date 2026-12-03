#!/usr/bin/env python3
import json
import os
import subprocess
from pathlib import Path

PHRASES_FILE = "/root/work/xiaobai-ai/local_phrases.json"
OUT_DIR = "/root/work/xiaobai-ai/data/prompts"
BIN_TTS = "/opt/xiaobai-venv/bin/edge-tts"
VOICE = "zh-CN-YunxiaNeural"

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

# Push to device
print("Pushing prompts to robot flash: /data/local/tmp/prompts/ ...")
subprocess.run(["adb", "-s", "192.168.124.47:5555", "push", f"{OUT_DIR}/.", "/data/local/tmp/prompts/"], check=True)
print("Push complete!")
