"""Offline corpus contract; stdlib only, no device/service/network access.

Run: PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s tests \
     -p test_qa_corpus.py -v
Answer length means Unicode characters (including punctuation/digits), with
at least 20 Han characters. The required examples protect common misconceptions.
"""
import json
from pathlib import Path
import re
import unicodedata
import unittest


ROOT = Path(__file__).resolve().parents[1]
CORPUS = ROOT / "device/data/xiaobai-qa.json"
SOURCES = ROOT / "device/data/qa-corpus-sources.md"
HAN = re.compile(r"[\u3400-\u4dbf\u4e00-\u9fff]")
VALID_FACES = {101, 102, 104, 119, 120, 136, 137, 141}


def normalized(text):
    """Mirror punctuation-insensitive alias identity, not runtime fuzzy routing."""
    text = unicodedata.normalize("NFKC", text).lower()
    return "".join(c for c in text if not c.isspace() and
                   not unicodedata.category(c).startswith("P"))


class QaCorpusTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.raw = CORPUS.read_bytes()
        cls.rows = json.loads(cls.raw.decode("utf-8"))

    def row_for(self, question):
        rows = [r for r in self.rows if r.get("question") == question]
        self.assertEqual(len(rows), 1, "required question: " + question)
        return rows[0]

    def test_at_least_300_entries(self):
        self.assertIsInstance(self.rows, list, "Android loader expects JSONArray")
        self.assertGreaterEqual(len(self.rows), 300)

    def test_utf8_without_bom(self):
        self.assertFalse(self.raw.startswith(b"\xef\xbb\xbf"))
        self.assertTrue(self.raw.endswith(b"\n"))
        self.assertIn("为什么", self.raw.decode("utf-8"))

    def test_schema_is_loader_compatible(self):
        for i, row in enumerate(self.rows):
            with self.subTest(entry=i):
                self.assertIsInstance(row, dict)
                self.assertEqual(set(row), {"question", "keywords", "answer", "face"})
                for field in ("question", "answer"):
                    self.assertIsInstance(row[field], str)
                    self.assertTrue(row[field].strip())
                    self.assertEqual(row[field], row[field].strip())
                self.assertIsInstance(row["keywords"], list)
                self.assertGreaterEqual(len(row["keywords"]), 2)
                self.assertIs(type(row["face"]), int)
                self.assertIn(row["face"], VALID_FACES)
                self.assertIn(row["question"], row["keywords"])
                for alias in row["keywords"]:
                    self.assertIsInstance(alias, str)
                    self.assertGreaterEqual(len(HAN.findall(alias)), 4)
                    self.assertEqual(alias, alias.strip())
                    self.assertTrue(normalized(alias))

    def test_answers_are_short_child_friendly_text(self):
        for row in self.rows:
            with self.subTest(question=row["question"]):
                answer = row["answer"]
                self.assertGreaterEqual(len(HAN.findall(answer)), 20)
                self.assertGreaterEqual(len(answer), 20)
                self.assertLessEqual(len(answer), 80)
                self.assertNotRegex(answer, r"[\r\n\t]|https?://|\[\d+\]")

    def test_questions_are_unique(self):
        questions = [normalized(row["question"]) for row in self.rows]
        self.assertEqual(len(questions), len(set(questions)))

    def test_answers_are_not_duplicate_padding(self):
        answers = [normalized(row["answer"]) for row in self.rows]
        self.assertEqual(len(answers), len(set(answers)))

    def test_aliases_have_one_owner(self):
        owners = {}
        for row in self.rows:
            aliases = [normalized(alias) for alias in row["keywords"]]
            self.assertEqual(len(aliases), len(set(aliases)), row["question"])
            for alias in aliases:
                self.assertNotIn(alias, owners, "%s: %s / %s" %
                                 (alias, owners.get(alias), row["question"]))
                owners[alias] = row["question"]

    def test_no_robot_commands_or_local_marketing(self):
        banned = r"本地|(?<!互)联网|云端|零延迟|毫秒|公子小哥|唤醒|电量查询|停止播放|播放音乐|向左看|向右看"
        for row in self.rows:
            self.assertNotRegex(" ".join([row["question"], row["answer"]] +
                                         row["keywords"]), banned)

    def test_standard_sky_aliases(self):
        row = self.row_for("天空为什么是蓝色的")
        self.assertIn("天为什么是蓝的", row["keywords"])
        self.assertIn("散射", row["answer"])
        self.assertNotIn("最多", row["answer"])

    def test_vacuum_light_speed_is_exact(self):
        answer = self.row_for("光的速度有多快")["answer"]
        self.assertIn("真空", answer)
        self.assertIn("299792458", answer)
        self.assertIn("米每秒", answer)
        self.assertIn("约", answer)

    def test_earth_diameter_states_which_measurement(self):
        answer = self.row_for("地球的直径有多大")["answer"]
        self.assertIn("平均", answer)
        self.assertIn("赤道", answer)
        self.assertIn("约", answer)
        self.assertIn("12742", answer)
        self.assertIn("12756", answer)
        self.assertIn("千米", answer)

    def test_seasons_are_not_caused_by_distance(self):
        answer = self.row_for("为什么有春夏秋冬")["answer"]
        self.assertIn("倾斜", answer)
        self.assertIn("不是", answer)
        self.assertIn("远近", answer)

    def test_moon_shines_by_reflecting_sunlight(self):
        answer = self.row_for("月亮为什么会发光")["answer"]
        self.assertIn("反射", answer)
        self.assertIn("太阳", answer)

    def test_space_is_not_a_sound_medium(self):
        answer = self.row_for("太空里能听见声音吗")["answer"]
        self.assertIn("真空", answer)
        self.assertIn("不能", answer)

    def test_burn_first_aid_rejects_toothpaste(self):
        answer = self.row_for("烫伤后可以涂牙膏吗")["answer"]
        self.assertIn("不能", answer)
        self.assertIn("流动", answer)
        self.assertIn("大人", answer)
        self.assertIn("医", answer)

    def test_thunderstorm_tree_shelter_is_rejected(self):
        answer = self.row_for("打雷时能躲在大树下吗")["answer"]
        self.assertIn("不能", answer)
        self.assertIn("大人", answer)
        self.assertIn("建筑", answer)

    def test_misconceptions_keep_uncertainty(self):
        self.assertIn("不一定", self.row_for("打哈欠是因为缺氧吗")["answer"])
        self.assertIn("多数", self.row_for("鱼为什么睁着眼睡觉")["answer"])
        self.assertIn("还", self.row_for("恐龙为什么灭绝了")["answer"])
        self.assertIn("还", self.row_for("人为什么会做梦")["answer"])

    def test_sources_are_public_and_document_limitations(self):
        text = SOURCES.read_text(encoding="utf-8")
        self.assertIn("## Sources", text)
        for domain in ("bipm.org", "nasa.gov", "weather.gov", "who.int"):
            self.assertIn(domain, text)
        self.assertIn("0 次网络查询", text)
        self.assertIn("不是 0ms", text)
        self.assertIn("语音识别", text)
        self.assertIn("20", text)
        self.assertIn("80", text)


if __name__ == "__main__":
    unittest.main()
