#!/usr/bin/env python3
"""Standard-library host tests; all generated files stay in the allowed scratch dir."""
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import time
import unittest

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "src/com/xiaobai/core"
SCRATCH = Path("/root/.hermes/cache/scratch/xiaobai-offline-router-tests")
ANDROID_JAR = Path("/opt/android-sdk/platforms/android-19/android.jar")

HARNESS = r'''
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

public final class RouterHarness {
    private static int checks;

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }

    private static Class<?> load(String name) throws Exception {
        try {
            return Class.forName("com.xiaobai.core." + name);
        } catch (ClassNotFoundException missing) {
            throw new AssertionError(name + " contract class is missing", missing);
        }
    }

    private static Object router() throws Exception {
        return load("LocalRouter").getConstructor().newInstance();
    }

    private static Object route(Object router, String raw, boolean active,
                                boolean media, long now, int battery) throws Exception {
        return router.getClass().getMethod("route", String.class, boolean.class,
                boolean.class, long.class, int.class)
                .invoke(router, raw, active, media, now, battery);
    }

    private static String string(Object decision, String field) throws Exception {
        return (String) decision.getClass().getField(field).get(decision);
    }

    private static boolean wake(Object decision) throws Exception {
        return decision.getClass().getField("wake").getBoolean(decision);
    }

    private static int face(Object decision) throws Exception {
        return decision.getClass().getField("face").getInt(decision);
    }

    private static void kind(Object decision, String expected) throws Exception {
        check(expected.equals(string(decision, "kind")),
                "expected " + expected + " but got " + string(decision, "kind")
                + ": " + string(decision, "text"));
    }

    /** Daily chatter moved from the generic "reply" kind into the local daily bank. */
    private static void daily(Object decision) throws Exception {
        String kind = string(decision, "kind");
        check("reply".equals(kind) || "daily_text".equals(kind), "daily kind " + kind);
        check(!string(decision, "text").isEmpty(), "daily text present");
    }

    private static long at(String value) throws Exception {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        format.setLenient(false);
        return format.parse(value).getTime();
    }

    private static void testDecision() throws Exception {
        Class<?> type = load("Decision");
        check(Modifier.isFinal(type.getModifiers()), "Decision must be final");
        String[] names = {"kind", "text", "localFile", "face", "wake"};
        Class<?>[] types = {String.class, String.class, String.class, int.class, boolean.class};
        check(type.getFields().length == names.length, "exactly five public decision fields");
        for (int i = 0; i < names.length; i++) {
            Field field = type.getField(names[i]);
            check(field.getType() == types[i], "wrong field type: " + names[i]);
            check(Modifier.isPublic(field.getModifiers()) && Modifier.isFinal(field.getModifiers()),
                    "immutable public field: " + names[i]);
        }
        Constructor<?> constructor = type.getConstructor(String.class, String.class,
                String.class, int.class, boolean.class);
        Object decision = constructor.newInstance("reply", "你好", "prompts/greet_1.mp3", 104, true);
        kind(decision, "reply");
        check("你好".equals(string(decision, "text")), "constructor must preserve text");
        check("prompts/greet_1.mp3".equals(string(decision, "localFile")), "relative file preserved");
        check(face(decision) == 104 && wake(decision), "face and wake preserved");
    }

    private static void testWakeStandby() throws Exception {
        Object router = router();
        for (String noise : new String[] {null, "", "。", "嗯", "我", "啊", "电视正在说话", "你好"}) {
            Object decision = route(router, noise, false, false, 0, 50);
            kind(decision, "ignore");
            check(string(decision, "text").isEmpty() && string(decision, "localFile").isEmpty(),
                    "standby noise must stay silent");
            check(!wake(decision) && face(decision) == 0, "standby must not wake or change face");
        }
        for (String word : new String[] {"公子小哥", "公子小歌", "公子小哥哥", " 公子小哥！ "}) {
            Object decision = route(router, word, false, true, 0, 50);
            kind(decision, "wake");
            check(wake(decision), "pure wake sets wake flag");
            check(!string(decision, "text").isEmpty(), "wake acknowledgement");
        }
        for (String command : new String[] {"公子小哥，你好", "你好，公子小哥哥", "公子小歌你好"}) {
            Object decision = route(router, command, false, false, 0, 50);
            daily(decision);
            check(wake(decision), "wake payload executed in the same turn");
            check(!string(decision, "text").isEmpty(), "payload response");
        }
        kind(route(router, "故事里的公子小哥很勇敢", false, false, 0, 50), "ignore");
        for (String noise : new String[] {null, "。", "嗯", "我"}) {
            Object decision = route(router, noise, true, false, 0, 50);
            kind(decision, "ignore");
            check(string(decision, "text").isEmpty(), "active noise still silent");
        }
        Object unknown = route(router, "量子引力怎么统一", true, false, 0, 50);
        kind(unknown, "reply");
        check(string(unknown, "text").contains("还没听懂") && string(unknown, "text").contains("播放虫儿飞")
                && !string(unknown, "text").contains("只会离线"),
                "unknown active request gives examples without implying network shutdown");
        check(!wake(unknown) && string(unknown, "localFile").isEmpty(), "no fake resource or wake");
    }

    private static void testDaily() throws Exception {
        Object router = router();
        String[][] samples = {
            {"你好", "早上好", "晚上好", "哈喽", "在吗", "请打个招呼"},
            {"你是谁", "你叫什么名字", "介绍一下自己"},
            {"你真棒", "真聪明", "真可爱", "我喜欢你"},
            {"讲个笑话", "逗我开心", "说个笑话", "无聊"},
            {"你今天心情怎么样", "你开心吗", "我今天很开心"},
            {"我很难过", "我不开心", "安慰我一下", "我有点孤独"},
            {"谢谢", "谢谢你", "辛苦了", "多谢小哥"}
        };
        for (String[] group : samples) {
            for (String input : group) {
                Object decision = route(router, input, true, false, 0, 50);
                daily(decision);
                check(!string(decision, "text").contains("还不懂"), "known daily request: " + input);
                // 101 greeting, 104 identity/mood, 121 comfort, 135 praise/blush, 137 joke.
                check(face(decision) == 101 || face(decision) == 104 || face(decision) == 121
                                || face(decision) == 135 || face(decision) == 137,
                        "friendly daily face: " + input + " -> " + face(decision));
            }
        }
        String[] rotating = {"你好", "讲个笑话", "你今天心情怎么样", "谢谢", "安慰我一下"};
        for (String input : rotating) {
            Set<String> variants = new HashSet<String>();
            for (int i = 0; i < 9; i++) variants.add(string(route(router, input, true, false, 0, 50), "text"));
            check(variants.size() >= 2 && variants.size() <= 3, "bounded rotating variants: " + input);
        }
        for (String input : new String[] {"晚安", "去睡觉吧", "我要睡觉了", "不聊了", "休眠", "再见"}) {
            Object decision = route(router, input, true, false, 0, 50);
            // Sleep intents moved into the daily bank so they can say goodbye first.
            check("sleep".equals(string(decision, "kind")) || "daily_sleep".equals(string(decision, "kind")),
                    "sleep kind " + string(decision, "kind") + ": " + input);
            check(face(decision) == 102, "sleep face");
            check(!wake(decision), "sleep should not raise wake flag");
        }
        for (String input : new String[] {"我不想睡觉", "不要休眠", "我没有难过", "不是要讲笑话", "他很聪明但是我问量子引力"}) {
            Object decision = route(router, input, true, false, 0, 50);
            kind(decision, "reply");
            check(string(decision, "localFile").isEmpty(), "negation or embedded keyword must not play prompt: " + input);
        }
        Object ability = route(router, "你能做什么", true, false, 0, 50);
        kind(ability, "reply");
        check(string(ability, "localFile").isEmpty(), "forbidden ability_1 never used");
        check(string(ability, "text").contains("本地和在线歌曲") && string(ability, "text").contains("缓存")
                && string(ability, "text").contains("要联网") && string(ability, "text").contains("表情和转头互动")
                && !string(ability, "text").contains("现场校准"),
                "abilities distinguish network media from cached facts and enabled interaction motion");
        check(!string(ability, "text").contains("查实时天气"), "no real-time weather promise");
    }

    private static void testControls() throws Exception {
        Object router = router();
        String[][] inputs = {
            {"停止", "停止播放", "别放了", "不要播放歌曲", "不想听歌", "闭嘴"},
            {"暂停", "暂停播放", "停一下", "先停一会儿"},
            {"继续", "继续播放", "恢复播放", "接着放"},
            {"下一首", "下一曲", "换一首", "切歌"},
            {"大声一点", "音量大一点", "调大音量", "声音调大一点"},
            {"小声一点", "音量小一点", "调小音量", "声音调小一点"}
        };
        String[] kinds = {"stop", "pause", "resume", "next", "volume_up", "volume_down"};
        for (int i = 0; i < inputs.length; i++) {
            for (String input : inputs[i]) {
                Object decision = route(router, input, true, true, 0, 50);
                kind(decision, kinds[i]);
                check(string(decision, "localFile").isEmpty(), "control delegates to owner: " + input);
                check(face(decision) == 0, "controls do not force a face");
            }
        }
        for (String input : new String[] {"停止", "别放了", "暂停", "停一下"}) {
            Object decision = route(router, input, false, true, 0, 50);
            check("stop".equals(string(decision, "kind")) || "pause".equals(string(decision, "kind")),
                    "media may be interrupted without wake: " + input);
            check(!wake(decision), "interrupt does not open a wake session");
            kind(route(router, input, false, false, 0, 50), "ignore");
        }
        String[] mediaCommands = {"继续播放", "下一首", "上一首"};
        String[] mediaKinds = {"resume", "next", "previous"};
        for (int i = 0; i < mediaCommands.length; i++) {
            kind(route(router, mediaCommands[i], false, true, 0, 50), mediaKinds[i]);
            kind(route(router, mediaCommands[i], false, false, 0, 50), "ignore");
        }
        // Volume is reversible and is the one control that must work from standby
        // ("大点声" shouted from across the room), so it deliberately skips the gate.
        kind(route(router, "大声一点", false, false, 0, 50), "volume_up");
        kind(route(router, "小声一点", false, false, 0, 50), "volume_down");
        kind(route(router, "你好", false, true, 0, 50), "ignore");
        Object waking = route(router, "公子小哥下一首", false, true, 0, 50);
        kind(waking, "next");
        check(wake(waking), "wake can interrupt media with payload");
        for (String input : new String[] {"不要停止", "别暂停", "下一首是什么歌", "故事里的人说停止了"}) {
            Object decision = route(router, input, true, true, 0, 50);
            // A negated or quoted control must not execute; the router stays silent rather
            // than confirming an action the user just forbade.
            kind(decision, "ignore");
            check(string(decision, "text").isEmpty() && string(decision, "localFile").isEmpty(),
                    "negated or quoted control is silent: " + input);
        }
        // A negated volume step is answered in words instead ("好，那音量先不动。") because
        // silence there reads as a failed command, but it must not change the level.
        Object negatedVolume = route(router, "不要调大音量", true, true, 0, 50);
        kind(negatedVolume, "reply");
        check(string(negatedVolume, "text").contains("音量"), "negated volume explains itself");
        check(string(negatedVolume, "localFile").isEmpty(), "negated volume has no playback");
    }

    private static void testStories() throws Exception {
        Object router = router();
        String[] titles = (String[]) router.getClass().getMethod("getStoryTitles").invoke(router);
        String[] expected = {"龟兔赛跑", "三只小猪", "小红帽", "小马过河", "乌鸦喝水"};
        String[] files = {"stories/story_guitusaipao.mp3", "stories/story_sanzhixiaozhu.mp3",
                "stories/story_xiaohongmao.mp3", "stories/story_xiaomaguoghe.mp3", "stories/story_wuyasheshui.mp3"};
        check(titles.length == 5, "five existing stories");
        Set<String> actual = new HashSet<String>();
        for (String title : titles) actual.add(title);
        for (int i = 0; i < expected.length; i++) {
            check(actual.contains(expected[i]), "known title " + expected[i]);
            for (String input : new String[] {expected[i], "讲一个" + expected[i] + "的故事", "播放" + expected[i]}) {
                Object decision = route(router, input, true, false, 0, 50);
                kind(decision, "story");
                check(files[i].equals(string(decision, "localFile")), "exact existing mapping: " + input);
                check(string(decision, "text").contains(expected[i]), "named story acknowledgement");
            }
        }
        titles[0] = "被修改";
        String[] again = (String[]) router.getClass().getMethod("getStoryTitles").invoke(router);
        check(!"被修改".equals(again[0]), "story list defensive copy");
        Set<String> cycle = new HashSet<String>();
        for (int i = 0; i < 10; i++) {
            Object decision = route(router, "讲个本地故事", true, false, 0, 50);
            kind(decision, "story");
            cycle.add(string(decision, "localFile"));
        }
        check(cycle.size() == 5, "local stories rotate through five files");
        // A bare "讲个故事" searches online first with the packaged story as fallback,
        // so the packaged rotation is reached through the explicit "本地" selector.
        kind(route(router, "讲个故事", true, false, 0, 50), "story_query");
        Object waking = route(router, "公子小哥哥，讲个龟兔赛跑", false, false, 0, 50);
        kind(waking, "story");
        check(wake(waking), "wake payload starts the requested story");
        for (String input : new String[] {"讲白雪公主的故事", "公子小哥讲白雪公主", "播放阿拉丁的故事"}) {
            Object decision = route(router, input, true, false, 0, 50);
            kind(decision, "story_query");
            check(string(decision, "localFile").isEmpty(), "unavailable story must not silently replace it");
            check(string(decision, "text").contains(input.contains("白雪公主") ? "白雪公主" : "阿拉丁"),
                    "unavailable story name remains intact");
            check(string(decision, "text").endsWith(" 儿童故事"), "online search retains story context");
        }
        for (String input : new String[] {"别讲龟兔赛跑", "不要播放故事", "我不想听小红帽"}) {
            kind(route(router, input, true, false, 0, 50), "stop");
        }
        for (String input : new String[] {"不是要讲故事", "我看过龟兔赛跑但是想问数学", "不要睡觉音乐", "晚安"}) {
            Object decision = route(router, input, true, false, 0, 50);
            check(!"story".equals(string(decision, "kind")) && !"music".equals(string(decision, "kind")),
                    "negation or embedded title does not start media: " + input);
        }
        kind(route(router, "讲个故事", false, false, 0, 50), "ignore");
    }

    private static void music(Object router, String[] titles, String[] files) throws Exception {
        router.getClass().getMethod("setMusicTitles", String[].class, String[].class)
                .invoke(router, (Object) titles, (Object) files);
    }

    private static void testMusic() throws Exception {
        Object router = router();
        for (String input : new String[] {"播放音乐", "放首歌", "播放摇滚歌曲", "听儿歌"}) {
            Object decision = route(router, input, true, false, 0, 50);
            kind(decision, "reply");
            check(string(decision, "localFile").isEmpty(), "no fabricated music path");
            check(string(decision, "text").contains("没有") && string(decision, "text").contains("本地"),
                    "honest empty music library");
            if (input.contains("摇滚")) check(string(decision, "text").contains("摇滚"), "genre preserved");
        }
        for (String input : new String[] {"播放周杰伦晴天", "放一首孤勇者", "我想听青花瓷", "播放不存在的歌"}) {
            Object decision = route(router, input, true, false, 0, 50);
            kind(decision, "music_query");
            check(string(decision, "localFile").isEmpty(), "no local file for music_query");
        }
        // Explicit caller-provided fixture paths, NOT a claim that song assets exist.
        String[] titles = {"测试摇滚曲", "测试儿歌曲", "测试轻音乐曲"};
        String[] files = {"music/test_rock.mp3", "music/test_children.mp3", "music/test_calm.mp3"};
        music(router, titles, files);
        titles[0] = "被修改";
        files[0] = "music/changed.mp3";
        Object rock = route(router, "播放摇滚歌曲", true, false, 0, 50);
        kind(rock, "music");
        check("music/test_rock.mp3".equals(string(rock, "localFile")), "genre selects only tagged local music");
        check(string(rock, "text").contains("测试摇滚曲"), "defensive title copy");
        Object children = route(router, "放一首儿歌", true, false, 0, 50);
        kind(children, "music");
        check("music/test_children.mp3".equals(string(children, "localFile")), "children genre not dropped");
        kind(route(router, "放点轻音乐", true, false, 0, 50), "music");
        Object explicit = route(router, "播放测试轻音乐曲", true, false, 0, 50);
        kind(explicit, "music");
        check("music/test_calm.mp3".equals(string(explicit, "localFile")), "exact title lookup");
        Set<String> cycle = new HashSet<String>();
        for (int i = 0; i < 6; i++) {
            Object decision = route(router, "放首歌", true, false, 0, 50);
            kind(decision, "music");
            cycle.add(string(decision, "localFile"));
        }
        check(cycle.size() == 3, "generic music rotates registered files");
        Object jazz = route(router, "播放爵士音乐", true, false, 0, 50);
        kind(jazz, "reply");
        check(string(jazz, "text").contains("没有"), "missing genre returns reply");
        for (String input : new String[] {"播放不存在的歌", "播放白雪公主主题曲"}) {
            Object decision = route(router, input, true, false, 0, 50);
            kind(decision, "music_query");
            check(string(decision, "localFile").isEmpty(), "missing title routes to music_query");
        }
        Object unavailableGenre = route(router, "播放爵士音乐", true, false, 0, 50);
        check(string(unavailableGenre, "text").contains("爵士"), "missing genre retained in reply");
        Object wakeMusic = route(router, "公子小哥播放测试儿歌曲", false, false, 0, 50);
        kind(wakeMusic, "music");
        check(wake(wakeMusic), "music wake payload same turn");
        music(router, new String[] {"龟兔赛跑"}, new String[] {"music/test_same_name.mp3"});
        Object storyFirst = route(router, "播放龟兔赛跑", true, false, 0, 50);
        kind(storyFirst, "story");
        check("stories/story_guitusaipao.mp3".equals(string(storyFirst, "localFile")), "story wins title collision");
        for (String input : new String[] {"不要放摇滚歌曲", "别播放龟兔赛跑", "不是要播放音乐", "晚安，别放歌", "我看到播放音乐四个字"}) {
            Object decision = route(router, input, true, false, 0, 50);
            check(!"music".equals(string(decision, "kind")) && !"story".equals(string(decision, "kind")),
                    "negation, sleep or embedded keyword never plays: " + input);
        }
        music(router, null, null);
        Object cleared = route(router, "放首歌", true, false, 0, 50);
        kind(cleared, "reply");
        check(string(cleared, "localFile").isEmpty(), "explicit null/null clears playlist");
        kind(route(router, "放首歌", false, true, 0, 50), "ignore");
    }

    private static void testUtilities() throws Exception {
        Object router = router();
        long morning = at("2026-11-09 09:07");
        // 2026-12-16 §七 #3 time-wake-gate: idle time asks (TV/background speech)
        // stay silent; an open window or the KWS keyword path (CoreService stamps
        // the window) still reports. Content assertions moved to windowed calls.
        for (String input : new String[] {"现在几点", "几点了", "现在几点钟", "报一下时间", "现在时间", "今天几号", "今天星期几"}) {
            kind(route(router, input, false, false, morning, 50), "ignore");
        }
        for (String input : new String[] {"现在几点", "几点了", "现在几点钟", "报一下时间", "现在时间"}) {
            Object decision = route(router, input, true, false, morning, 50);
            kind(decision, "time");
            check(string(decision, "text").contains("9点7分"), "time uses supplied epoch");
            check(string(decision, "localFile").isEmpty(), "dynamic local TTS, no hourly prompt");
            check(!wake(decision), "direct utility does not claim wake word");
        }
        Object afternoon = route(router, "现在几点", true, false, at("2026-11-09 15:00"), 50);
        kind(afternoon, "time");
        check(string(afternoon, "text").contains("15点整"), "24-hour hour/minute calculation");
        Object date = route(router, "今天几号", true, false, morning, 50);
        kind(date, "time");
        check(string(date, "text").contains("2026年11月9日"), "supplied date not host date");
        Object weekday = route(router, "今天星期几", true, false, morning, 50);
        kind(weekday, "time");
        check(string(weekday, "text").contains("星期一"), "weekday calculation");
        for (String input : new String[] {"还有多少电", "电量", "电量多少", "需要充电吗"}) {
            Object decision = route(router, input, false, false, morning, 37);
            kind(decision, "battery");
            check(string(decision, "text").contains("37"), "only supplied battery value");
            check(string(decision, "localFile").isEmpty(), "battery local TTS");
        }
        for (int value : new int[] {-1, 101, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
            Object decision = route(router, "电量", false, false, morning, value);
            kind(decision, "battery");
            check(string(decision, "text").contains("不知道"), "invalid battery is unknown, not fabricated");
        }
        for (int value : new int[] {0, 100}) {
            Object decision = route(router, "电量", false, false, morning, value);
            kind(decision, "battery");
            check(string(decision, "text").contains(Integer.toString(value)), "battery boundaries");
        }
        for (String input : new String[] {"我昨天听到现在几点这句话", "讲一个时间的故事", "不是问电量", "天气这个词怎么写"}) {
            Object decision = route(router, input, false, false, morning, 37);
            kind(decision, "ignore");
            check(string(decision, "text").isEmpty(), "no proactive telemetry");
        }
        Object awake = route(router, "公子小哥现在几点", false, false, morning, 37);
        kind(awake, "time");
        check(wake(awake), "wake utility payload");
        for (String input : new String[] {null, "", "。", "你好"}) {
            kind(route(router, input, false, false, morning, 0), "ignore");
        }
    }

    private static void weather(Object router, String city, String date, String summary) throws Exception {
        router.getClass().getMethod("setWeather", String.class, String.class, String.class)
                .invoke(router, city, date, summary);
    }

    private static void invalidWeather(Object router, String city, String date, String summary) throws Exception {
        try {
            weather(router, city, date, summary);
            throw new AssertionError("invalid weather must be rejected");
        } catch (java.lang.reflect.InvocationTargetException rejected) {
            check(rejected.getCause() instanceof IllegalArgumentException, "explicit weather validation");
        }
    }

    private static void testWeather() throws Exception {
        Object router = router();
        long now = at("2026-11-09 09:07");
        for (String input : new String[] {"天气", "今天天气怎么样", "天气预报", "今天冷不冷", "会下雨吗"}) {
            Object decision = route(router, input, false, false, now, 50);
            kind(decision, "weather");
            check(string(decision, "text").contains("没有") && string(decision, "text").contains("离线天气信息"),
                    "no cache means no invented weather");
            check(string(decision, "localFile").isEmpty(), "weather locally synthesized from text");
        }
        weather(router, "上海", "2026-11-07", "16℃，阴转多云，最高19℃，最低15℃");
        Object stale = route(router, "今天天气怎么样", false, false, now, 50);
        kind(stale, "weather");
        String text = string(stale, "text");
        check(text.contains("2026-11-07") && text.contains("上海"), "exact date and supplied city");
        check(text.contains("这是11月7日缓存，不是实时"), "stale date warning");
        check(text.contains("16℃") && text.contains("阴转多云") && text.contains("19℃") && text.contains("15℃"),
                "only caller-provided cached facts");
        check(!text.contains("自动定位") && !text.contains("今天") && !text.contains("今日"), "no stale current-day claim");
        weather(router, "上海", "2026-11-09", "阴，16℃");
        Object sameDay = route(router, "天气", true, false, now, 50);
        kind(sameDay, "weather");
        check(string(sameDay, "text").contains("2026-11-09") && string(sameDay, "text").contains("缓存"), "even same-day date named");
        check(string(sameDay, "text").contains("不是实时"), "cache never called real-time");
        weather(router, "测试城", "2024-02-29", "多云");
        invalidWeather(router, "测试城", "2023-02-29", "多云");
        invalidWeather(router, "测试城", "2026-13-01", "多云");
        invalidWeather(router, "测试城", "2026-11-31", "多云");
        invalidWeather(router, "测试城", "2026-1-01", "多云");
        invalidWeather(router, "测试城", " 2026-11-07", "多云");
        invalidWeather(router, null, "2026-11-07", "多云");
        invalidWeather(router, "", "2026-11-07", "多云");
        invalidWeather(router, repeat("城", 33), "2026-11-07", "多云");
        invalidWeather(router, "测试城", "2026-11-07", repeat("阴", 257));
        invalidWeather(router, "测试城", "2026-11-07", "已自动定位到上海，今天晴，实时天气");
        Object preserved = route(router, "天气", true, false, now, 50);
        check(string(preserved, "text").contains("2024-02-29"), "bad updates do not corrupt previous cache");
        Object waking = route(router, "公子小哥天气怎么样", false, false, now, 50);
        kind(waking, "weather");
        check(wake(waking), "compound wake weather");
        for (String input : new String[] {"天气这个词怎么写", "不要说天气", "故事中的天气很奇怪"}) {
            kind(route(router, input, false, false, now, 50), "ignore");
        }
    }

    private static String repeat(String value, int count) {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < count; i++) result.append(value);
        return result.toString();
    }

    private static void invalidMusic(Object router, String[] titles, String[] files) throws Exception {
        try {
            music(router, titles, files);
            throw new AssertionError("invalid playlist must be rejected");
        } catch (java.lang.reflect.InvocationTargetException rejected) {
            check(rejected.getCause() instanceof IllegalArgumentException, "explicit playlist validation");
        }
    }

    private static void testSafety() throws Exception {
        Object router = router();
        for (String input : new String[] {"向左看", "往左看", "左转"}) {
            Object decision = route(router, input, true, false, 0, 50);
            kind(decision, "motion_left");
            check(string(decision, "text").contains("向左"), "directional acknowledgement");
            check(face(decision) == 137 && string(decision, "localFile").isEmpty(), "expression without motor prompt");
        }
        for (String input : new String[] {"回正", "转过来", "头转一下"}) {
            Object decision = route(router, input, true, false, 0, 50);
            kind(decision, "motion_center");
            check(string(decision, "text").contains("回正") && face(decision) == 104, "center gesture");
        }
        kind(route(router, "向右看", true, false, 0, 50), "motion_right");
        kind(route(router, "回正", false, true, 0, 50), "ignore");
        Object woken = route(router, "公子小哥回正", false, false, 0, 50);
        kind(woken, "motion_center");
        check(wake(woken), "wake payload keeps motion routed");
        for (String file : new String[] {"https://example.invalid/song.mp3", "file:///tmp/song.mp3",
                "../song.mp3", "music/../song.mp3", "/song.mp3", "music\\song.mp3", "music/%2e%2e/song.mp3",
                "music//song.mp3", "music/./song.mp3", "music/song.mp3?token=x", "music/song.mp3\n", ""}) {
            invalidMusic(router, new String[] {"测试曲"}, new String[] {file});
        }
        invalidMusic(router, new String[] {"测试曲"}, null);
        invalidMusic(router, null, new String[] {"music/test.mp3"});
        invalidMusic(router, new String[] {"测试曲"}, new String[0]);
        invalidMusic(router, new String[] {null}, new String[] {"music/test.mp3"});
        invalidMusic(router, new String[] {""}, new String[] {"music/test.mp3"});
        invalidMusic(router, new String[] {repeat("曲", 65)}, new String[] {"music/test.mp3"});
        invalidMusic(router, new String[] {"测试曲", "测试曲"}, new String[] {"music/a.mp3", "music/b.mp3"});
        String[] tooManyTitles = new String[33];
        String[] tooManyFiles = new String[33];
        for (int i = 0; i < 33; i++) {
            tooManyTitles[i] = "测试曲" + i;
            tooManyFiles[i] = "music/test_" + i + ".mp3";
        }
        invalidMusic(router, tooManyTitles, tooManyFiles);
        music(router, new String[] {"测试曲"}, new String[] {"music/test.mp3"});
        invalidMusic(router, new String[] {"坏曲"}, new String[] {"../bad.mp3"});
        Object preserved = route(router, "放首歌", true, false, 0, 50);
        kind(preserved, "music");
        check("music/test.mp3".equals(string(preserved, "localFile")), "invalid playlist update atomic");
        long start = System.nanoTime();
        Object noise = route(router, repeat("电视背景噪音", 10000) + "播放测试曲", false, false, 0, 50);
        kind(noise, "ignore");
        check(System.nanoTime() - start < 1000000000L, "oversized text rejected promptly");
        Object activeLong = route(router, repeat("哈", 10000) + "你好", true, false, 0, 50);
        check(!"music".equals(string(activeLong, "kind")) && !"story".equals(string(activeLong, "kind")), "long input never partial-matches");
    }

    private static void testDecisionSafety() throws Exception {
        Constructor<?> constructor = load("Decision").getConstructor(String.class, String.class,
                String.class, int.class, boolean.class);
        for (String path : new String[] {"../escape.mp3", "https://example.invalid/a.mp3", "/absolute.mp3", "music/../a.mid", null}) {
            try {
                constructor.newInstance("music", "测试", path, 104, false);
                throw new AssertionError("Decision must reject unsafe resource path: " + path);
            } catch (java.lang.reflect.InvocationTargetException rejected) {
                check(rejected.getCause() instanceof IllegalArgumentException, "safe Decision resource boundary");
            }
        }
        try {
            constructor.newInstance("network", "测试", "", 104, false);
            throw new AssertionError("Decision kind outside contract must be rejected");
        } catch (java.lang.reflect.InvocationTargetException rejected) {
            check(rejected.getCause() instanceof IllegalArgumentException, "finite decision kind contract");
        }
        Object midi = constructor.newInstance("music", "测试", "music/test_original.mid", 104, false);
        check("music/test_original.mid".equals(string(midi, "localFile")), "relative MIDI file supported without playback");
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new AssertionError("one scenario required");
        switch (args[0]) {
            case "decision": testDecision(); break;
            case "wake_standby": testWakeStandby(); break;
            case "daily": testDaily(); break;
            case "controls": testControls(); break;
            case "stories": testStories(); break;
            case "music": testMusic(); break;
            case "utilities": testUtilities(); break;
            case "weather": testWeather(); break;
            case "safety": testSafety(); break;
            case "decision_safety": testDecisionSafety(); break;
            default: throw new AssertionError("unknown scenario: " + args[0]);
        }
        System.out.println("PASS " + args[0] + " assertions=" + checks);
    }
}
'''


class LocalRouterTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        SCRATCH.mkdir(parents=True, exist_ok=True)
        cls.run_id = str(time.time_ns())
        cls.classes = SCRATCH / "classes"
        if cls.classes.exists():
            shutil.rmtree(cls.classes)
        cls.classes.mkdir()
        harness = SCRATCH / "RouterHarness.java"
        harness.write_text(HARNESS, encoding="utf-8")
        sources = [str(p) for p in (SRC / "Decision.java", SRC / "LocalRouter.java") if p.is_file()]
        command = ["javac", "--release", "8", "-encoding", "UTF-8", "-Xlint:all,-options", "-Werror",
                   "-d", str(cls.classes), *sources, str(harness)]
        result = subprocess.run(command, text=True, capture_output=True, timeout=30)
        (SCRATCH / "host-compile.log").write_text(result.stdout + result.stderr, encoding="utf-8")
        if result.returncode:
            raise AssertionError("host javac failed:\n" + result.stdout + result.stderr)

    def scenario(self, name):
        command = ["java", "-ea", "-Duser.timezone=Asia/Shanghai", "-Dfile.encoding=UTF-8",
                   "-cp", str(self.classes), "RouterHarness", name]
        result = subprocess.run(command, text=True, capture_output=True, timeout=10)
        event = {"run_id": self.run_id, "phase": os.environ.get("TDD_PHASE", "VERIFY"),
                 "scenario": name, "returncode": result.returncode,
                 "stdout": result.stdout, "stderr": result.stderr}
        with (SCRATCH / "test-evidence.jsonl").open("a", encoding="utf-8") as stream:
            stream.write(json.dumps(event, ensure_ascii=False) + "\n")
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn("PASS " + name, result.stdout)
        print(result.stdout.strip())

    def test_decision_public_immutable_contract(self):
        self.scenario("decision")

    def test_decision_rejects_unsafe_paths_and_out_of_contract_kinds(self):
        self.scenario("decision_safety")

    def test_wake_payload_standby_and_noise_boundaries(self):
        self.scenario("wake_standby")

    def test_daily_categories_variants_sleep_and_honest_abilities(self):
        self.scenario("daily")

    def test_media_controls_interrupts_and_negated_controls(self):
        self.scenario("controls")

    def test_existing_story_mapping_rotation_and_non_destructive_wake(self):
        self.scenario("stories")

    def test_music_registration_genre_preservation_and_story_precedence(self):
        self.scenario("music")

    def test_on_demand_time_date_weekday_and_battery_without_wake(self):
        self.scenario("utilities")

    def test_cached_weather_dates_validation_and_no_live_promises(self):
        self.scenario("weather")

    def test_motion_disabled_local_only_playlist_validation_and_bounded_input(self):
        self.scenario("safety")

    def test_android_api19_source_target8_compile(self):
        self.assertTrue(ANDROID_JAR.is_file(), "required Android API19 bootclasspath missing")
        target = SCRATCH / "android19-classes"
        target.mkdir(exist_ok=True)
        command = ["javac", "-source", "8", "-target", "8", "-bootclasspath", str(ANDROID_JAR),
                   "-encoding", "UTF-8", "-Xlint:all,-options", "-Werror", "-d", str(target),
                   str(SRC / "Decision.java"), str(SRC / "LocalRouter.java")]
        result = subprocess.run(command, text=True, capture_output=True, timeout=30)
        (SCRATCH / "android19-compile.log").write_text(result.stdout + result.stderr, encoding="utf-8")
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual("", result.stdout + result.stderr, "warning-free API19 compile")
        for name in ("Decision", "LocalRouter"):
            data = (target / "com/xiaobai/core" / (name + ".class")).read_bytes()
            self.assertEqual(b"\xca\xfe\xba\xbe", data[:4])
            self.assertEqual(52, int.from_bytes(data[6:8], "big"), "Java8 classfile")
        print("PASS android19 compile source=8 target=8 bootclasspath=android-19")

    def test_data_only_bytecode_and_existing_resource_paths(self):
        allowed_refs = {"java/lang/Object", "java/lang/String", "java/lang/StringBuilder",
                        "java/lang/IllegalArgumentException", "java/lang/Character", "java/lang/Integer",
                        "java/lang/Double", "java/lang/Math", "java/lang/NumberFormatException",
                        "java/util/ArrayList", "java/util/Collections", "java/util/List",
                        "java/util/Calendar", "java/util/GregorianCalendar", "java/util/Locale",
                        "java/util/regex/Pattern", "java/util/regex/Matcher",
                        "com/xiaobai/core/Decision", "com/xiaobai/core/LocalRouter",
                        "com/xiaobai/core/LocalRouter$Knowledge",
                        "com/xiaobai/core/LocalRouter$Extension"}
        for name in ("Decision", "LocalRouter", "LocalRouter$Knowledge"):
            source = (SRC / (name.split('$')[0] + ".java")).read_text(encoding="utf-8")
            self.assertNotRegex(source, r"(?:java\.(?:net|io|nio)|android\.|Runtime|ProcessBuilder|System\.|\bnative\b|\bThread\b)")
            self.assertNotIn("ability_1.mp3", source)
            result = subprocess.run(["javap", "-verbose", "-classpath", str(self.classes),
                                     "com.xiaobai.core." + name], text=True, capture_output=True, timeout=10)
            self.assertEqual(0, result.returncode, result.stderr)
            refs = set(re.findall(r"= Class\s+#\d+\s+//\s+(\S+)", result.stdout))
            refs = {ref.strip('"') for ref in refs if not ref.strip('"').startswith("[")}
            self.assertLessEqual(refs, allowed_refs, "no networking, hardware, I/O or service classes")
            (SCRATCH / (name + "-bytecode.txt")).write_text(result.stdout, encoding="utf-8")
            for relative in set(re.findall(r'"((?:prompts|stories)/[^"\s]+\.mp3)"', source)):
                asset = ROOT.parent / "data" / relative
                self.assertTrue(asset.is_file() and asset.stat().st_size > 0, "real existing resource: " + relative)
                self.assertNotIn("turn_", relative, "no motor-success prompt")
                self.assertNotIn("hourly_", relative, "no proactive time prompt")
        print("PASS offline boundary bytecode allowlist and real prompt/story assets")


if __name__ == "__main__":
    unittest.main()
