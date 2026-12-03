import json
import os
import re
import subprocess
import time
import urllib.parse
import urllib.request
from pathlib import Path

WMO_CODES = {
    0: "晴天", 1: "大部晴朗", 2: "局部多云", 3: "阴天多云",
    45: "有大雾", 48: "有大雾",
    51: "局部小毛毛雨", 53: "小毛毛雨", 55: "小细雨",
    61: "小雨", 63: "中雨", 65: "大雨",
    71: "小雪", 73: "中雪", 75: "大雪",
    80: "小阵雨", 81: "阵雨", 82: "强阵雨",
    95: "雷阵雨", 96: "雷阵雨夹冰雹", 99: "强雷阵雨"
}

MAJOR_CITIES = [
    "北京", "上海", "广州", "深圳", "杭州", "成都", "武汉", "南京", "重庆", "西安",
    "苏州", "天津", "长沙", "郑州", "东莞", "佛山", "青岛", "厦门", "三亚", "海口",
    "昆明", "大连", "沈阳", "哈尔滨", "济南", "合肥", "福州", "南宁", "南昌", "长春",
    "石家庄", "太原", "呼和浩特", "银川", "西宁", "兰州", "乌鲁木齐", "拉萨", "贵阳",
    "香港", "澳门", "台北"
]

