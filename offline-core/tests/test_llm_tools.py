"""Host tests for the LLM tool layer: reply parsing, request body, canonical utterances.

Compiles the real LlmBridge (android.jar supplies org.json) and the extracted
static canonicalUtterance from CoreService, then exercises pure logic only —
no network, no Android runtime.
"""
import pathlib
import re
import subprocess
import tempfile
import unittest

SRC = pathlib.Path(__file__).resolve().parents[1] / "src/com/xiaobai/core"
SDK = pathlib.Path("/opt/android-sdk/platforms/android-19/android.jar")
# android.jar's org.json classes are compile-time stubs ("Stub!" at runtime);
# the repo ships a real implementation for host tests.
JSON_JAR = pathlib.Path(__file__).resolve().parents[2] / "weather-module/tests/lib/android-json-0.0.20131108.vaadin1.jar"

CORE = (SRC / "LlmBridge.java").read_text()
SERVICE = (SRC / "CoreService.java").read_text()

REPLY = '''
import org.json.JSONException;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import android.os.Handler;

public class Bridge {
    public static final class Reply {
        public final String text, tool, args;
        private Reply(String text, String tool, String args) { this.text = text; this.tool = tool; this.args = args; }
        static Reply ofText(String t) { return new Reply(t, null, null); }
        static Reply ofTool(String n, String a) { return new Reply(null, n, a); }
        public boolean hasTool() { return tool != null; }
    }
}
'''

# extract the real static bodies from the production sources
def extract(source, signature, climit=1):
    start = source.index(signature)
    end = source.index('\n    }\n', start) + len('\n    }\n')
    return source[start:end]

parse_reply = extract(CORE, '    static Reply parseReply(String raw)')
tools_json = extract(CORE, '    private static JSONArray toolsJson()')
_pstart = CORE.index('    private static JSONObject param(')
_pend = CORE.index('\n    }\n', CORE.index('private static JSONArray params(')) + len('\n    }\n')
param = CORE[_pstart:_pend].replace('private static', 'static')
tool = extract(CORE, '    private static JSONObject tool(')
_cstart = SERVICE.index('    static String canonicalUtterance(String tool, JSONObject a)')
_cend = SERVICE.index('\n    }\n', SERVICE.index('if ("stop_media".equals(tool)) return "停止";', _cstart)) + len('\n    }\n')
canonical = SERVICE[_cstart:_cend]

