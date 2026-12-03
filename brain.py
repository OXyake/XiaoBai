#!/usr/bin/env python3
"""小白 AI 机器人 · 本地大脑服务（Python 3.10+，仅标准库）

双通道自动化支持：
  1. WiFi / DLNA 通道（无需 USB 线，实时流媒体播放音乐、故事、AI 拟人语音，调节音量）
  2. ADB 通道（插线时支持直接控制底层应用与服务）
"""
from __future__ import annotations

import argparse
import ipaddress
import os
import json
import re
import secrets
import shlex
import shutil
import socket
import subprocess
import threading
import time
import uuid
import base64
import hashlib
import hmac
from datetime import datetime, timezone
from zoneinfo import ZoneInfo
from time import mktime
from urllib.parse import parse_qs, quote, unquote, urlencode, urlsplit
from wsgiref.handlers import format_date_time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.error import HTTPError, URLError
from weather import WeatherService
from urllib.request import Request, urlopen, build_opener, HTTPRedirectHandler

ROOT = Path(__file__).resolve().parent
WEB_DIR = ROOT / 'web'
DATA_DIR = ROOT / 'data'
TTS_DIR = DATA_DIR / 'tts'
CONFIG_PATH = ROOT / 'config.json'
WAKE_PATTERN = re.compile(
    r'(?:公子小哥|公子小白|恭喜小白|恭喜小哥|兔子小哥|公子小歌|公子小阁|攻子小哥|小公子|小哥小哥)'
    r'|(?<!\w)(?:小哥|公子|小白|小歌|小高)(?=$|[\s.,，。！？?!呀啊呢]|我想|我要|请|帮我|天气|现在|今天|向左|向右|音量|声音|放|讲|停止|暂停|你好|你是|睡)')
BATTERY_WORDS = ('还有多少电', '电量', '多少电', '需要充电吗', '充满了吗', '电池', '剩多少电', '没电')
TIME_WORDS = ('几点', '时间', '几分', '报时', '几点钟')
DATE_WORDS = ('今天几号', '今天几日', '今天是几号', '星期几', '周几', '礼拜几', '什么日子', '哪一天', '今天星期', '哪一年', '年份')
WEATHER_WORDS = ('天气', '冷不冷', '热不热', '下雨', '多少度', '气温', '温度', '带伞', '晴天还是雨天', '穿什么', '冷吗', '热吗', '几度', '下不下雨')
VOICE_LIMIT = 262144
_INIT_LOCK = threading.Lock()


def public_stream_url(url):
    try:
        parts = urlsplit(url)
        if parts.scheme not in ('http', 'https') or not parts.hostname or parts.username or parts.password or parts.port not in (None, 80, 443):
            return False
        addresses = socket.getaddrinfo(parts.hostname, parts.port or 443, type=socket.SOCK_STREAM)
        return bool(addresses) and all(ipaddress.ip_address(item[4][0]).is_global for item in addresses)
    except (OSError, ValueError):
        return False


class PublicRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if not public_stream_url(newurl):
            raise ValueError('unsafe redirect')
        return super().redirect_request(req, fp, code, msg, headers, newurl)

PLAYER_PKG = 'com.xiaobai.player'
PLAYER_SVC = PLAYER_PKG + '/.PlayerService'
UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120 Safari/537.36'

DEFAULT_CONFIG = {
    'device': {
        'serial': '20080411',
        'adb': 'adb',
        'wifi_ip': '192.168.124.47',
        'dlna_port': 49153,
        'http_port': 8080
    },
    'server': {'host': '0.0.0.0', 'port': 8765, 'token': '', 'public_host': '192.168.124.200'},
    'llm': {
        'base_url': 'https://api.deepseek.com/v1',
        'api_key': '',
        'model': 'deepseek-chat',
        'system': '你是公子小白智能机器人，一个陪伴小朋友的小助手。回答要简短口语化，最多两三句话，活泼有趣，适合直接朗读出来。',
        'max_reply_chars': 200,
        'mock': True,
    },
    'tts': {'engine': 'edge', 'voice': 'zh-CN-XiaoxiaoNeural',
            'edge_tts_bin': '/opt/xiaobai-venv/bin/edge-tts'},
    'media': {'music_provider': 'netease', 'story_provider': 'ximalaya'},
}


def deep_merge(base, extra):
    out = dict(base)
    for key, value in (extra or {}).items():
        if isinstance(value, dict) and isinstance(out.get(key), dict):
            out[key] = deep_merge(out[key], value)
        else:
            out[key] = value
    return out


def load_config():
    config = dict(DEFAULT_CONFIG)
    if CONFIG_PATH.is_file():
        try:
            config = deep_merge(config, json.loads(CONFIG_PATH.read_text(encoding='utf-8')))
        except (OSError, ValueError) as exc:
            raise SystemExit('config.json 读取失败：' + str(exc))
    if not config['server'].get('token'):
        config['server']['token'] = secrets.token_hex(12)
        save_config(config)
    return config


def save_config(config):
    temporary = CONFIG_PATH.with_name(CONFIG_PATH.name + '.' + uuid.uuid4().hex + '.new')
    try:
        fd = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(fd, 'w', encoding='utf-8') as output:
            output.write(json.dumps(config, ensure_ascii=False, indent=2))
            output.flush()
            os.fsync(output.fileno())
        os.replace(temporary, CONFIG_PATH)
    finally:
        temporary.unlink(missing_ok=True)


def save_audio_diagnostic(pcm):
    import wave
    directory = DATA_DIR / 'diagnostics'
    directory.mkdir(parents=True, exist_ok=True, mode=0o700)
    temporary = directory / (uuid.uuid4().hex + '.wav')
    try:
        fd = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(fd, 'wb') as output:
            with wave.open(output, 'wb') as audio:
                audio.setnchannels(1)
                audio.setsampwidth(2)
                audio.setframerate(16000)
                audio.writeframes(pcm)
        os.replace(temporary, directory / 'live_audio.wav')
    finally:
        temporary.unlink(missing_ok=True)


def lan_ip():
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
            sock.connect(('223.5.5.5', 80))
            return sock.getsockname()[0]
    except OSError:
        pass
    return '192.168.124.200'


class Http:
    @staticmethod
    def get(url, headers=None, timeout=10):
        req = Request(url, headers={'User-Agent': UA, **(headers or {})})
        with urlopen(req, timeout=timeout) as resp:
            return resp.status, resp.read()

    @staticmethod
    def post_json(url, payload, headers=None, timeout=60):
        body = json.dumps(payload).encode('utf-8')
        req = Request(url, data=body, method='POST',
                      headers={'User-Agent': UA, 'Content-Type': 'application/json', **(headers or {})})
        with urlopen(req, timeout=timeout) as resp:
            return resp.status, resp.read()

    @staticmethod
    def json(url, headers=None, timeout=10):
        status, raw = Http.get(url, headers, timeout)
        return status, json.loads(raw)


