#!/usr/bin/env python3
"""Stage the first offline core's fixed content into a new asset directory."""
from pathlib import Path
import argparse
import hashlib
import json
import re
import shutil
import tempfile
import unicodedata

ROOT = Path(__file__).resolve().parent
PROMPTS = ('greet_1.mp3', 'greet_2.mp3', 'greet_3.mp3', 'identity_1.mp3',
           'praise_1.mp3', 'praise_2.mp3', 'joke_1.mp3', 'joke_2.mp3',
           'joke_3.mp3', 'sleep_1.mp3', 'zaine.mp3', 'touch_double.mp3', 'voice_unavailable.mp3')
STORIES = ('story_guitusaipao.mp3', 'story_sanzhixiaozhu.mp3',
           'story_xiaohongmao.mp3', 'story_xiaomaguoghe.mp3', 'story_wuyasheshui.mp3')
MODELS = ('tokens.txt', 'encoder_jit_trace-pnnx.ncnn.param', 'encoder_jit_trace-pnnx.ncnn.bin',
          'decoder_jit_trace-pnnx.ncnn.param', 'decoder_jit_trace-pnnx.ncnn.bin',
          'joiner_jit_trace-pnnx.ncnn.param', 'joiner_jit_trace-pnnx.ncnn.bin')
MUSIC = ({'title': '小星星', 'file': 'music/twinkle.mp3', 'display_title': '小星星（纯音乐）',
          'sha256': '8a799842a4e1e9186766d23b7c41d72e1b10fcc6f5c247016620aa0d0f8e2a36'},
         {'title': '两只老虎', 'file': 'music/two_tigers.mp3', 'display_title': '两只老虎（纯音乐）',
          'sha256': 'dccc52717aba6d1ad01dcbcf3ca4c5bccf1e73e9b556aabe36e77007aeb5a28d'})


def cached_weather():
    cache = json.loads((ROOT.parent / 'weather_cache.json').read_text(encoding='utf-8'))
    row = cache['上海']
    speech = row['speech']
    fields = (r'今天([^，。]{1,32})，当前气温', r'当前气温(-?\d+(?:\.\d+)?)度',
              r'体感(-?\d+(?:\.\d+)?)度', r'最高(-?\d+(?:\.\d+)?)度',
              r'最低(-?\d+(?:\.\d+)?)度', r'相对湿度百分之(\d+)')
    matches = [re.search(pattern, speech) for pattern in fields]
    if not all(matches):
        raise ValueError('Cached weather facts require a parseable dated source')
    condition, temp, feels, high, low, humidity = [m.group(1) for m in matches]
    summary = f'{condition}，气温{temp}度，体感{feels}度，最高{high}度，最低{low}度，相对湿度百分之{humidity}'
    if any(word in summary for word in ('今天', '今日', '实时', '自动定位', '现在', '当前')):
        raise ValueError('Cached weather facts contain relative or live claims')
    return {'city': '上海', 'date': row['date'], 'summary': summary}