JAVA = '''
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

public class Harness {
    static final Set<String> TOOLS = new HashSet<String>(Arrays.asList(
        "play_music", "tell_story", "get_weather", "set_alarm",
        "remind_in", "list_alarms", "set_volume", "turn_head", "stop_media"));

REPLY_PARSE
PARAM
TOOL_FN
TOOLS_JSON
CANONICAL

    static final class Reply {
        final String text, tool, args;
        private Reply(String text, String tool, String args) { this.text = text; this.tool = tool; this.args = args; }
        static Reply ofText(String t) { return new Reply(t, null, null); }
        static Reply ofTool(String n, String a) { return new Reply(null, n, a); }
        boolean hasTool() { return tool != null; }
    }

    static void check(boolean b, String why) { if (!b) throw new AssertionError(why); }

    public static void main(String[] args) throws Exception {
        // --- parseReply: tool_calls win, only known tool names
        String argsJson = new JSONObject().put("query", "晴天").toString();
        JSONObject fn = new JSONObject().put("name", "play_music").put("arguments", argsJson);
        JSONObject fixture = new JSONObject().put("choices", new JSONArray().put(new JSONObject()
                .put("message", new JSONObject().put("tool_calls",
                        new JSONArray().put(new JSONObject().put("function", fn))))));
        Reply tool = parseReply(fixture.toString());
        check(tool != null && tool.hasTool(), "tool_calls not parsed");
        check("play_music".equals(tool.tool), "wrong tool name");
        check(tool.args.contains("晴天"), "tool args lost");

        JSONObject unknownFn = new JSONObject().put("name", "delete_everything").put("arguments", "{}");
        Reply unknown = parseReply(new JSONObject().put("choices", new JSONArray().put(new JSONObject()
                .put("message", new JSONObject().put("tool_calls",
                        new JSONArray().put(new JSONObject().put("function", unknownFn)))))).toString());
        check(unknown == null || !unknown.hasTool(), "unknown tool must not execute");

        Reply text = parseReply(new JSONObject().put("choices", new JSONArray().put(new JSONObject()
                .put("message", new JSONObject().put("content", "因为瑞利散射呀。")))).toString());
        check(text != null && !text.hasTool() && text.text.contains("瑞利散射"), "plain text lost");
        check(parseReply("not json") == null, "garbage accepted");
        check(parseReply(new JSONObject().put("error", new JSONObject().put("code", "1113")).toString()) == null,
                "error accepted");
        check(parseReply(new JSONObject().put("choices", new JSONArray()).toString()) == null, "empty choices accepted");

        // --- toolsJson shape
        JSONArray tools = toolsJson();
        check(tools.length() == 9, "tool count " + tools.length());
        JSONObject play = tools.getJSONObject(0).getJSONObject("function");
        check("play_music".equals(play.getString("name")), "first tool name");
        check(play.getJSONObject("parameters").getJSONObject("properties").has("children"), "children param lost");

        // --- canonical utterances
        check("播放儿歌".equals(canonicalUtterance("play_music", new JSONObject().put("children", true))), "children music");
        check("播放晴天".equals(canonicalUtterance("play_music", new JSONObject().put("query", "晴天"))), "named music");
        check("播放音乐".equals(canonicalUtterance("play_music", new JSONObject())), "random music");
        check("讲三只小猪的故事".equals(canonicalUtterance("tell_story", new JSONObject().put("name", "三只小猪"))), "named story");
        check("讲个故事".equals(canonicalUtterance("tell_story", new JSONObject())), "generic story");
        check("深圳明天天气".equals(canonicalUtterance("get_weather", new JSONObject().put("city", "深圳").put("when", "明天"), "深圳明天天气")), "city weather");
        check("明天天气".equals(canonicalUtterance("get_weather",
                new JSONObject().put("city", "云城区").put("when", "明天"),
                "我想知道明天出门要不要带伞")), "invented city not in sentence must be dropped");
        check("深圳明天天气".equals(canonicalUtterance("get_weather",
                new JSONObject().put("city", "深圳市").put("when", "明天"), "深圳明天天气")), "admin suffix tolerated");
        check("今天天气".equals(canonicalUtterance("get_weather", new JSONObject().put("when", ""))), "local weather");
        check("今天天气".equals(canonicalUtterance("get_weather",
                new JSONObject().put("city", "小白的家").put("when", "今天"))), "invented city must be dropped");
        check("今天天气".equals(canonicalUtterance("get_weather",
                new JSONObject().put("city", "本地"))), "local city word must be dropped");
        check("今天天气".equals(canonicalUtterance("get_weather",
                new JSONObject().put("when", "下周"))), "out-of-vocabulary day must fall back to today");
        check("明天7点半的闹钟".equals(canonicalUtterance("set_alarm", new JSONObject().put("hour", 7).put("minute", 30))), "half alarm");
        check("每天6点一刻的闹钟".equals(canonicalUtterance("set_alarm",
                new JSONObject().put("date", "每天").put("hour", 6).put("minute", 15))), "daily quarter alarm");
        check("10分钟后提醒我".equals(canonicalUtterance("set_alarm",
                new JSONObject().put("date", "now").put("hour", 0).put("minute", 10))), "relative misfiled as alarm");
        check("45分钟后提醒我".equals(canonicalUtterance("set_alarm",
                new JSONObject().put("hour", 0).put("minute", 45))), "relative hour-zero alarm");
        check(canonicalUtterance("set_alarm", new JSONObject().put("hour", 99)) == null, "bad hour accepted");
        check("15分钟后提醒我".equals(canonicalUtterance("remind_in", new JSONObject().put("minutes", 15))), "relative reminder");
        check(canonicalUtterance("remind_in", new JSONObject().put("minutes", 500)) == null, "bad reminder accepted");
        check("查询闹钟".equals(canonicalUtterance("list_alarms", new JSONObject())), "list alarms");
        check("音量调到8".equals(canonicalUtterance("set_volume", new JSONObject().put("level", 8))), "absolute volume");
        check("音量大一点".equals(canonicalUtterance("set_volume", new JSONObject().put("direction", "up"))), "volume up");
        check("向左看".equals(canonicalUtterance("turn_head", new JSONObject().put("direction", "left"))), "head left");
        check("向左看".equals(canonicalUtterance("turn_head", new JSONObject().put("direction", "左边"))), "head left synonym");
        check(canonicalUtterance("turn_head", new JSONObject().put("direction", "window")) == null, "vague direction mapped");
        check("回正".equals(canonicalUtterance("turn_head", new JSONObject().put("direction", "center"))), "head center");
        check("停止".equals(canonicalUtterance("stop_media", new JSONObject())), "stop media");
        check(canonicalUtterance("dangerous_tool", new JSONObject()) == null, "unknown tool mapped");
        System.out.println("PASS");
    }

}
'''.replace('REPLY_PARSE', parse_reply.replace('static Reply parseReply', 'static Reply parseReply')
            .replace('Reply.ofText', 'Reply.ofText').replace('Reply.ofTool', 'Reply.ofTool')
            .replace('TOOLS.contains', 'TOOLS.contains')) \
  .replace('PARAM', param.replace('private static', 'static')) \
  .replace('TOOL_FN', tool.replace('private static', 'static')) \
  .replace('TOOLS_JSON', tools_json.replace('private static', 'static')) \
  .replace('CANONICAL', canonical)


