#!/usr/bin/env python3
"""Synthetic phrases for current on-device recognition checks, not room audio."""
import asyncio, hashlib, json, subprocess
from pathlib import Path
import edge_tts
BASE=Path('/root/work/xiaobai-ai/releases/voice-weather-final/asr-fixtures')
PHRASES={'music_generic':'公子小哥，播放音乐','music_tigers':'公子小哥，播放两只老虎',
         'resume':'继续播放','next':'下一首','previous':'上一首','weather_seven':'未来七天天气怎么样',
         'weather_tomorrow':'明天天气怎么样'}
async def main():
    BASE.mkdir(parents=True,exist_ok=True); rows=[]
    for name,text in PHRASES.items():
        mp3=BASE/(name+'.mp3'); wav=BASE/(name+'.wav')
        if not mp3.exists(): await asyncio.wait_for(edge_tts.Communicate(text,'zh-CN-YunxiNeural').save(str(mp3)),40)
        subprocess.run(['ffmpeg','-v','error','-y','-i',str(mp3),'-ar','16000','-ac','1','-acodec','pcm_s16le',str(wav)],check=True,timeout=15)
        rows.append({'name':name,'text':text,'wav':str(wav),'sha256':hashlib.sha256(wav.read_bytes()).hexdigest(),'source':'synthetic Edge TTS, not microphone'})
        (BASE/'manifest.json').write_text(json.dumps(rows,ensure_ascii=False,indent=2)+'\n')
        print(name,flush=True)
asyncio.run(main())