def encode_qa(source):
    """Compile curated JSON to bounded UTF-8 data, never executable rules."""
    if source.is_symlink() or not source.is_file() or source.stat().st_size > 1048576:
        raise ValueError('Invalid QA source')
    rows = json.loads(source.read_text(encoding='utf-8'))
    if not isinstance(rows, list) or not 1 <= len(rows) <= 512:
        raise ValueError('QA row limit')
    owners, lines = set(), []

    def field(value, maximum):
        if (not isinstance(value, str) or not value or value != value.strip()
                or len(value.encode('utf-16-le')) // 2 > maximum
                or any(unicodedata.category(c) in ('Cc', 'Cf', 'Cs', 'Zl', 'Zp') for c in value)):
            raise ValueError('Invalid QA field')
        return value

    def identity(value):
        value = unicodedata.normalize('NFKC', value).lower()
        return ''.join(c for c in value if not c.isspace()
                       and not unicodedata.category(c).startswith('P'))

    for row in rows:
        if not isinstance(row, dict) or set(row) != {'question', 'keywords', 'answer', 'face'}:
            raise ValueError('Invalid QA schema')
        face = row['face']
        if type(face) is not int or face not in (101, 102, 104, 119, 120, 136, 137, 141):
            raise ValueError('Invalid QA face')
        answer = field(row['answer'], 256)
        question = field(row['question'], 128)
        if not isinstance(row['keywords'], list):
            raise ValueError('Invalid QA aliases')
        aliases = list(dict.fromkeys([question] + [field(v, 128) for v in row['keywords']]))
        if not 1 <= len(aliases) <= 16:
            raise ValueError('QA alias limit')
        for alias in aliases:
            key = identity(alias)
            if not key or key in owners:
                raise ValueError('Empty or duplicate QA alias')
            owners.add(key)
        lines.append('\t'.join([str(face), answer] + aliases))
    raw = ('\n'.join(lines) + '\n').encode('utf-8')
    if len(raw) > 524288:
        raise ValueError('QA asset size limit')
    return raw, {'rows': len(rows), 'aliases': len(owners)}


def stage(model_dir, output, qa_source=None):
    output = output.absolute()
    if output.exists() or output.is_symlink():
        raise FileExistsError('Asset output must be a new directory: ' + str(output))
    output.parent.mkdir(parents=True, exist_ok=True)
    temporary = Path(tempfile.mkdtemp(prefix='assets-', dir=str(output.parent)))
    try:
        qa_raw, qa_counts = encode_qa(qa_source or ROOT.parent / 'device/data/xiaobai-qa.json')
        sources = []
        for kind, names in (('prompts', PROMPTS), ('stories', STORIES)):
            sources.extend((f'{kind}/{name}', ROOT.parent / 'data' / kind / name) for name in names)
        sources.extend((f'daily/{p.name}', p) for p in sorted((ROOT.parent / 'data/daily').glob('*.mp3')))
        sources.extend((f'models/{name}', model_dir / name) for name in MODELS)
        sources.extend((song['file'], ROOT / 'assets' / song['file']) for song in MUSIC)
        entries = []
        expected_music = {song['file']: song['sha256'] for song in MUSIC}
        for relative, source in sorted(sources):
            if source.is_symlink() or not source.is_file():
                raise ValueError('Missing regular local asset: ' + str(source))
            raw = source.read_bytes()
            if not 1 <= len(raw) <= 24000000:
                raise ValueError('Asset outside runtime size bounds: ' + relative)
            digest = hashlib.sha256(raw).hexdigest()
            if relative in expected_music and digest != expected_music[relative]:
                raise ValueError('Rendered music integrity mismatch: ' + relative)
            target = temporary / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(raw)
            entries.append({'file': relative, 'bytes': len(raw), 'sha256': digest})
        qa_path = 'knowledge/qa.tsv'
        (temporary / 'knowledge').mkdir()
        (temporary / qa_path).write_bytes(qa_raw)
        entries.append({'file': qa_path, 'bytes': len(qa_raw), 'sha256': hashlib.sha256(qa_raw).hexdigest()})
        catalog = {'schema_version': 1, 'files': entries,
                   'qa': dict(qa_counts, schema_version=1, file=qa_path),
                   'music': [{k: v for k, v in song.items() if k != 'sha256'} for song in MUSIC],
                   'weather': cached_weather()}
        encoded = (json.dumps(catalog, ensure_ascii=False, indent=2) + '\n').encode('utf-8')
        if len(encoded) > 32768:
            raise ValueError('Runtime catalog size limit')
        (temporary / 'bundle.json').write_bytes(encoded)
        temporary.rename(output)
        print(json.dumps({'assets': str(output), 'files': len(entries),
                          'bytes': sum(entry['bytes'] for entry in entries),
                          'weather_date': catalog['weather']['date']}, ensure_ascii=False))
    finally:
        if temporary.exists():
            shutil.rmtree(temporary)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--model-dir', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    stage(args.model_dir, args.output)