class WeatherService:
    CACHE_FILE = Path("/root/work/xiaobai-ai/location_cache.json")
    WEATHER_CACHE_FILE = Path("/root/work/xiaobai-ai/weather_cache.json")

    def __init__(self, adb=None, device_serial="192.168.124.47:5555", weather_cache_file=None):
        self.adb = adb
        self.device_serial = device_serial
        if weather_cache_file:
            self.WEATHER_CACHE_FILE = Path(weather_cache_file)

    def _load_weather_cache(self):
        if not self.WEATHER_CACHE_FILE.exists():
            return {}
        try:
            data = json.loads(self.WEATHER_CACHE_FILE.read_text(encoding='utf-8'))
            return data if isinstance(data, dict) else {}
        except (OSError, ValueError, TypeError):
            return {}

    def _save_weather_cache(self, cache_data):
        try:
            tmp = self.WEATHER_CACHE_FILE.with_suffix('.new')
            tmp.write_text(json.dumps(cache_data, ensure_ascii=False, indent=2), encoding='utf-8')
            tmp.chmod(0o600)
            tmp.replace(self.WEATHER_CACHE_FILE)
        except OSError:
            pass

    def get_location(self, force=False):
        """Only verified device-egress coordinates count as a location."""
        if not force and self.CACHE_FILE.exists():
            try:
                data = json.loads(self.CACHE_FILE.read_text(encoding='utf-8'))
                if (data.get('source') == 'robot_ip' and data.get('city')
                        and -90 <= float(data['lat']) <= 90
                        and -180 <= float(data['lon']) <= 180
                        and 0 <= time.time() - data.get('updated_at', 0) < 14 * 86400):
                    return data
            except (OSError, ValueError, KeyError, TypeError):
                pass
        if not self.adb or not self.device_serial:
            return None
        try:
            code, raw, _ = self.adb.shell(self.device_serial,
                '/system/xbin/busybox wget -T 4 -qO- http://ip-api.com/json/?lang=zh-CN', timeout=6)
            if code:
                return None
            res = json.loads(raw)
            lat, lon = float(res['lat']), float(res['lon'])
            if res.get('status') != 'success' or not res.get('city') or not (-90 <= lat <= 90 and -180 <= lon <= 180):
                return None
            loc = {'city': res['city'], 'region': res.get('regionName', ''),
                   'lat': lat, 'lon': lon, 'source': 'robot_ip', 'updated_at': int(time.time())}
        except (OSError, ValueError, KeyError, TypeError, AttributeError, subprocess.TimeoutExpired):
            return None
        try:
            tmp = self.CACHE_FILE.with_suffix('.new')
            tmp.write_text(json.dumps(loc, ensure_ascii=False, indent=2), encoding='utf-8')
            tmp.chmod(0o600)
            tmp.replace(self.CACHE_FILE)
        except OSError:
            pass
        return loc

    def geocode(self, city_name):
        """若用户指定了特定城市，解析该城市的经纬度"""
        try:
            q = urllib.parse.quote(city_name)
            url = f"https://geocoding-api.open-meteo.com/v1/search?name={q}&count=1&language=zh&format=json"
            req = urllib.request.Request(url, headers={'User-Agent': 'XiaobaiBrain/2.0'})
            with urllib.request.urlopen(req, timeout=4) as resp:
                data = json.loads(resp.read().decode())
                results = data.get("results")
                if results:
                    return results[0].get("latitude"), results[0].get("longitude"), city_name
        except Exception:
            pass
        return None, None, city_name

    def query(self, cmd_text="", force_refresh=False):
        """综合查询天气并生成亲切、贴心的语音文案与表情状态，支持本地每日缓存"""
        # 1. 检查是否指明了特定城市
        target_city = None
        for c in MAJOR_CITIES:
            if c in cmd_text:
                target_city = c
                break

        if target_city:
            lat, lon, city_name = self.geocode(target_city)
            is_auto = False
        else:
            loc = self.get_location()
            if not loc:
                return '暂时无法定位机器人所在城市，请告诉我具体城市再查天气。', 101
            lat, lon, city_name = loc.get('lat'), loc.get('lon'), loc.get('city')
            is_auto = True

        if not city_name:
            return '暂时无法获取天气信息。', 101

        # 检查本地每日天气缓存
        today = time.strftime('%Y-%m-%d', time.localtime())
        cache = self._load_weather_cache()
        cached = cache.get(city_name)
        if not force_refresh and cached and cached.get('date') == today and cached.get('speech'):
            speech = cached['speech']
            if is_auto and not speech.startswith('报告主人，已为你自动定位到'):
                speech = f"报告主人，已为你自动定位到{city_name}。据本地今日天气数据，" + speech[len(city_name):].lstrip('，,')
            elif not is_auto and speech.startswith('报告主人，已为你自动定位到'):
                prefix_len = len(f"报告主人，已为你自动定位到{city_name}。")
                speech = f"{city_name}今天" + speech[prefix_len:].lstrip('今天')
            return speech, cached.get('face', 104)

        def _use_stale_or_fail(fallback_speech, fallback_face):
            if '无法查询' not in fallback_speech and '无法' not in fallback_speech:
                cache[city_name] = {
                    'date': today,
                    'updated_at': int(time.time()),
                    'is_auto': is_auto,
                    'speech': fallback_speech,
                    'face': fallback_face
                }
                self._save_weather_cache(cache)
                return fallback_speech, fallback_face
            if cached and cached.get('speech'):
                return f"当前网络较弱，据本地{cached.get('date', '今日')}缓存：{cached['speech']}", cached.get('face', 104)
            return fallback_speech, fallback_face

        if lat is None or lon is None:
            fb_speech, fb_face = self._fallback_wttr(city_name)
            return _use_stale_or_fail(fb_speech, fb_face)

        # 2. 从专业级高精度气象源 Open-Meteo 拉取实时与当日预报
        data = None
        try:
            url = f"https://api.open-meteo.com/v1/forecast?latitude={lat}&longitude={lon}&current=temperature_2m,relative_humidity_2m,apparent_temperature,precipitation,weather_code,wind_speed_10m&daily=weather_code,temperature_2m_max,temperature_2m_min&timezone=Asia%2FShanghai"
            req = urllib.request.Request(url, headers={'User-Agent': 'XiaobaiBrain/2.0'})
            with urllib.request.urlopen(req, timeout=4) as resp:
                data = json.loads(resp.read().decode())
        except Exception:
            pass

        if not isinstance(data, dict) or 'current' not in data:
            fb_speech, fb_face = self._fallback_wttr(city_name)
            return _use_stale_or_fail(fb_speech, fb_face)

        curr = data.get('current', {})
        daily = data.get('daily', {})

        try:
            code = int(curr['weather_code'])
            w_desc = WMO_CODES.get(code, '天气状况未知')
            temp = round(float(curr['temperature_2m']))
            feel = round(float(curr['apparent_temperature']))
            humidity = round(float(curr['relative_humidity_2m']))
            max_t = round(float(daily['temperature_2m_max'][0]))
            min_t = round(float(daily['temperature_2m_min'][0]))
            if not 0 <= humidity <= 100:
                raise ValueError('invalid humidity')
        except (KeyError, ValueError, TypeError, IndexError, OverflowError):
            fb_speech, fb_face = self._fallback_wttr(city_name)
            return _use_stale_or_fail(fb_speech, fb_face)

        # 3. 智能温感与出行贴士
        tips = []
        face = 104
        if "雨" in w_desc:
            tips.append("今天有雨，出门记得带好雨伞哦！")
            face = 122  # 下雨表情
        elif "雪" in w_desc:
            tips.append("外面在下雪，路面湿滑，外出一定要注意脚下安全防滑！")
            face = 122
        elif temp < 10 or feel < 10:
            tips.append("气温较低，出门记得多穿厚外套防寒保暖哦！")
            face = 119
        elif max_t - min_t >= 8:
            tips.append("早晚温差较大，适时增减衣物别着凉了！")
        else:
            tips.append("天气舒适，心情也要美美的哦！")

        tip_str = "".join(tips)
        prefix = f"报告主人，已为你自动定位到{city_name}。据本地今日气象数据，" if is_auto else f"据本地今日气象数据，{city_name}"
        speech = f"{prefix}今天{w_desc}，当前气温{temp}度，体感{feel}度，今天最高{max_t}度，最低{min_t}度，相对湿度百分之{humidity}。{tip_str}"

        # 存入本地每日天气缓存
        cache[city_name] = {
            'date': today,
            'updated_at': int(time.time()),
            'is_auto': is_auto,
            'speech': speech,
            'face': face
        }
        self._save_weather_cache(cache)
        return speech, face

    def _fallback_wttr(self, city_name):
        try:
            url = 'https://wttr.in/' + urllib.parse.quote(city_name, safe='') + '?format=j1&lang=zh'
            req = urllib.request.Request(url, headers={'User-Agent': 'XiaobaiBrain/2.0'})
            with urllib.request.urlopen(req, timeout=4) as resp:
                current = json.loads(resp.read())['current_condition'][0]
            temp = round(float(current['temp_C']))
            feel = round(float(current['FeelsLikeC']))
            humidity = round(float(current['humidity']))
            description = (current.get('lang_zh') or current.get('weatherDesc'))[0]['value']
            if not description or not 0 <= humidity <= 100:
                raise ValueError('incomplete weather')
            face = 122 if any(w in description for w in ('雨', '雪')) else (119 if feel < 10 else 104)
            return f'{city_name}当前{description}，气温{temp}度，体感{feel}度，相对湿度百分之{humidity}。', face
        except Exception:
            return f'暂时无法查询{city_name}的实时天气，请稍后再试。', 101
