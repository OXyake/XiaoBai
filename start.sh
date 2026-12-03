#!/usr/bin/env bash
cd "$(dirname "$0")"
echo "正在启动小白 AI 机器人大脑..."
python3 -m pip install -q edge-tts 2>/dev/null || true
python3 brain.py
