#!/usr/bin/env python3
"""Real installed-app tests, one evidence file per scenario and bounded waits."""
from pathlib import Path
import argparse, datetime, hashlib, json, re, shlex, subprocess
SERIAL='192.168.124.47:5555'
COMPONENT='com.xiaobai.acceptance/com.xiaobai.core.DeviceAcceptance'
ROOT=Path(__file__).resolve().parents[2]

def main():
    ap=argparse.ArgumentParser(); ap.add_argument('--output',type=Path,required=True)
    ap.add_argument('--group',choices=['media','stories','utilities','weather','asr'],required=True)
    args=ap.parse_args(); args.output.mkdir(parents=True,exist_ok=False)
    now=datetime.datetime.now().astimezone().isoformat()
    cases=[]
    if args.group=='media': cases=[{'name':'media-controls','args':{},'assertions':19}]
    if args.group=='stories':
        for name in ('龟兔赛跑','三只小猪','小红帽','小马过河','乌鸦喝水'):
            cases.append({'name':name,'args':{'command':'公子小哥讲'+name,'expect':name,'expect2':'独立模块播放本地音乐／故事','wait_ms':'4500'},'assertions':2})
    if args.group=='utilities':
        # 2026-12-16 §七 #3: bare "现在几点" no longer passes the idle utility gate
        # (text() injection opens no wake window) — address the robot, as a user would.
        for name,command,expect in [('time','公子小哥，现在几点','本地时间'),('battery','还有多少电','电量'),('greeting','公子小哥你好','独立模块播放本地回复'),('identity','公子小哥你是谁','独立模块播放本地回复'),('joke','公子小哥讲个笑话','独立模块播放本地回复'),('sleep','公子小哥晚安','独立模块播放本地回复')]:
            cases.append({'name':name,'args':{'command':command,'expect':expect,'expect2':'独立模块播放本地回复','wait_ms':'9000'},'assertions':2})
    if args.group=='weather':
        for name,command in [('tomorrow','上海明天天气'),('day-after','上海后天天气'),('three','上海未来三天天气'),('seven','上海未来七天天气'),('week','上海未来一周天气'),('beijing','北京明天天气')]:
            cases.append({'name':name,'args':{'command':command,'expect':'天气结果 source=','expect2':'独立模块播放本地回复','wait_ms':'40000'},'assertions':2})
    if args.group=='asr':
        for name,folder,expect in [('wake','repair-20261109-202732','在呢！'),('music_generic','voice-weather-final','独立模块播放本地音乐／故事'),('music_tigers','voice-weather-final','两只老虎'),('story','repair-20261109-202732','小红帽'),('weather_tomorrow','voice-weather-final','天气结果 source='),('weather_seven','voice-weather-final','天气结果 source=')]:
            cases.append({'name':name,'wav':ROOT/'releases'/folder/'asr-fixtures'/(name+'.wav'),'args':{'command':'PCM-fixture','expect':expect,'wait_ms':'45000','weather_city':'上海'},'assertions':1})
    results=[]
    for case in cases:
        if 'wav' in case:
            wav=case['wav']; dest='/data/local/tmp/xb-acceptance-'+case['name']+'.wav'
            p=subprocess.run(['adb','-s',SERIAL,'push','-Z',str(wav),dest],capture_output=True,text=True,timeout=35)
            if p.returncode: raise RuntimeError(p.stdout+p.stderr)
            case['args']['pcm']=dest
        tokens=['am','instrument','-w']
        for k,v in case['args'].items(): tokens+=['-e',k,v]
        tokens+=[COMPONENT]
        command=' '.join(shlex.quote(t) for t in tokens)
        try:
            p=subprocess.run(['adb','-s',SERIAL,'shell',command],capture_output=True,text=True,timeout=190)
            text=p.stdout+p.stderr; rc=p.returncode
        except subprocess.TimeoutExpired as e:
            text=str(e);rc=124
        file=args.output/(case['name']+'.txt');file.write_text(text)
        m=re.search(r'INSTRUMENTATION_RESULT: assertions=(\d+)',text)
        passed=rc==0 and 'INSTRUMENTATION_RESULT: execution=finished' in text and m is not None and int(m.group(1))>=case['assertions'] and 'INSTRUMENTATION_RESULT: failure=' not in text
        # A fallback error clip can also emit STARTED. Never credit it as the
        # requested answer, and stop the batch on first failure to avoid noise.
        passed = passed and '本地声音暂未准备好' not in text and '天气失败 generation=' not in text
        results.append({'name':case['name'],'passed':passed,'exit_code':rc,'assertions':int(m.group(1)) if m else 0,'evidence':str(file),'sha256':hashlib.sha256(file.read_bytes()).hexdigest(),'scope':'synthetic file PCM through installed CoreService' if 'wav' in case else 'installed app text-to-action'})
        (args.output/'results.json').write_text(json.dumps({'started_at':now,'serial':SERIAL,'group':args.group,'expected_count':len(cases),'observed_count':len(results),'results':results,'all_passed':len(results)==len(cases) and all(r['passed'] for r in results)},ensure_ascii=False,indent=2)+'\n')
        print(case['name'], 'PASS' if passed else 'FAIL',flush=True)
        if not passed: break
    if len(results)!=len(cases) or not all(r['passed'] for r in results): raise SystemExit(1)
if __name__=='__main__': main()
