#!/usr/bin/env python3
"""Generate explicitly synthetic spoken acceptance inputs, no room recordings."""
from pathlib import Path
import asyncio
import edge_tts
import hashlib
import json
import shutil
import subprocess

ROOT=Path('/root/work/xiaobai-ai/releases/repair-20261109-202732/asr-fixtures')
SENTENCES={'wake':'公子小哥','music':'公子小哥，播放小星星','story':'公子小哥，讲个小红帽的故事',
           'stop':'停止播放','weather':'上海未来三天天气怎么样'}

async def main():
    ROOT.mkdir(parents=True,exist_ok=True)
    records=[]
    for name,text in SENTENCES.items():
        mp3=ROOT/(name+'.mp3'); wav=ROOT/(name+'.wav')
        if not mp3.exists():
            await asyncio.wait_for(edge_tts.Communicate(text,'zh-CN-YunxiNeural').save(str(mp3)),timeout=35)
        subprocess.run([shutil.which('ffmpeg'),'-v','error','-y','-i',str(mp3),'-ar','16000','-ac','1','-acodec','pcm_s16le',str(wav)],check=True,timeout=15)
        records.append({'name':name,'expected_text':text,'wav':str(wav),'bytes':wav.stat().st_size,
                        'sha256':hashlib.sha256(wav.read_bytes()).hexdigest(),'source':'synthetic Edge TTS; not human acoustic acceptance'})
        print(name+' ready',flush=True)
    (ROOT/'manifest.json').write_text(json.dumps(records,ensure_ascii=False,indent=2)+'\n')

asyncio.run(main())