class DLNAController:
    """通过 UPnP/DLNA (AirPin / WaxRainPlayer) 控制机器人播放与音量"""
    def __init__(self, ip='192.168.124.47', port=49153):
        self.ip = ip
        self.port = port

    def transport_url(self):
        return f'http://{self.ip}:{self.port}/upnp/control/rendertransport1'

    def control_url(self):
        return f'http://{self.ip}:{self.port}/upnp/control/rendercontrol1'

    def soap(self, service, action, body):
        url = self.transport_url() if service == 'AVTransport' else self.control_url()
        envelope = f"""<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
  <s:Body>
    <u:{action} xmlns:u="urn:schemas-upnp-org:service:{service}:1">
      {body}
    </u:{action}>
  </s:Body>
</s:Envelope>"""
        headers = {
            'Content-Type': 'text/xml; charset="utf-8"',
            'SOAPAction': f'"urn:schemas-upnp-org:service:{service}:1#{action}"'
        }
        req = Request(url, data=envelope.encode('utf-8'), headers=headers)
        with urlopen(req, timeout=5) as resp:
            return resp.status, resp.read().decode('utf-8')

    def is_available(self):
        try:
            status, res = self.soap('AVTransport', 'GetTransportInfo', '<InstanceID>0</InstanceID>')
            return status == 200
        except Exception:
            return False

    def play(self, url, title='在线音频'):
        safe_title = quote(title[:40])
        meta = f"""&lt;DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/"&gt;&lt;item id="1" parentID="0" restricted="1"&gt;&lt;dc:title&gt;{safe_title}&lt;/dc:title&gt;&lt;upnp:class&gt;object.item.audioItem.musicTrack&lt;/upnp:class&gt;&lt;res protocolInfo="http-get:*:audio/mpeg:*"&gt;{url}&lt;/res&gt;&lt;/item&gt;&lt;/DIDL-Lite&gt;"""
        self.soap('AVTransport', 'SetAVTransportURI', f'<InstanceID>0</InstanceID><CurrentURI>{url}</CurrentURI><CurrentURIMetaData>{meta}</CurrentURIMetaData>')
        self.soap('AVTransport', 'Play', '<InstanceID>0</InstanceID><Speed>1</Speed>')
        return True

    def stop(self):
        try:
            self.soap('AVTransport', 'Stop', '<InstanceID>0</InstanceID>')
        except Exception:
            pass
        return True

    def pause(self):
        try:
            self.soap('AVTransport', 'Pause', '<InstanceID>0</InstanceID>')
        except Exception:
            pass
        return True

    def get_volume(self):
        try:
            _, resp = self.soap('RenderingControl', 'GetVolume', '<InstanceID>0</InstanceID><Channel>Master</Channel>')
            match = re.search(r'<CurrentVolume>(\d+)</CurrentVolume>', resp)
            if match:
                return int(match.group(1))
        except Exception:
            pass
        return 40

    def set_volume(self, vol):
        vol = max(0, min(100, vol))
        self.soap('RenderingControl', 'SetVolume', f'<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>{vol}</DesiredVolume>')
        return vol


class ADB:
    def __init__(self, executable='adb'):
        self.exe = executable or 'adb'

    def run(self, args, timeout=20):
        if not shutil.which(self.exe) and not Path(self.exe).exists():
            return 1, '', 'adb missing'
        proc = subprocess.run([self.exe, *args], capture_output=True, timeout=timeout)
        return proc.returncode, proc.stdout.decode('utf-8', 'replace'), proc.stderr.decode('utf-8', 'replace')

    def shell(self, serial, command, timeout=20):
        return self.run(['-s', serial, 'shell', command], timeout)

    def devices(self):
        code, out, err = self.run(['devices'])
        found = []
        for line in out.splitlines():
            parts = line.split()
            if len(parts) >= 2 and parts[1] in ('device', 'offline', 'unauthorized'):
                found.append({'serial': parts[0], 'state': parts[1]})
        return found, (code, out, err)


class XfyunASR:
    def __init__(self, appid, api_key, api_secret):
        self.appid = appid
        self.api_key = api_key
        self.api_secret = api_secret

    def create_url(self):
        host = "iat-api.xfyun.cn"
        path = "/v2/iat"
        now = datetime.now(timezone.utc)
        date = format_date_time(now.timestamp())
        signature_origin = f"host: {host}\ndate: {date}\nGET {path} HTTP/1.1"
        signature_sha = hmac.new(self.api_secret.encode('utf-8'), signature_origin.encode('utf-8'), digestmod=hashlib.sha256).digest()
        signature = base64.b64encode(signature_sha).decode('utf-8')
        authorization_origin = f'api_key="{self.api_key}", algorithm="hmac-sha256", headers="host date request-line", signature="{signature}"'
        authorization = base64.b64encode(authorization_origin.encode('utf-8')).decode('utf-8')
        v = {"authorization": authorization, "date": date, "host": host}
        return f"wss://{host}{path}?" + urlencode(v)

    def transcribe(self, pcm_bytes):
        if not pcm_bytes or len(pcm_bytes) < 1000:
            return ""
        url = self.create_url()
        result_texts = []
        is_done = threading.Event()

        def on_message(ws, message):
            try:
                data = json.loads(message)
                if data.get("code") != 0:
                    ws.close()
                    is_done.set()
                    return
                ws_result = data.get("data", {}).get("result", {})
                for ws_item in ws_result.get("ws", []):
                    for cw_item in ws_item.get("cw", []):
                        result_texts.append(cw_item.get("w", ""))
                if data.get("data", {}).get("status") == 2:
                    ws.close()
                    is_done.set()
            except Exception:
                is_done.set()

        def on_error(ws, error):
            is_done.set()

        def on_close(ws, *args):
            is_done.set()

        def on_open(ws):
            def send_chunks():
                frame_size = 3200
                offset = 0
                while offset < len(pcm_bytes):
                    chunk = pcm_bytes[offset:offset+frame_size]
                    offset += frame_size
                    is_last = (offset >= len(pcm_bytes))
                    status = 2 if is_last else (0 if offset == frame_size else 1)
                    d = {
                        "common": {"app_id": self.appid},
                        "business": {
                            "language": "zh_cn",
                            "domain": "iat",
                            "accent": "mandarin",
                            "vad_eos": 1000,
                        },
                        "data": {
                            "status": status,
                            "format": "audio/L16;rate=16000",
                            "encoding": "raw",
                            "audio": base64.b64encode(chunk).decode('utf-8')
                        }
                    }
                    if status != 0:
                        del d["common"]
                    try:
                        ws.send(json.dumps(d))
                    except Exception:
                        break
                    time.sleep(0.008)
            threading.Thread(target=send_chunks, daemon=True).start()

        import ssl
        import websocket
        ws = websocket.WebSocketApp(url, on_message=on_message, on_error=on_error, on_close=on_close, on_open=on_open)
        ws_thread = threading.Thread(target=lambda: ws.run_forever(sslopt={"cert_reqs": ssl.CERT_NONE}), daemon=True)
        ws_thread.start()
        is_done.wait(timeout=5)
        try:
            ws.close()
        except Exception:
            pass
        return "".join(result_texts).strip()


