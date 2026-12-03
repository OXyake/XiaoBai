"""Offline QA asset contract: host only, no device/audio/network actions."""
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location('qa_asset_packager', ROOT / 'package_assets.py')
PACK = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(PACK)
CORPUS = ROOT.parent / 'device/data/xiaobai-qa.json'


class QaBundleTests(unittest.TestCase):
    def encode(self, rows):
        with tempfile.TemporaryDirectory(prefix='qa-source-') as d:
            path = Path(d) / 'qa.json'
            path.write_text(json.dumps(rows, ensure_ascii=False), encoding='utf-8')
            return PACK.encode_qa(path)

    def test_all_rows_and_aliases_preserved(self):
        raw, meta = PACK.encode_qa(CORPUS)
        rows = json.loads(CORPUS.read_text())
        lines = raw.decode('utf-8').splitlines()
        self.assertEqual(len(rows), 345)
        self.assertEqual(meta, {'rows': 345, 'aliases': 761})
        self.assertEqual(len(lines), len(rows))
        self.assertLessEqual(len(raw), 524288)
        for line, row in zip(lines, rows):
            fields = line.split('\t')
            self.assertEqual(fields[:2], [str(row['face']), row['answer']])
            self.assertEqual(fields[2:], list(dict.fromkeys([row['question']] + row['keywords'])))

    def test_invalid_corpus_is_rejected(self):
        good = {'question': '天空是什么颜色', 'keywords': ['天空是什么颜色'],
                'answer': '晴朗的天空常呈蓝色。', 'face': 136}
        variants = [[], [dict(good, face=999)], [dict(good, face=True)],
                    [dict(good, answer='x' * 257)], [dict(good, answer='坏\t字段')],
                    [dict(good, question='')], [dict(good, keywords=['x' * 129])],
                    [dict(good, keywords=['a%d' % i for i in range(17)])],
                    [good, good], [dict(good, question='ABCD', keywords=['ABCD']),
                                   dict(good, question='ＡＢＣＤ！', keywords=['ＡＢＣＤ！'])],
                    [good] * 513]
        for value in variants:
            with self.subTest(value=str(value)[:80]), self.assertRaises(ValueError):
                self.encode(value)

    def test_invalid_source_bytes_are_rejected(self):
        with tempfile.TemporaryDirectory(prefix='qa-bytes-') as d:
            path = Path(d) / 'qa.json'
            for raw in (b'\xff', b' ' * 1048577):
                path.write_bytes(raw)
                with self.assertRaises((ValueError, UnicodeError)):
                    PACK.encode_qa(path)


if __name__ == '__main__':
    unittest.main(verbosity=2)