class LlmToolTests(unittest.TestCase):
    def run_java(self):
        with tempfile.TemporaryDirectory(prefix='llm-tools-') as folder:
            file = pathlib.Path(folder) / 'Harness.java'
            file.write_text(JAVA, encoding='utf-8')
            compiled = subprocess.run(['javac', '-encoding', 'UTF-8',
                                       '-classpath', '%s:%s' % (JSON_JAR, SDK), '-d', folder, str(file)],
                                      capture_output=True, text=True)
            self.assertEqual(compiled.returncode, 0, compiled.stderr)
            result = subprocess.run(['java', '-classpath', folder + ':' + str(JSON_JAR) + ':' + str(SDK), 'Harness'],
                                    capture_output=True, text=True, timeout=30)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn('PASS', result.stdout)

    def test_tool_layer_end_to_end_logic(self):
        self.run_java()


ROUTER_HARNESS = """
package com.xiaobai.core;

public final class RouterProbe {
    static void check(boolean b, String why) { if (!b) throw new AssertionError(why); }
    public static void main(String[] args) throws Exception {
        LocalRouter r = new LocalRouter();
        Decision standby = r.route("为什么天是蓝的", false, false, 0, 80);
        check("ignore".equals(standby.kind), "standby chatter must stay silent, got " + standby.kind);
        Decision woken = r.route("小白小白为什么天是蓝的", false, false, 0, 80);
        check("reply".equals(woken.kind), "wake word must open chat, got " + woken.kind);
        check(woken.wake, "woken chat must carry wake=true");
        check(LocalRouter.isUnknownReply(woken), "woken chat must be routed as unknown reply");
        Decision narration = r.route("电视在说小白小白你好呀", false, false, 0, 80);
        check("ignore".equals(narration.kind), "narration mentioning the name must stay ignored");
        Decision active = r.route("为什么天是蓝的", true, false, 0, 80);
        check("reply".equals(active.kind), "active window chatter must reach chat");
        Decision ack = r.route("好", true, false, 0, 80);
        check("ignore".equals(ack.kind), "self-echo acknowledgement must stay silent");
        Decision joke = r.route("小白小白给我讲个笑话", false, false, 0, 80);
        check(joke.text != null && !joke.text.contains("这个故事"),
                "joke request must not fall into story lookup, got " + joke.text);
        Decision story = r.route("小白小白讲个故事", false, false, 0, 80);
        check(!"ignore".equals(story.kind), "generic story request must still work");
        Decision hello = r.route("小白小白你好", false, false, 0, 80);
        check(hello.text != null && hello.text.contains("嗨"), "greeting must not become self-introduction");
        Decision praise = r.route("小白小白你真棒", false, false, 0, 80);
        check(praise.text != null && (praise.text.contains("谢谢夸奖")), "praise must not become self-introduction");
        Decision who = r.route("小哥，你是谁", false, false, 0, 80);
        check(who.text != null && who.text.contains("我是公子小哥"), "truncated identity must still answer identity");
        System.out.println("PASS");
    }
}
"""


class RouterWakeGateTests(unittest.TestCase):
    def test_wake_word_opens_chat_and_standby_stays_silent(self):
        with tempfile.TemporaryDirectory(prefix="router-gate-") as folder:
            folder = pathlib.Path(folder)
            (folder / "RouterProbe.java").write_text(ROUTER_HARNESS, encoding="utf-8")
            sources = [str(SRC / "LocalRouter.java"), str(SRC / "Decision.java"),
                       str(folder / "RouterProbe.java")]
            compiled = subprocess.run(["javac", "-encoding", "UTF-8", "-classpath",
                                       "%s:%s" % (JSON_JAR, SDK), "-d", str(folder)] + sources,
                                      capture_output=True, text=True)
            self.assertEqual(compiled.returncode, 0, compiled.stderr)
            result = subprocess.run(["java", "-classpath",
                                     "%s:%s:%s" % (folder, JSON_JAR, SDK), "com.xiaobai.core.RouterProbe"],
                                    capture_output=True, text=True, timeout=30)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn("PASS", result.stdout)


if __name__ == '__main__':
    unittest.main()