class XfyunTTS:
    def __init__(self, appid, api_key, api_secret):
        self.appid = appid
        self.api_key = api_key
        self.api_secret = api_secret

    def create_url(self):
        host = "tts-api.xfyun.cn"
        path = "/v2/tts"
        now = datetime.now(timezone.utc)
        date = format_date_time(now.timestamp())
        signature_origin = f"host: {host}\ndate: {date}\nGET {path} HTTP/1.1"
        signature_sha = hmac.new(self.api_secret.encode('utf-8'), signature_origin.encode('utf-8'), digestmod=hashlib.sha256).digest()
        signature = base64.b64encode(signature_sha).decode('utf-8')
        authorization_origin = f'api_key="{self.api_key}", algorithm="hmac-sha256", headers="host date request-line", signature="{signature}"'
        authorization = base64.b64encode(authorization_origin.encode('utf-8')).decode('utf-8')
        v = {"authorization": authorization, "date": date, "host": host}
        return f"wss://{host}{path}?" + urlencode(v)

    def synthesize(self, text, output_path, voice="xiaocao", speed=50, pitch=50, volume=50):
        import ssl
        import websocket
        url = self.create_url()
        audio_data = bytearray()
        complete = threading.Event()
        is_done = threading.Event()

        def on_message(ws, message):
            try:
                data = json.loads(message)
                if data.get("code") != 0:
                    ws.close()
                    is_done.set()
                    return
                audio = data.get("data", {}).get("audio")
                if audio:
                    audio_data.extend(base64.b64decode(audio))
                if data.get("data", {}).get("status") == 2:
                    complete.set()
                    ws.close()
                    is_done.set()
            except Exception:
                is_done.set()

        def on_error(ws, err):
            is_done.set()

        def on_close(ws, *args):
            is_done.set()

        def on_open(ws):
            d = {
                "common": {"app_id": self.appid},
                "business": {
                    "aue": "lame",
                    "sfl": 1,
                    "auf": "audio/L16;rate=16000",
                    "vcn": voice,
                    "speed": speed,
                    "volume": volume,
                    "pitch": pitch,
                    "bgs": 0,
                    "tte": "utf8"
                },
                "data": {
                    "status": 2,
                    "text": base64.b64encode(text[:600].encode('utf-8')).decode('utf-8')
                }
            }
            try:
                ws.send(json.dumps(d))
            except Exception:
                is_done.set()

        ws = websocket.WebSocketApp(url, on_message=on_message, on_error=on_error, on_close=on_close, on_open=on_open)
        threading.Thread(target=lambda: ws.run_forever(sslopt={"cert_reqs": ssl.CERT_NONE}), daemon=True).start()
        is_done.wait(timeout=4)
        try:
            ws.close()
        except Exception:
            pass

        if complete.is_set() and len(audio_data) > 0:
            with open(output_path, "wb") as f:
                f.write(audio_data)
            return True
        return False


class AsrEngine:
    def __init__(self, model_dir, xfyun_cfg=None):
        self.recognizer = None
        self.xfyun = None
        if xfyun_cfg and xfyun_cfg.get("appid"):
            try:
                self.xfyun = XfyunASR(
                    appid=xfyun_cfg["appid"],
                    api_key=xfyun_cfg["api_key"],
                    api_secret=xfyun_cfg["api_secret"]
                )
                print("[ASR] iFlytek 科大讯飞流式听写已就绪 (Primary)!")
            except Exception as e:
                print(f"[ASR] Failed to init iFlytek: {e}")

        try:
            import sherpa_onnx
            m_path = str(model_dir / 'model.int8.onnx')
            t_path = str(model_dir / 'tokens.txt')
            if Path(m_path).is_file():
                self.recognizer = sherpa_onnx.OfflineRecognizer.from_sense_voice(
                    model=m_path,
                    tokens=t_path,
                    num_threads=2,
                    use_itn=True,
                    language='zh'
                )
                print("[ASR] SenseVoice 本地 ASR 已就绪 (Fallback)!")
        except Exception as e:
            print(f"[ASR] Failed to load SenseVoice: {e}")

    def transcribe(self, pcm_bytes, sample_rate=16000):
        if not pcm_bytes:
            return ""

        # 1. 优先使用本地端侧模型 SenseVoice 进行毫秒级识别（~100-140ms）
        local_text = ""
        if self.recognizer:
            try:
                t0 = time.time()
                import numpy as np
                samples = np.frombuffer(pcm_bytes, dtype=np.int16).astype(np.float32) / 32768.0
                stream = self.recognizer.create_stream()
                stream.accept_waveform(sample_rate, samples)
                self.recognizer.decode_stream(stream)
                local_text = stream.result.text.strip()
                local_text = re.sub(r'<\|.*?\|>', '', local_text).strip()
                dt = time.time() - t0
                if local_text:
                    print(f"[ASR/SenseVoice] 本地毫秒识别 ({dt*1000:.0f}ms): '{local_text}'")
                    # 极速快线：唤醒词、停止/控制、天气等高频本地意图直接秒回，无需等待云端往返！
                    clean = re.sub(r'[\s.,，。！？?！\^~]+', '', local_text)
                    if WAKE_PATTERN.search(local_text) or any(w in clean for w in ['停止', '暂停', '别唱', '别吵', '闭嘴', '小哥', '公子', '小白', '下一首', '天气', '几点', '电量']):
                        return local_text
            except Exception as e:
                print(f"[ASR] Local SenseVoice error: {e}")

        # 2. 长问答/泛对话走科大讯飞云端高精度识别
        if self.xfyun:
            try:
                t0 = time.time()
                text = self.xfyun.transcribe(pcm_bytes)
                if text:
                    print(f"[ASR/Xfyun] 讯飞识别耗时 {time.time()-t0:.2f}s: '{text}'")
                    return text
            except Exception as e:
                print(f"[ASR/Xfyun] Error: {e}, fallback to local SenseVoice")

        # 3. 讯飞异常或空结果时回退本地识别
        return local_text


