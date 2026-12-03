#!/usr/bin/env python3
"""Explicit opt-in: send supplied PCM16/16k/mono audio through production WSS.
Credentials are read by Java directly from config, never written to evidence.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
from datetime import datetime, timezone
from test_voice import compile_java, HERE


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--config', type=Path, required=True)
    parser.add_argument('--pcm', type=Path, required=True)
    parser.add_argument('--evidence', type=Path, required=True)
    parser.add_argument('--expected', help='Synthetic fixture text; compare ignoring punctuation/space')
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as temp:
        work = Path(temp)
        cp = compile_java(work)
        subprocess.run(['javac', '-encoding', 'UTF-8', '-cp', cp, '-d', temp, str(HERE/'LiveVoiceHarness.java')], check=True)
        command = ['java', '-cp', cp, 'com.xiaobai.voice.LiveVoiceHarness', str(args.config.absolute()), str(args.pcm.absolute())]
        if args.expected is not None:
            command.append(args.expected)
        start = datetime.now(timezone.utc).isoformat()
        try:
            p = subprocess.run(command, capture_output=True, text=True, timeout=80)
            result = {'started_utc': start, 'returncode': p.returncode, 'stdout': p.stdout, 'stderr': p.stderr}
        except subprocess.TimeoutExpired:
            result = {'started_utc': start, 'timeout': True, 'returncode': 124}
        result['pcm_sha256'] = hashlib.sha256(args.pcm.read_bytes()).hexdigest()
        result['transport'] = 'production nv-websocket WSS + VoiceTls; host Android Log/Base64 stubs'
        args.evidence.parent.mkdir(parents=True, exist_ok=True)
        args.evidence.write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n')
        print(json.dumps(result, ensure_ascii=False, indent=2))
        return result['returncode']

if __name__ == '__main__':
    raise SystemExit(main())
