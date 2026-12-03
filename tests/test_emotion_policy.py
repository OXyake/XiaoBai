"""Exercise the real, pure Java EmotionPolicy on a JVM; never ADB/hardware.

Only this policy and a reflection harness are compiled. No Android doubles,
PlayerService, StandaloneBrain, vendor services, network or credentials.
"""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "player/src/com/xiaobai/player/EmotionPolicy.java"
SCRATCH = Path(os.environ.get("TMPDIR", "/root/.hermes/cache/scratch"))

HARNESS = r'''import java.lang.reflect.Method;
public final class EmotionPolicyHarness {
    public static void main(String[] args) throws Exception {
        Class<?> policy = Class.forName("com.xiaobai.player.EmotionPolicy");
        boolean integer = "knownFace".equals(args[0]);
        Method method = policy.getMethod(args[0], integer ? Integer.TYPE : String.class);
        for (int i = 1; i < args.length; i++) {
            Object value = integer ? Integer.valueOf(args[i])
                : ("__NULL__".equals(args[i]) ? null : args[i]);
            System.out.println(method.invoke(null, value));
        }
    }
}'''


class EmotionPolicyTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        SCRATCH.mkdir(parents=True, exist_ok=True)
        cls.temp = tempfile.TemporaryDirectory(prefix="xiaobai-emotion-jvm-", dir=SCRATCH)
        cls.work = Path(cls.temp.name)
        cls.harness = cls.work / "EmotionPolicyHarness.java"
        cls.harness.write_text(HARNESS, encoding="utf-8")
        cls.compiled = False

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def compile_policy(self):
        self.assertTrue(SOURCE.is_file(), "EmotionPolicy.java is missing: pure policy not implemented")
        self.assertIsNotNone(shutil.which("javac"), "A local JDK is required")
        self.assertIsNotNone(shutil.which("java"), "A local JVM is required")
        if not type(self).compiled:
            result = subprocess.run(
                ["javac", "--release", "8", "-Xlint:-options", "-encoding", "UTF-8",
                 "-d", str(self.work), str(SOURCE), str(self.harness)],
                capture_output=True, text=True, timeout=30,
            )
            self.assertEqual(0, result.returncode, result.stdout + result.stderr)
            self.assertEqual("", result.stderr, "Policy must compile without warnings")
            type(self).compiled = True

    def query(self, method, *values):
        self.compile_policy()
        args = ["__NULL__" if value is None else str(value) for value in values]
        result = subprocess.run(
            ["java", "-cp", str(self.work), "EmotionPolicyHarness", method, *args],
            capture_output=True, text=True, timeout=10,
        )
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual("", result.stderr)
        lines = result.stdout.splitlines()
        self.assertEqual(len(values), len(lines))
        return lines

    def faces(self, *values):
        return [int(value) for value in self.query("faceFor", *values)]

    def test_known_face_accepts_only_reviewed_presentation_codes(self):
        safe = [101, 102, 104, 106, 118, 119, 120, 121, 135, 136, 137, 139, 140, 141, 1003]
        self.assertEqual(["true"] * len(safe), self.query("knownFace", *safe))
        unsafe = [-1, 0, 99, 100, 103, 105, 107, 108, 109, 110, 111, 112, 113,
                  *range(114, 118), *range(122, 135), *range(138, 139), *range(142, 148),
                  500, 1000, 1001, 1002, 10000, 10001, 10002, 10003, 100000,
                  -2147483648, 2147483647]
        self.assertEqual(["false"] * len(unsafe), self.query("knownFace", *unsafe))

    def test_praise_uses_factory_heartbeat(self):
        self.assertEqual([135] * 6, self.faces("praise", "你真棒", "公子小哥，你太聪明了", "做得好", "干得漂亮", "  GOOD JOB!  "))
        self.assertEqual([0] * 3, self.faces("你不聪明", "good jobless", "appraised value"))

    def test_flirt_uses_heartbeat_not_cry_end(self):
        self.assertEqual([135] * 6, self.faces('flirt', '我爱你', '小哥我喜欢你呀', '亲一个', '么么哒', 'LOVE YOU'))
        self.assertEqual([0] * 2, self.faces('flirtingly', '我不喜欢你'))

    def test_shame_is_a_poor_proxy_not_a_fake_shy_enum(self):
        self.assertEqual([140] * 6, self.faces('shame', '我有点害羞', '小哥不好意思了', '你害羞了', '别夸我啦', "I'm embarrassed"))
        self.assertEqual([0, 136], self.faces('我不害羞', '羞涩是什么'))

    def test_crying_uses_cry_start(self):
        self.assertEqual([106] * 6, self.faces('cry', '我想哭', '我好委屈', '我哭了', '泪流满面', "I'm crying"))
        self.assertEqual([0] * 2, self.faces('我不想哭', '欲哭无泪这个词'))

    def test_sad_mood_uses_sad_not_device_modes(self):
        self.assertEqual([121] * 6, self.faces('sad', '我很难过', '我有点伤心', '心情不好', '我好孤独', 'I feel sad'))
        self.assertEqual([0] * 3, self.faces('我不伤心', '我不难过', 'sadistic'))

    def test_joke_uses_squint_not_sleep_end(self):
        self.assertEqual([137] * 6, self.faces('joke', '讲个笑话', '小哥你真调皮', '逗我笑', '哈哈哈', 'tell me a joke'))
        self.assertEqual([0] * 1, self.faces('jokeless'))

    def test_angry_uses_anger(self):
        self.assertEqual([118] * 6, self.faces('angry', '我很生气', '小哥生气了', '气死我了', '给我一个生气的表情', "I'm angry"))
        self.assertEqual([0] * 2, self.faces('我不生气', 'angry bird'))

    def test_curiosity_uses_puzzled_not_appliances(self):
        self.assertEqual([120] * 6, self.faces('curious', '我很好奇', '我有点困惑', '我不明白', '搞不懂', "I'm confused"))
        self.assertEqual([0] * 3, self.faces('我不好奇', '我不困惑', 'curiously'))

    def test_thinking_uses_consider(self):
        self.assertEqual([141] * 6, self.faces('think', '让我想想', '思考一下', '认真想想', '我想一想', 'let me think'))
        self.assertEqual([0] * 2, self.faces('thinkpad', '不要思考'))

    def test_soothe_is_a_smile_proxy_and_overrides_sad_keywords(self):
        self.assertEqual([104] * 6, self.faces('soothe', '安慰我', '我难过，安慰我一下', '别伤心，有我在', '放轻松', "don't worry"))

    def test_surprise_uses_amazed_not_clock_end(self):
        self.assertEqual([119] * 6, self.faces('surprise', '我很惊讶', '太让我吃惊了，小哥吃惊', '吓一跳', '给我一个惊讶的表情', "I'm amazed"))
        self.assertEqual([0] * 2, self.faces('我不惊讶', 'surprisingly'))

    def test_qa_uses_earnest_for_offline_and_cloud_questions(self):
        self.assertEqual([136] * 6, self.faces('qa', 'knowledge', '天为什么是蓝的', '彩虹是怎么形成的', '你真棒，为什么天是蓝的', 'how does a rainbow form?'))

    def test_happy_uses_smile_start(self):
        self.assertEqual([104] * 6, self.faces('happy', '我很开心', '小哥真高兴', '笑一个', '给我一个笑脸', "I'm happy"))
        self.assertEqual([0] * 2, self.faces('happyland', '我不是真的开心'))

    def test_control_commands_abstain_even_when_they_contain_emotion_words(self):
        commands = ["停止", "停止讲笑话", "你真棒，但停止", "暂停一下，我很难过", "别放了，我爱你",
                    "别唱了", "闭嘴，安慰我", "别讲笑话了", "别逗我笑了", "stop, good job",
                    "pause, I love you", "don't tell me a joke", "停止播放107", "停止思考"]
        self.assertEqual([0] * len(commands), self.faces(*commands))

    def test_speechless_uses_factory_speechless(self):
        self.assertEqual([139] * 5, self.faces('speechless', '我真无语', '无语了', '无言以对', "I'm speechless"))
        self.assertEqual([136], self.faces('无语是什么意思'))

    def test_explicit_sleep_selects_sleep_start_without_acting(self):
        self.assertEqual([102] * 5, self.faces('sleep', '睡觉', '休息', '晚安', '小哥，去休息吧'))
        self.assertEqual([0] * 3, self.faces('不要睡觉', '你睡觉了吗', 'sleeping dog'))

    def test_unknown_music_title_has_a_safe_stable_default(self):
        self.assertEqual(["104"] * 6, self.query("preferredMusicFace", None, "", "未知歌曲", "107", "109 110 103", "晴天"))

    def test_music_sad_selects_verified_face(self):
        self.assertEqual(["121"] * 6, self.query("preferredMusicFace", '悲伤的歌', '孤独的夜', '分手情歌', '再见爱情', 'Lonely night', 'tears'))

    def test_music_love_selects_verified_face(self):
        self.assertEqual(["135"] * 5, self.query("preferredMusicFace", '告白气球', '甜蜜情歌', '爱情转移', '小幸运', 'LOVE STORY'))

    def test_music_playful_selects_verified_face(self):
        self.assertEqual(["137"] * 5, self.query("preferredMusicFace", '摇滚舞曲', '搞怪小曲', '可爱颂', 'DANCE PARTY', 'hip hop rap'))

    def test_music_calm_selects_verified_face(self):
        self.assertEqual(["136"] * 5, self.query("preferredMusicFace", '舒缓轻音乐', '摇篮曲', '夜曲', '睡前纯音乐', 'peaceful lullaby'))

    def test_qa_keeps_earnest_even_with_flirt_curiosity_or_other_mood(self):
        questions = ["我很好奇，为什么天是蓝的", "我爱你，请解释一下彩虹", "我很難過，什么是引力",
                     "太阳是什么", "恐龙怎么灭绝的", "宇宙有多大", "安慰是什么意思"]
        self.assertEqual([136] * len(questions), self.faces(*questions))

    def test_negated_commands_do_not_select_affection_or_joke(self):
        utterances = ["I don't love you", "我没有哭了", "我没有喜欢你", "别亲亲我", "不要抱抱我",
                      "别笑一个", "不要开个玩笑", "不要思考一下", "stopstop", "nonstop", "don't stop believing"]
        self.assertEqual([0] * len(utterances), self.faces(*utterances))

    def test_talk_label_is_speak_start_but_ordinary_conversation_is_not(self):
        self.assertEqual([1003, 1003, 1003, 0, 0], self.faces("talk", "speak", "说话表情", "talking cat", "我要说话"))

    def test_explicit_chinese_emotion_labels_use_safe_proxies(self):
        labels = ["害羞", "羞涩", "调皮", "困惑", "好奇", "惊讶", "吃惊", "生气", "愤怒", "伤心", "难过", "思考", "安慰", "夸奖"]
        self.assertEqual([140, 140, 137, 120, 120, 119, 119, 118, 118, 121, 121, 141, 104, 135], self.faces(*labels))

    def test_all_policy_outputs_are_abstention_or_allowlisted(self):
        texts = ["praise", "flirt", "shame", "sad", "cry", "joke", "angry", "curious", "think", "soothe",
                 "surprise", "qa", "sleep", "talk", "speechless", None, "110", "停止讲笑话"]
        values = self.faces(*texts)
        selected = [value for value in values if value != 0]
        self.assertEqual(["true"] * len(selected), self.query("knownFace", *selected))
        titles = [None, "", "晴天", "再见爱情", "告白气球", "摇滚", "睡前纯音乐", "SADISTIC", "loveless", "rockinghorse"]
        music = [int(value) for value in self.query("preferredMusicFace", *titles)]
        self.assertEqual(["true"] * len(music), self.query("knownFace", *music))
        self.assertNotIn(102, music, "A lullaby title must not put the device into sleep mode")
        self.assertEqual([104, 104, 104], music[-3:])

    def test_policy_is_stateless_and_has_no_device_or_io_boundary(self):
        source = SOURCE.read_text(encoding="utf-8")
        self.assertNotRegex(source, r"android\.|Handler|Runnable|Thread|sendBroadcast|turn_center|servo|java\.io|java\.net")
        self.compile_policy()
        result = subprocess.run(["javap", "-classpath", str(self.work), "-private", "com.xiaobai.player.EmotionPolicy"],
                                capture_output=True, text=True, timeout=10)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        fields = [line.strip() for line in result.stdout.splitlines()
                  if line.strip().startswith(("public ", "private ")) and ";" in line and "(" not in line]
        self.assertTrue(fields)
        self.assertTrue(all("static final" in line for line in fields), fields)
        self.assertEqual(self.faces("praise", "think", "sad"), self.faces("praise", "think", "sad"))

    def test_unmatched_text_abstains_instead_of_forcing_smile(self):
        self.assertEqual([0] * 6, self.faces(None, "", "  ", "嗯", "普通闲聊", "107 109 110 103"))


if __name__ == "__main__":
    unittest.main()