class Brain:
    def __init__(self, config):
        self.config = config
        self.adb = ADB(config['device'].get('adb', 'adb'))
        dev_cfg = config['device']
        self.dlna = DLNAController(ip=dev_cfg.get('wifi_ip', '192.168.124.47'),
                                   port=dev_cfg.get('dlna_port', 49153))
        self.device_serial = dev_cfg.get('serial') or f"{dev_cfg.get('wifi_ip', '192.168.124.47')}:5555"
        self.search_cache = {}
        self.cache_lock = threading.Lock()
        TTS_DIR.mkdir(parents=True, exist_ok=True)
        model_dir = Path("/root/work/models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17")
        xf_cfg = config.get('xfyun')
        self.asr = AsrEngine(model_dir, xfyun_cfg=xf_cfg)
        self.xfyun_tts = XfyunTTS(xf_cfg['appid'], xf_cfg['api_key'], xf_cfg['api_secret']) if (xf_cfg and xf_cfg.get('appid')) else None
        self.is_awake = False
        self.wake_expire_time = 0
        self.playlist_cache = []
        self.playlist_index = 0
        self._state_lock = threading.RLock()
        self._voice_lock = threading.Lock()
        self._processing_count = 0
        self.weather_svc = WeatherService(adb=self.adb, device_serial=self.device_serial)
        self.local_phrases = []
        try:
            p_file = Path("/root/work/xiaobai-ai/local_phrases.json")
            if p_file.exists():
                self.local_phrases = json.loads(p_file.read_text(encoding='utf-8'))
                print(f"[Brain] Loaded {len(self.local_phrases)} local phrase intent groups successfully!")
        except Exception as e:
            print(f"[Brain] Error loading local phrases: {e}")
        self.watchdog_thread = threading.Thread(target=self._sleep_watchdog, daemon=True)
        self.watchdog_thread.start()
        # 服务启动 3 秒后自动同步屏幕进入休眠闭眼
        threading.Timer(3.0, lambda: self.send_face(102)).start()

    def match_local_phrase(self, cmd):
        import random
        matches = [(len(p), -i, group) for i, group in enumerate(self.local_phrases)
                   for p in group.get('patterns', []) if p and p in cmd and group.get('responses')]
        if matches:
            group = max(matches, key=lambda m: (m[0], m[1]))[2]
            return group.get('intent'), random.choice(group['responses'])
        return None, None

    def _sleep_watchdog(self):
        while True:
            time.sleep(1)
            self._ensure_locks()
            with self._state_lock:
                if self._expire_session():
                    self.send_face(102)


    def _ensure_locks(self):
        with _INIT_LOCK:
            if not hasattr(self, '_state_lock'):
                self._state_lock = threading.RLock()
            if not hasattr(self, '_voice_lock'):
                self._voice_lock = threading.Lock()
            if not hasattr(self, '_processing_count'):
                self._processing_count = 0

    def _expire_session(self):
        self._ensure_locks()
        with self._state_lock:
            if self._processing_count or not self.is_awake or time.time() <= self.wake_expire_time:
                return False
            self.is_awake = False
            self.wake_expire_time = 0
            return True

    def process_audio(self, pcm_bytes, edge_only=False):
        self._ensure_locks()
        if not self._voice_lock.acquire(blocking=False):
            return {'ok': False, 'message': 'busy'}
        with self._state_lock:
            self._processing_count += 1
        try:
            try:
                save_audio_diagnostic(pcm_bytes)
            except OSError:
                pass
            text = self.asr.transcribe(pcm_bytes)
            if edge_only:
                if text:
                    return {'ok': True, 'recognized_text': text}
                return {'ok': False, 'noise': True}
            return self.process_voice(text) if text else {'ok': False, 'message': '未检测到清晰语音'}
        finally:
            with self._state_lock:
                self._processing_count -= 1
            self._voice_lock.release()

    def send_face(self, status):
        """控制屏幕原生表情（原厂标准）"""
        serial = self.serial()
        if serial:
            if status == 102:
                # 进入休眠前必须先发 144 (CLEAR_STATUS) 释放占用，否则充电或前置状态会拦截 102
                self.adb.shell(serial, 'am broadcast -a com.gowild.action.face_gif --ei status 144; am broadcast -a com.gowild.action.face_gif --ei status 102')
            else:
                self.adb.shell(serial, f'am broadcast -a com.gowild.action.face_gif --ei status {status}')

    def turn_head(self, angle):
        """Temporary isolation; no discovery or actuation before acceptance."""
        raise RuntimeError('头部运动暂时关闭，等待现场校准和保护验收')

    def serial(self):
        devices, _ = self.adb.devices()
        wanted = self.config['device'].get('serial') or ''
        if any(d['serial'] == wanted and d['state'] == 'device' for d in devices):
            return wanted
        if wanted:
            return None
        wifi_serial = self.config['device'].get('wifi_ip', '') + ':5555'
        return wifi_serial if any(d['serial'] == wifi_serial and d['state'] == 'device' for d in devices) else None

    def device_status(self):
        serial = self.serial()
        dlna_ok = self.dlna.is_available()
        vol = self.dlna.get_volume() if dlna_ok else None

        channel = "WiFi / DLNA 无线直连" if dlna_ok else ("USB ADB" if serial else "未连接")
        return {
            'connected': bool(serial or dlna_ok),
            'channel': channel,
            'serial': serial or self.dlna.ip,
            'dlna_active': dlna_ok,
            'volume': vol,
            'player': {'state': 'ready' if (dlna_ok or serial) else 'offline'}
        }

    def play_url(self, url, title='音频'):
        serial = self.serial()
        if url.startswith('tts://'):
            text = url[6:]
            if serial:
                self.adb.shell(serial, f"am startservice -n {PLAYER_SVC} -a com.xiaobai.player.SPEAK --es text {shlex.quote(text)}")
                return True
        # 优先使用原生 PlayerService（毫秒响应，零超时等待）
        serial = self.serial()
        if serial:
            args = ['am', 'startservice', '-n', PLAYER_SVC, '-a', PLAYER_PKG + '.PLAY',
                    '--es', 'url', url, '--es', 'title', title[:80]]
            cmd = ' '.join(shlex.quote(str(a)) for a in args)
            self.adb.shell(serial, cmd)
            return True
        if self.dlna.is_available():
            self.dlna.play(url, title)
            return True
        raise RuntimeError('设备未连接（未检测到无线 ADB 或 DLNA）')

    def control(self, action):
        if isinstance(action, str) and action.startswith('turn_'):
            raise RuntimeError('头部运动暂时关闭，等待现场校准和保护验收')
        serial = self.serial()
        if action == 'stop':
            if serial:
                self.adb.shell(serial, 'am startservice -n ' + PLAYER_SVC + ' -a ' + PLAYER_PKG + '.STOP')
            return True
        if action == 'pause':
            if serial:
                self.adb.shell(serial, 'am startservice -n ' + PLAYER_SVC + ' -a ' + PLAYER_PKG + '.PAUSE')
            return True
        if action in ('vol_up', 'vol_down'):
            if serial:
                svc_act = PLAYER_PKG + ('.VOL_UP' if action == 'vol_up' else '.VOL_DOWN')
                self.adb.shell(serial, f'am startservice -n {PLAYER_SVC} -a {svc_act}')
                try:
                    _, out, _ = self.adb.shell(serial, "tinymix 'Master Playback Volume'")
                    m = re.search(r'Master Playback Volume:\s*(\d+)', out)
                    cur = int(m.group(1)) if m else 50
                    delta = 7 if action == 'vol_up' else -7
                    target = max(15, min(63, cur + delta))
                    self.adb.shell(serial, f"tinymix 'Master Playback Volume' {target}")
                    print(f"[Brain] Hardware Master Volume adjusted: {cur} -> {target}")
                except Exception as e:
                    print(f"[Brain] Volume adjust error: {e}")
            return True
        raise RuntimeError('不支持的控制指令')

    def tts_bin(self):
        candidate = self.config['tts'].get('edge_tts_bin') or 'edge-tts'
        if Path(candidate).exists() or shutil.which(candidate):
            return candidate
        return None

    def synthesize(self, text):
        cfg = self.config.get('tts', {})
        engine = cfg.get('engine', 'edge')
        if engine == 'offline':
            return 'tts://' + text
        if engine not in ('edge', 'xfyun'):
            raise RuntimeError('不支持的语音合成引擎')
        text = text[:600]
        voice = cfg.get('voice') or ('xiaocao' if engine == 'xfyun' else 'zh-CN-XiaoxiaoNeural')
        params = {'engine': engine, 'voice': voice, 'text': text,
                  **{k: cfg.get(k, default) for k, default in
                     [('rate', '+0%'), ('pitch', '+0Hz' if engine == 'edge' else 50),
                      ('volume', '+0%' if engine == 'edge' else 50), ('speed', 50)]}}
        name = hashlib.sha256(json.dumps(params, sort_keys=True, ensure_ascii=False).encode()).hexdigest() + '.mp3'
        target = TTS_DIR / name
        if target.is_file() and target.stat().st_size:
            return name
        temp = TTS_DIR / (name + '.' + uuid.uuid4().hex + '.part')
        try:
            if engine == 'xfyun':
                if not getattr(self, 'xfyun_tts', None):
                    raise RuntimeError('讯飞语音合成未配置')
                ok = self.xfyun_tts.synthesize(text, str(temp), voice=voice,
                    speed=cfg.get('speed', 50), pitch=cfg.get('pitch', 50), volume=cfg.get('volume', 50))
            else:
                binary = self.tts_bin()
                if not binary:
                    raise RuntimeError('未找到语音合成工具')
                args = [binary, '--voice', voice, '--text', text,
                        '--rate=' + str(params['rate']), '--pitch=' + str(params['pitch']),
                        '--volume=' + str(params['volume']), '--write-media', str(temp)]
                ok = subprocess.run(args, capture_output=True, timeout=12).returncode == 0
            if not ok or not temp.is_file() or not temp.stat().st_size:
                raise RuntimeError('语音合成失败')
            temp.chmod(0o600)
            temp.replace(target)
            return name
        except Exception:
            raise RuntimeError('语音合成失败，请稍后再试') from None
        finally:
            temp.unlink(missing_ok=True)

    def chat(self, text):
        llm = self.config['llm']
        if llm.get('mock'):
            return '（演示模式）我听到你说：' + text[:30] + '。在网页设置中填入 API Key 即可畅享完整智能对话！'
        if not llm.get('api_key'):
            raise RuntimeError('请先在设置中填入大模型 API Key（支持 DeepSeek / OpenAI 等）')
        base = llm['base_url'].rstrip('/')
        url = base + '/chat/completions'
        payload = {
            'model': llm['model'],
            'messages': [{'role': 'system', 'content': llm['system']},
                         {'role': 'user', 'content': text}],
            'temperature': 0.7,
            'max_tokens': 100,
        }
        status, raw = Http.post_json(url, payload,
                                     {'Authorization': 'Bearer ' + llm['api_key']}, timeout=30)
        data = json.loads(raw)
        reply = data['choices'][0]['message']['content'].strip()
        reply = re.sub(r'\s+', ' ', reply)
        return reply[:int(llm.get('max_reply_chars', 200))]

    def netease(self, query, limit=8):
        from urllib.parse import urlencode
        url = 'https://music.163.com/api/search/get?' + urlencode({'s': query, 'type': 1, 'limit': limit})
        _, data = Http.json(url, {'Referer': 'https://music.163.com/'})
        items = []
        for song in (data.get('result') or {}).get('songs') or []:
            artists = '/'.join(a.get('name', '') for a in song.get('artists') or [])
            items.append({
                'title': song.get('name', ''),
                'artist': artists,
                'duration': int((song.get('duration') or 0) / 1000),
                'url': f'http://music.163.com/song/media/outer/url?id={song["id"]}.mp3',
            })
        return items

    def ximalaya(self, query, limit=8):
        from urllib.parse import urlencode
        url = 'https://www.ximalaya.com/revision/search?' + urlencode({'kw': query, 'page': 1, 'rows': limit, 'core': 'track'})
        _, data = Http.json(url, {'Referer': 'https://www.ximalaya.com/'})
        docs = (((data.get('data') or {}).get('result') or {}).get('response') or {}).get('docs') or []
        items = []
        for doc in docs:
            url64 = doc.get('play_path_64') or doc.get('play_path_32')
            if not url64 or doc.get('is_paid'):
                continue
            items.append({
                'title': doc.get('title', ''),
                'artist': doc.get('nickname', ''),
                'duration': int(doc.get('duration') or 0),
                'url': url64,
            })
        return items

    def search(self, kind, query):
        if kind == 'story':
            try:
                res = self.ximalaya(query)
                if res:
                    return res
            except Exception:
                pass
        return self.netease(query)

    def media_url(self, name):
        if str(name).startswith('tts://'):
            return str(name)
        host = self.config['server'].get('public_host') or lan_ip()
        port = self.config['server']['port']
        return f'http://{host}:{port}/media/{name}'

    def stream_url(self, raw_url):
        if not raw_url:
            return ""
        if raw_url.startswith('file://') or '192.168.124.200' in raw_url:
            return raw_url
        host = self.config['server'].get('public_host') or lan_ip()
        port = self.config['server']['port']
        return f"http://{host}:{port}/stream?url={quote(raw_url, safe='')}"

    def process_text(self, text, is_voice=False):
        """Web requests share the voice router but explicitly open a session."""
        result = self.process_voice(text, force_session=not is_voice)
        if not result.get('ok'):
            return '', ''
        reply = result.get('reply', '')
        audio = result.get('audio', '')
        if not is_voice:
            if result.get('action'):
                self.control(result['action'])

            if 'face' in result:
                self.send_face(result['face'])
            if not audio and reply:
                audio = self.media_url(self.synthesize(reply))
            if audio:
                self.play_url(audio, result.get('title') or reply[:80])
        return reply, audio

    def next_wake_turn(self):
        self.wake_turn_count = getattr(self, 'wake_turn_count', 0) + 1
        return None  # No wake gesture during temporary motion isolation.

    def process_voice(self, text, force_session=False):
        self._ensure_locks()
        with self._state_lock:
            self._processing_count += 1
            result = None
            try:
                result = self._process_voice(text, force_session)
                return result
            finally:
                self._processing_count -= 1
                if self.is_awake and result and result.get('ok'):
                    self.wake_expire_time = time.time() + 20

    def _process_voice(self, text, force_session=False):
        text = text.strip()
        if not text:
            return {'ok': False}

        clean_check = re.sub(r'[\s.,，。！？?！\^~]+', '', text)
        if len(clean_check) < 2:
            return {'ok': False, 'message': 'noise'}

        # 唤醒词检测（支持同音字与语音高频误识别如“兔子小哥”）
        has_wake = bool(WAKE_PATTERN.search(text))

        now = time.time()
        was_awake = self.is_awake and (now < self.wake_expire_time)
        is_stop_cmd = any(w in text for w in ["停止", "别放", "别唱", "别吵", "闭嘴", "关掉", "暂停", "不听", "安静", "嘘", "打住", "太吵", "别说了", "闭上嘴", "停一下"])

        # 高明确度意图豁免唤醒词（即使在休眠时，直接说“天气预报”、“今天天气怎么样”、“现在几点”、“还有多少电”，也直接秒唤醒并执行！）
        is_direct_intent = any(w in text for w in BATTERY_WORDS + TIME_WORDS + DATE_WORDS + WEATHER_WORDS)

        # 休眠过滤：只有在没醒、没唤醒词、不是紧急停止指令、且也不是高明确意图时，才静默忽略
        is_next_direct = bool(self.playlist_cache) and any(w in text for w in ['下一首', '换一首', '切歌', '换个歌', '换首歌', '下一曲'])
        if not force_session and not was_awake and not has_wake and not is_stop_cmd and not is_direct_intent and not is_next_direct:
            print(f"[Brain] Robot is sleeping, ignored non-wake input: '{text}'")
            return {'ok': False, 'sleeping': True}

        self.is_awake = True
        self.wake_expire_time = now + 20.0

        # 检测是否为纯唤醒词（即使口癖或重复：例如“公公子小公子小哥”、“当时公子小哥”、“小哥小哥”、“兔子小哥”）
        cmd = WAKE_PATTERN.sub('', text).strip('，,。！!？?\t\n ')
        pure_wake_test = re.sub(r'(?:当时|喂|哎|诶|恩|嗯|不|[公小哥白子\s.,，。！？?!呀呢啊吧哈啦哦嘛呐])+', '', cmd)
        if has_wake and not pure_wake_test:
            print(f"[Brain] Instant Wake for '{text}'! Replying '在呢！' without head motion.")
            return {
                'ok': True,
                'text': text,
                'reply': '在呢！',
                'audio': 'file:///data/local/tmp/prompts/zaine.mp3',
                'face': 104,
                'wake': True
            }

        # 提取口语化真实指令：剥除任意位置出现的唤醒词（句首、句中或句末：例如“音量增加，公子小哥”、“公子小哥大点声”）
        cmd = re.sub(r'^(?:当时|喂|哎|啊|诶|哦|恩|嗯|我说|那个什么|那个|就是|请问|麻烦你|麻烦|请|赶紧|快点)[，,\s]*', '', cmd).strip()
        if not cmd:
            cmd = text

        # 0. 休眠只控制声音与表情，临时隔离期间不发送回中。
        if any(w in cmd for w in ["睡觉", "退下", "跪安", "休息", "休眠", "晚安", "再见", "拜拜", "不聊了", "睡吧"]):
            self.is_awake = False
            self.wake_expire_time = 0
            reply = "好嘞，小哥先去休息啦，随时喊我唤醒哦！"
            return {'ok': True, 'text': text, 'reply': reply, 'audio': 'file:///data/local/tmp/prompts/sleep_1.mp3', 'face': 102}

        # 1. 播放控制与音量（口语化支持：“太吵了赶紧闭嘴”、“声音太小听不清”、“停一下”）—— 本地零延迟秒出
        if any(w in cmd for w in ["停止", "别放", "别唱", "别吵", "闭嘴", "关掉", "暂停", "不听", "安静", "嘘", "打住", "太吵", "别说了", "闭上嘴", "停一下"]):
            action = 'pause' if any(w in cmd for w in ['暂停', '停一下']) else 'stop'
            if action == 'stop':
                self.playlist_cache = []
                self.playlist_index = 0
            reply = '已暂停播放。' if action == 'pause' else '好嘞，已停止播放！'
            return {'ok': True, 'action': action, 'text': text, 'reply': reply, 'face': 104,
                    **({'audio': 'file:///data/local/tmp/prompts/stop.mp3'} if action == 'stop' else {})}

        # 2. 智能音量控制（彻底覆盖所有口语说法：“音量增加”、“加大音量”、“大点声”、“声音小一点”、“放轻点”）—— 机载底层双通道调节 + 硬件新音量原厂报备
        has_vol_keyword = any(k in cmd for k in ["音量", "声音", "动静", "响度", "声", "音"])
        is_vol_up = (has_vol_keyword and any(u in cmd for u in ["大", "高", "加", "增", "涨", "升", "放开", "听不清", "太小"])) or any(w in cmd for w in ["大点声", "大声点", "再大点", "大一点", "声音大"])
        is_vol_down = (has_vol_keyword and any(d in cmd for d in ["小", "低", "减", "降", "轻", "太吵", "太大", "太响", "轻点"])) or any(w in cmd for w in ["小点声", "小声点", "再小点", "小一点", "声音小", "太吵了"])

        if any(w in cmd for w in ['太大', '太响']):
            is_vol_up, is_vol_down = False, has_vol_keyword
        elif '太小' in cmd or '听不清' in cmd:
            is_vol_up, is_vol_down = has_vol_keyword, False
        if is_vol_up or is_vol_down:
            action = 'vol_up' if is_vol_up else 'vol_down'
            reply = '音量调大啦！' if is_vol_up else '音量调小啦！'
            return {'ok': True, 'action': action, 'text': text, 'reply': reply, 'face': 104,
                    'audio': 'file:///data/local/tmp/prompts/' + ('vol_up.mp3' if is_vol_up else 'vol_down.mp3')}

        # Motion requests are locally refused, never acknowledged as executed.
        if any(w in cmd for w in ('向左看', '左转', '往左看', '看左边', '转向左边', '看看左边',
                                  '向右看', '右转', '往右看', '看右边', '转向右边', '看看右边',
                                  '回正', '向前看', '看着我', '转过来', '正前方', '看前面', '看前边', '看中间',
                                  '回中', '转头')):
            reply = '头部运动暂时关闭，等现场校准和保护检查完成后再开启。'
            return {'ok': True, 'text': text, 'reply': reply, 'audio': 'tts://' + reply,
                    'face': 104, 'motion_blocked': True}

        # 3. 本地高频短语只绑定音频与表情，忽略旧规则中的运动字段。
        intent, local_resp = self.match_local_phrase(cmd)
        if intent and local_resp:
            print(f"[Brain] Local phrase matched: [{intent}] -> '{local_resp['text']}'")

            face = local_resp.get('face', 104)
            if intent == 'sleep':
                self.is_awake = False
                self.wake_expire_time = 0

            return {
                'ok': True,
                'text': text,
                'reply': local_resp['text'],
                'audio': 'file:///data/local/tmp/prompts/' + local_resp['file'],
                'face': face
            }

        # 3. 音乐/故事切歌 (下一首 / 换一首 / 切歌)
        is_next_song = any(w in cmd for w in ["下一首", "换一首", "切歌", "换个歌", "换首歌", "不好听", "换一首吧", "下一曲", "换个"])
        if is_next_song:
            if self.playlist_cache:
                self.playlist_index = (self.playlist_index + 1) % len(self.playlist_cache)
                next_track = self.playlist_cache[self.playlist_index]
                audio_url = self.stream_url(next_track['url'])
                self.is_awake = False
                return {
                    'ok': True,
                    'text': text,
                    'reply': f"为你切换到：{next_track['title']}",
                    'audio': audio_url,
                    'title': next_track['title'],
                    'face': 104
                }
            else:
                reply = "当前还没有播放列表呢，告诉我你想听什么歌吧！"
                name = self.synthesize(reply)
                return {'ok': True, 'text': text, 'reply': reply, 'audio': self.media_url(name), 'face': 101}

        # 4. 真实物理电量与充电状态直查 (100% 本地硬件读取)
        is_battery_query = any(w in cmd for w in BATTERY_WORDS)
        if is_battery_query:
            level = None
            charging = False
            try:
                rc, res, _ = self.adb.shell(self.device_serial, 'dumpsys battery', timeout=4)
                if rc:
                    raise ValueError('battery unavailable')
                for line in res.splitlines():
                    key, _, value = line.strip().partition(':')
                    value = value.strip()
                    if key == 'level':
                        level = int(value)
                    if key == 'status' and value in ('2', '5'):
                        charging = True
                    if key in ('AC powered', 'USB powered', 'Wireless powered') and value == 'true':
                        charging = True
                if level is None or not 0 <= level <= 100:
                    raise ValueError('battery unavailable')
            except Exception:
                speech = '暂时无法读取机器人电量，请检查设备连接。'
                return {'ok': True, 'text': text, 'reply': speech, 'audio': self.media_url(self.synthesize(speech)), 'face': 101}

            status_desc = "正在连接充电器充电中" if charging else "正在使用机身电池供电"
            if level > 80:
                advice = "电量非常充足，放心用吧！"
                face = 130
            elif level > 25:
                advice = "电量健康，状态棒棒的！"
                face = 104
            else:
                advice = "电量较低，建议及时连接充电器哦！"
                face = 133
            speech = f"报告主人，小哥当前剩余电量百分之{level}，{status_desc}，{advice}"
            name = self.synthesize(speech)
            return {'ok': True, 'text': text, 'reply': speech, 'audio': self.media_url(name), 'face': face}

        # 5. 实时时间与日期报备 (100% 本地毫秒直出)
        is_time_query = any(w in cmd for w in TIME_WORDS)
        is_date_query = any(w in cmd for w in DATE_WORDS)
        if is_time_query or is_date_query:
            now = datetime.now(ZoneInfo('Asia/Shanghai'))
            weekdays = ["一", "二", "三", "四", "五", "六", "日"]
            minute_str = f"{now.minute}分" if now.minute > 0 else "整"
            period = "早上" if now.hour < 12 else ("下午" if now.hour < 18 else "晚上")
            hour_12 = now.hour % 12 or 12
            time_str = f"现在是北京时间{period}{hour_12}点{minute_str}"
            date_str = f"今天是{now.year}年{now.month}月{now.day}日，星期{weekdays[now.weekday()]}"
            if is_time_query and is_date_query:
                speech = f"{time_str}，{date_str}哦！"
            elif is_time_query:
                speech = f"{time_str}啦！"
            else:
                speech = f"{date_str}哦！"
            name = self.synthesize(speech)
            return {'ok': True, 'text': text, 'reply': speech, 'audio': self.media_url(name), 'face': 104}

        # 6. 天气预报 (自动定位上海 + 本地缓存 + 智能多维温感生活贴士)
        is_weather = any(w in cmd for w in WEATHER_WORDS)
        if is_weather:
            speech, face = self.weather_svc.query(cmd)
            name = self.synthesize(speech)
            return {'ok': True, 'text': text, 'reply': speech, 'audio': self.media_url(name), 'face': face}

        # 7. 故事播报 (经典 5 大童话 0 秒本地闪存秒播，其余走网络检索并缓存歌单)
        is_story = any(w in cmd for w in ["故事", "童话", "寓言", "白雪公主", "睡前故事", "成语故事", "神话", "小猪佩奇", "讲一段", "讲个"]) and not any(w in cmd for w in ["笑话"])
        if is_story:
            OFFLINE_STORIES = {
                "三只小猪": ("story_sanzhixiaozhu.mp3", "三只小猪"),
                "龟兔赛跑": ("story_guitusaipao.mp3", "龟兔赛跑"),
                "小红帽": ("story_xiaohongmao.mp3", "小红帽"),
                "乌鸦喝水": ("story_wuyasheshui.mp3", "乌鸦喝水"),
                "小马过河": ("story_xiaomaguoghe.mp3", "小马过河")
            }
            for st_key, (st_file, st_name) in OFFLINE_STORIES.items():
                if st_key in cmd:
                    self.is_awake = False
                    self.playlist_cache = [{'title': st_name, 'url': f'file:///data/local/tmp/stories/{st_file}'}]
                    self.playlist_index = 0
                    return {
                        'ok': True,
                        'text': text,
                        'reply': f"为你播放经典故事：{st_name}",
                        'audio': f"file:///data/local/tmp/stories/{st_file}",
                        'title': f"童话故事 - {st_name}",
                        'face': 104
                    }

            clean = re.sub(r'^(我想听|我要听|我想|我要|给我讲|给我放|给我来|请给我|帮我讲|讲一个|讲个|讲讲|放个|放一首|播放|听听|听个|讲|听|放|播|来个|来一段)+', '', cmd).strip()
            clean = re.sub(r'[，,。！!\s?？呀呢啊吧哈啦哦嘛呐呗喽捏哩耶哒滴好不好听听]+$', '', clean).strip()
            clean = re.sub(r'(的故事|童话|睡前故事|成语故事|故事)+$', '', clean).strip()
            clean = re.sub(r'[，,。！!\s?？呀呢啊吧哈啦哦嘛呐呗喽捏哩耶哒滴好不好听听]+$', '', clean).strip()
            if not clean or clean in ["一个", "首", "个", "段"]:
                import random
                clean = random.choice(["白雪公主", "小红帽", "丑小鸭", "三只小猪", "灰姑娘", "睡美人", "龟兔赛跑"])
            story_query = f"{clean} 故事"
            print(f"[Brain] Story search query: '{story_query}'")
            stories = []
            for source in (self.netease, self.ximalaya):
                try:
                    stories = source(story_query, limit=5)
                except Exception:
                    continue
                if stories:
                    break
            if stories:
                self.playlist_cache = stories
                self.playlist_index = 0
                st = stories[0]
                audio_url = self.stream_url(st['url'])
                self.is_awake = False  # 播放故事时退出多轮会话，避免故事声或杂音误触发自说自话！
                return {'ok': True, 'text': text, 'reply': f"为你播放故事：{st['title']}", 'audio': audio_url, 'title': st['title'], 'face': 104}
            else:
                reply = f'暂时无法找到{clean}的可播放故事，请换个故事或稍后再试。'
                name = self.synthesize(reply)
                return {'ok': True, 'text': text, 'reply': reply, 'audio': self.media_url(name), 'face': 104}

        # 8. 播放音乐与儿歌 (口语化支持：“来首周杰伦的晴天听听呗”、“放点儿歌听听看”、“随便放首好听的歌”)
        common_songs = ["两只老虎", "小星星", "拔萝卜", "数鸭子", "捉泥鳅", "黑猫警长", "葫芦娃", "孤勇者", "青花瓷", "七里香", "稻香", "平凡之路", "晴天"]
        is_erge = any(w in cmd for w in ["儿歌", "童谣", "宝宝", "小孩", "动画片"])
        is_music = any(w in cmd for w in ["放", "播", "听", "唱", "来首", "点歌", "点一首", "音乐", "歌曲", "儿歌", "歌", "曲"]) or any(cs in cmd for cs in common_songs)
        if is_music:
            clean = re.sub(r'^(我想听|我要听|给我放|给我唱|给我播|给我来|请给我|帮我放|帮我播|放一首|放首|听一首|听首|来一首|来首|点一首|点首|播放一首|播放|听听|唱首歌|唱歌|放歌|点歌|放点音乐|放点|一首|放|听|播|来|点|唱|首|整首|搞首|随便放|随便播|随便来)+', '', cmd).strip()
            clean = re.sub(r'(的歌|的音乐|歌曲|音乐|儿歌|[，,。！!\s?？呀呢啊吧哈啦哦嘛呐呗喽捏哩耶哒滴听听看听听好不好]+)$', '', clean).strip()
            clean = re.sub(r'^(随便|好听的|好听|热歌|流行)+', '', clean).strip()
            if clean in ["歌", "音乐", "点歌", "放歌", "歌曲", "儿歌", "随便", "好听", "好听的"]:
                clean = ""

            if clean:
                song_name = clean
            elif is_erge:
                song_name = "经典儿歌"
            else:
                song_name = "热门流行歌曲"

            print(f"[Brain] Music search query: '{song_name}' (from '{cmd}')")
            songs = self.netease(song_name, limit=5)
            if songs:
                self.playlist_cache = songs
                self.playlist_index = 0
                s = songs[0]
                audio_url = self.stream_url(s['url'])
                print(f"[Brain] Music found: '{s['title']}' -> {audio_url}")
                self.is_awake = False  # 播放音乐时退出多轮会话，避免音乐声或杂音误唤醒对话！
                return {'ok': True, 'text': text, 'reply': f"为你播放{s['title']}", 'audio': audio_url, 'title': s['title'], 'face': 104}
            else:
                reply = f"抱歉，没有搜到{song_name}，换一首试试吧！"
                name = self.synthesize(reply)
                return {'ok': True, 'text': text, 'reply': reply, 'audio': self.media_url(name), 'face': 121}

        # 7. 日常问题与其他智能简单对话 (口语去语气助词 + 极速 LLM 0.9s 思考 + 讯飞 0.18s 合成)
        clean_chat = re.sub(r'[，,。！!\s?？呀呢啊吧哈啦哦嘛呐呗喽捏哩耶哒滴]+$', '', cmd).strip()
        chat_input = clean_chat or cmd
        try:
            print(f"[Brain] Calling Fast LLM for: '{chat_input}'")
            reply = self.chat(chat_input)
        except Exception as e:
            print(f"[Brain] LLM error: {e}")
            reply = "小哥在呢！你可以让我放歌、讲故事、查天气或者陪你聊天哦！"

        name = self.synthesize(reply)
        return {'ok': True, 'text': text, 'reply': reply, 'audio': self.media_url(name), 'face': 1003}

    def chat_and_play(self, text):
        reply = self.chat(text)
        name = self.synthesize(reply)
        url = self.media_url(name)
        self.play_url(url, reply[:30])
        return reply, url


class Handler(BaseHTTPRequestHandler):
    server_version = 'XiaobaiBrain/2.1'

    def setup(self):
        super().setup()
        self.connection.settimeout(8)

    def log_message(self, fmt, *args):
        pass

    def send_bytes(self, status, body, content_type, extra=None):
        self.send_response(status)
        self.send_header('Content-Type', content_type)
        self.send_header('Content-Length', str(len(body)))
        self.send_header('Cache-Control', 'no-store')
        for key, value in (extra or {}).items():
            self.send_header(key, value)
        self.end_headers()
        if self.command != 'HEAD':
            try:
                self.wfile.write(body)
            except (OSError, TimeoutError):
                pass

    def send_json(self, status, data):
        self.send_bytes(status, json.dumps(data, ensure_ascii=False).encode(), 'application/json; charset=utf-8')

    def fail(self, message, status=400):
        self.send_json(status, {'ok': False, 'message': message})

    def authorized(self, robot=False):
        if robot:
            peer = self.client_address[0]
            try:
                if ipaddress.ip_address(peer).is_loopback:
                    return True
            except ValueError:
                pass
            if peer == self.server.config.get('device', {}).get('wifi_ip'):
                return True
            self.fail('Forbidden', 403)
            return False
        expected = self.server.config.get('server', {}).get('token', '')
        supplied = self.headers.get('X-Token', '')
        if expected and hmac.compare_digest(str(expected).encode(), supplied.encode()):
            return True
        self.fail('Unauthorized', 401)
        return False

    def read_body(self, maximum=65536):
        if self.headers.get('Transfer-Encoding'):
            raise ValueError('unsupported transfer encoding')
        length = int(self.headers.get('Content-Length', '0'))
        if length < 0:
            raise ValueError('invalid length')
        if length > maximum:
            raise OverflowError('request too large')
        body = self.rfile.read(length)
        if len(body) != length:
            raise ValueError('incomplete body')
        return body

    def read_json(self):
        data = json.loads(self.read_body())
        if not isinstance(data, dict):
            raise ValueError('JSON object required')
        return data

    def do_GET(self):
        path = urlsplit(self.path).path
        if path == '/api/health':
            b = self.server.brain
            return self.send_json(200, {'ok': True, 'service': 'xiaobai-brain', 'awake': bool(b.is_awake),
                                        'processing': getattr(b, '_processing_count', 0)})
        if path == '/stream':
            if not self.authorized(robot=True):
                return
            target_url = (parse_qs(urlsplit(self.path).query).get('url') or [''])[0]
            if not public_stream_url(target_url):
                return self.fail('Invalid public stream URL', 400)
            try:
                headers = {'User-Agent': UA, 'Referer': 'https://music.163.com/'}
                if self.headers.get('Range'):
                    if not re.fullmatch(r'bytes=\d*-\d*', self.headers['Range']):
                        return self.fail('Invalid Range', 400)
                    headers['Range'] = self.headers['Range']
                request = Request(target_url, headers=headers, method=self.command)
                with build_opener(PublicRedirect()).open(request, timeout=8) as upstream:
                    self.send_response(upstream.status)
                    self.send_header('Content-Type', upstream.headers.get('Content-Type', 'audio/mpeg'))
                    for key in ('Content-Length', 'Content-Range', 'Accept-Ranges'):
                        if upstream.headers.get(key):
                            self.send_header(key, upstream.headers[key])
                    self.end_headers()
                    if self.command != 'HEAD':
                        while True:
                            chunk = upstream.read(65536)
                            if not chunk:
                                break
                            self.wfile.write(chunk)
                return
            except (BrokenPipeError, ConnectionResetError):
                return
            except Exception:
                return self.fail('Stream unavailable', 502)
        if path.startswith('/media/'):
            if not self.authorized(robot=True):
                return
            name = unquote(path[len('/media/'):])
            target = TTS_DIR / name
            if (not re.fullmatch(r'[A-Za-z0-9_-]+\.mp3', name)
                    or target.resolve().parent != TTS_DIR.resolve() or not target.is_file()):
                return self.fail('Audio not found', 404)
            return self.send_bytes(200, target.read_bytes(), 'audio/mpeg')
        if path.startswith('/api/'):
            if not self.authorized():
                return
            b = self.server.brain
            if path == '/api/status':
                llm = self.server.config.get('llm', {})
                tts = self.server.config.get('tts', {})
                public_llm = {key: llm.get(key) for key in ('mock', 'model', 'base_url')}
                public_llm['configured'] = bool(llm.get('api_key'))
                public_tts = {key: tts.get(key) for key in ('engine', 'voice', 'rate', 'pitch', 'volume')}
                public_tts['ready'] = tts.get('engine') == 'offline' or bool(b.tts_bin()) if tts.get('engine') != 'xfyun' else bool(getattr(b, 'xfyun_tts', None))
                return self.send_json(200, {'ok': True, **b.device_status(), 'llm': public_llm, 'tts': public_tts})
            if path == '/api/search':
                qs = parse_qs(urlsplit(self.path).query)
                try:
                    items = b.search((qs.get('kind') or ['music'])[0], (qs.get('q') or [''])[0][:50])
                    return self.send_json(200, {'ok': True, 'items': items})
                except Exception:
                    return self.fail('Search unavailable', 502)
            return self.fail('Not found', 404)
        return self.serve_static(path)

    def do_HEAD(self):
        return self.do_GET()

    def do_POST(self):
        path = urlsplit(self.path).path
        b = self.server.brain
        if not self.authorized(robot=path in ('/api/voice_in', '/api/touch_wake')):
            return
        try:
            if path == '/api/voice_in':
                pcm = self.read_body(VOICE_LIMIT)
                rate = self.headers.get('X-Sample-Rate', '16000')
                content_type = self.headers.get('Content-Type', '')
                declared = re.search(r'rate=(\d+)', content_type)
                if not pcm or len(pcm) % 2 or rate != '16000' or (declared and declared.group(1) != '16000'):
                    return self.fail('Expected mono PCM16 at 16000 Hz', 400)
                return self.send_json(200, b.process_audio(pcm, edge_only=self.headers.get('X-Edge-Routing', '') == '1'))
            if path == '/api/touch_wake':
                b._ensure_locks()
                with b._state_lock:
                    b.is_awake = True
                    b.wake_expire_time = time.time() + 20
                return self.send_json(200, {'ok': True, 'state': 'awake'})
            data = self.read_json()
            if path == '/api/chat':
                reply, audio = b.process_text(str(data.get('text', ''))[:600])
                return self.send_json(200, {'ok': True, 'reply': reply, 'audio': audio})
            if path == '/api/play':
                b.play_url(data.get('url'), data.get('title', '音频'))
                return self.send_json(200, {'ok': True})
            if path == '/api/control':
                b.control(data.get('action'))
                return self.send_json(200, {'ok': True})
            if path == '/api/config':
                new_llm = data.get('llm')
                if isinstance(new_llm, dict):
                    allowed = {key: value for key, value in new_llm.items() if key in ('base_url', 'api_key', 'model', 'system', 'max_reply_chars', 'mock')}
                    self.server.config['llm'].update(allowed)
                    save_config(self.server.config)
                return self.send_json(200, {'ok': True})
        except OverflowError:
            return self.fail('Request too large', 413)
        except (ValueError, TypeError, KeyError):
            return self.fail('Invalid request', 400)
        except Exception:
            return self.fail('Request failed; please retry', 500)
        return self.fail('Not found', 404)

    def serve_static(self, path):
        files = {'/': 'index.html', '/index.html': 'index.html', '/app.js': 'app.js', '/style.css': 'style.css'}
        name = files.get(path)
        if not name:
            return self.fail('Not found', 404)
        mime = 'text/html' if name.endswith('.html') else ('application/javascript' if name.endswith('.js') else 'text/css')
        target = WEB_DIR / name
        return self.send_bytes(200, target.read_bytes(), mime + '; charset=utf-8')


def main():
    config = load_config()
    brain = Brain(config)
    server = ThreadingHTTPServer(('0.0.0.0', config['server']['port']), Handler)
    server.brain = brain
    server.config = config
    port = config['server']['port']
    print(f'小白 AI 机器人大脑运行中: http://192.168.124.200:{port}/')
    server.serve_forever()


if __name__ == '__main__':
    main()
