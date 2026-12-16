package com.xiaobai.core;

import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.Matcher;

/** Data-only offline routing; use one owner thread. Supplied files must exist. */
public final class LocalRouter {
    private static final Pattern EDGES = Pattern.compile("^[\\s\\p{P}]+|[\\s\\p{P}]+$");
    // Public wake name: 公子小哥. Retain explicit legacy forms; do not infer
    // aliases from arbitrary substrings or claim unmeasured ASR robustness.
    static final String WAKE_NAMES = "公子小白|小白小白|白小白|小白白|小白|公子小哥哥|公子小哥儿|公子小哥|公子小歌"
            + "|恭子小哥|公仔小哥|公主小哥|公司小哥|报纸小哥|报子小哥|公子晓哥|公子小可|公子小个|房子小哥|公子小鸽"
            + "|小哥小哥";
    private static final String WAKE_NAME = "(?:" + WAKE_NAMES + ")";
    // A spoken particle can also begin a payload (for example, 哈喽).
    private static final String CALL_TAIL = "(?:[呀啊呢吧哦啦呐\\s\\p{P}]|哈(?!喽))*";
    private static final Pattern WAKE_PREFIX = Pattern.compile(
            "^(?:(?:喂|哎|诶|嗯|啊|那个|请)[\\s\\p{P}]*)*" + WAKE_NAME + CALL_TAIL);
    private static final Pattern WAKE_SUFFIX = Pattern.compile(WAKE_NAME + CALL_TAIL + "$");

    private static final Pattern[] DAILY = {
        command("你好|嗨|哈喽|早上好|中午好|下午好|晚上好|早啊|在吗|在不在|打个招呼"),
        command("你是谁|你?叫什么名字|你?叫什么|你叫啥|介绍一下自己|你的名字|你是什么"),
        command("你?(?:真|好|太|很)?(?:棒|聪明|可爱|乖|厉害|能干)|太厉害了|我?喜欢你|夸夸你|干得漂亮"),
        command("(?:给我|帮我)?(?:讲|来|说)(?:个|一个)?(?:笑话|段子)|逗我开心|开心一下|无聊|我好无聊"),
        command("你(?:今天)?心情怎么样|你(?:今天)?开心吗|我(?:今天)?(?:很|好|真|特别|非常)?(?:开心|高兴)"),
        command("我(?:今天)?(?:很|好|真|有点|特别|非常)?(?:难过|不开心|伤心|孤独|委屈)|安慰我(?:一下)?|我心情不好|鼓励我(?:一下)?|给我打气"),
        command("谢谢(?:你|小哥)?|多谢(?:你|小哥)?|辛苦了")
    };
    private static final Pattern SLEEP = command("(?:去)?(?:睡觉|休息)|我要睡觉了|睡吧|休眠|晚安|再见|拜拜|不聊了|退下|跪安");
    // Sleep timer: "N分钟后停止播放/关掉/关机" only stops media, never powers off the device.
    private static final Pattern SLEEP_TIMER = Pattern.compile(
            "(?:帮我|给我)?([0-9]{1,3}|[一二两三四五六七八九十]{1,3})(?:个)?(?:分钟|分)(?:后|以后|之后)(?:就)?(?:把)?(?:音乐|歌|歌儿|播放|声音)?(?:停止播放|停下|停止|关掉|静音|关闭播放)");
    private static final Pattern ABILITY = command("你?(?:能|会)做什么|你会什么|有什么功能|功能有哪些|会干嘛");
    private static final String MEDIA_NAME = "(?:音乐|歌曲|歌|故事)";
    private static final String STOP_ACTION = "(?:停止(?:播放)?|停下|关掉)";
    private static final String PAUSE_ACTION = "(?:先)?(?:暂停(?:播放|一下)?|停一下|停一会儿)";
    private static final String RESUME_ACTION = "(?:继续(?:播放|放|讲|听)?|恢复播放|接着(?:播放|放|讲|听))";
    private static final Pattern STOP = command(STOP_ACTION + MEDIA_NAME + "?|" + MEDIA_NAME + STOP_ACTION
            + "|闭嘴|安静|别吵|别说了|关掉播放|我?(?:别|不要|不许|不想|不用|不再)(?:再)?(?:播放|放|播|唱|听|讲|说)(?:.{0,60})");
    // Media-only tolerance uses known short command tails, never arbitrary Han.
    private static final Pattern MEDIA_STOP_TAIL = Pattern.compile(
            "^(?:请你|请|麻烦你)?(?:停止(?:播放)?|停下|关掉)(?:一下|下来|来|嘛|呗|哈|喽)[呀啊吧啦哦呢了]{0,1}$");
    private static final Pattern STOP_MENTION = Pattern.compile(
            "^(?:请你|请|麻烦你)?(?:停止|停下|关掉).*(?:不|没|吗|什么|啥|意思|命令|说|叫).*$");
    private static final Pattern PAUSE = command(PAUSE_ACTION + MEDIA_NAME + "?|" + MEDIA_NAME + PAUSE_ACTION);
    private static final Pattern RESUME = command(RESUME_ACTION + MEDIA_NAME + "?|" + MEDIA_NAME + RESUME_ACTION);
    private static final Pattern PREVIOUS = command("上一首|上一曲|上一个|前一首|前一个");
    private static final Pattern NARRATION = Pattern.compile(
            "(?:.*(?:主角叫|名字叫|名叫|叫作|说|喊|叫).*(?:" + WAKE_NAMES + ").*"
            + "|(?:" + WAKE_NAMES + ")(?:在故事|在电视|是故事|昨天|曾经|正在|说你好).*)");
    private static final Pattern QUOTED_WAKE_NAME = Pattern.compile(WAKE_NAME);
    /** Longest wake name starting the text, or null when the text does not begin with one. */
    /** True when the transcript names the robot at all; used to never eat a real wake. */
    static boolean mentionsWake(String text) {
        return text != null && QUOTED_WAKE_NAME.matcher(text).find();
    }
    private static String leadingWake(String text) {
        for (int end = text.length(); end > 0; end--) {
            String head = text.substring(0, end);
            if (QUOTED_WAKE_NAME.matcher(head).matches()) return head;
        }
        return null;
    }
    private static final Pattern QUOTED_VOLUME = Pattern.compile(
            "[\"'“‘「『＂＇]([^\"'”’」』＂＇]*)[\"'”’」』＂＇]");
    private static final Pattern NEXT = command("下一首|下一曲|下一个|换一首|换一个|切歌|切到下一首");
    private static final Pattern VOLUME_UP = command("(?!.*(?:吗|了))(?:(?:把|将|让|给)?(?:音量|声音)(?:调高|调大|增大|增加|加大|提高|开大|放大|升高|弄大)(?:一点|一点儿|点|一些|一下|些|点儿)?|(?:增大|增加|加大|提高|放大|调高|开大)(?:一点|一点儿|点|一些|一下|些|点儿)?(?:音量|声音)|大声一点|大点声|大一点声|音量大一点|声音大一点|声音大点|大点声音|响一点)");
    private static final Pattern VOLUME_DOWN = command("(?!.*(?:吗|了))(?:(?:把|将|让|给)?(?:音量|声音)(?:调低|调小|减小|减少|降低|减弱|关小|放小|弄小)(?:一点|一点儿|点|一些|一下|些|点儿)?|(?:减小|减少|降低|减弱|关小|放小)(?:一点|一点儿|点|一些|一下|些|点儿)?(?:音量|声音)|小声一点|小点声|小一点声|音量小一点|声音小一点|声音小点|小点声音|降点音量)");
    // Same grammar without the ^...$ anchors, so a command buried in a junk-prefixed
    // transcript ("姐姐没有声音大一点") is still recognised.
    // ASR turns 音量 into 一定要/你俩 often enough that the subject cannot be required,
    // and the verb phrase (调到/调到七) is unambiguous on its own inside a session.
    private static final Pattern VOLUME_SET = Pattern.compile(
            "(?:(?:把|将|给)?(?:音量|声音|一定要|你俩|约亮|应量)(?:调到|调成|调为|设为|设成|开到|放到|改成)?|(?:调到|调成|调为|设为|设成|开到|放到|改成))\\s*(\\d{1,2}|十一|十二|十三|十四|十五|一|二|三|四|五|六|七|八|九|十)"
            + "(?:档|格|级|个)?(?:的)?(?:音量|声音)?");
    private static final Pattern MUTE = command("静音|声音关掉|关掉声音|关闭声音|关声音|把声音关掉|声音小到最小");
    /** Barge-in: stop talking now, but do not touch the volume the user set. */
    private static final Pattern HUSH = command("闭嘴|别说话|不要说话|别出声|安静(?:一点|一下|点儿|点|下)?|别吵|不要吵");
    private static final Pattern UNMUTE = command("取消静音|解除静音|关闭静音|别静音了|打开声音|把声音打开|声音打开|恢复声音|声音开一下|开声音");
    private static final Pattern VOLUME_MAX = command("(?:把|将)?(?:音量|声音)(?:调到|开到|调成|设为)?最大(?:声|音量)?|最大音量|音量开到最大");
    private static final Pattern VOLUME_MIN = command("(?:把|将)?(?:音量|声音)(?:调到|开到|调成|设为)?最小(?:声|音量)?|最小音量|音量开到最小");
    private static final Pattern VOLUME_UP_ANY = Pattern.compile("(?!.*(?:吗|了))(?:(?:把|将|让|给)?(?:音量|声音)(?:调高|调大|增大|增加|加大|提高|开大|放大|升高|弄大)(?:一点|一点儿|点|一些|一下|些|点儿)?|(?:增大|增加|加大|提高|放大|调高|开大)(?:一点|一点儿|点|一些|一下|些|点儿)?(?:音量|声音)|大声一点|大点声|大一点声|音量大一点|声音大一点|声音大点|大点声音|响一点|(?<![长])大一点|(?<![长])大点儿|响一点)");
    private static final Pattern VOLUME_DOWN_ANY = Pattern.compile("(?!.*(?:吗|了))(?:(?:把|将|让|给)?(?:音量|声音)(?:调低|调小|减小|减少|降低|减弱|关小|放小|弄小)(?:一点|一点儿|点|一些|一下|些|点儿)?|(?:减小|减少|降低|减弱|关小|放小)(?:一点|一点儿|点|一些|一下|些|点儿)?(?:音量|声音)|小声一点|小点声|小一点声|音量小一点|声音小一点|声音小点|小点声音|降点音量|小一点|小点儿|小声点)");
    // Colloquial complaints ("声音太大了", "太吵了") carry 了, which the strict patterns
    // above reject on purpose. Keep them in separate unanchored rules so "声音大一点"
    // still means louder and only an explicit 太/有点/有些 qualifier means quieter.
    private static final Pattern VOLUME_SOFT_DOWN = Pattern.compile("(?:声音|音量)(?:太|有点|有些|好)(?:大|响)(?:了|啦)?|太吵(?:了|啦)?|吵死(?:了)?");
    private static final Pattern VOLUME_SOFT_UP = Pattern.compile("(?:声音|音量)(?:太|有点|有些|好)小(?:了|啦)?|听不清(?:楚)?|大声(?:一?点|点)");
    // ASR mangles 调 into 一条/一调 and often drops the 声音/音量 subject entirely
    // ("声音大一点" came back as "音量一条大了"). These fuzzy forms only fire inside an
    // open session so narration such as "买了一条大鱼" cannot change the volume.
    private static final Pattern VOLUME_FUZZY_UP = Pattern.compile("(?:音量|声音|约亮|应量)?(?:一条|一调|调)(?:大|高|道)(?:了|啦|点)?");
    private static final Pattern VOLUME_FUZZY_DOWN = Pattern.compile("(?:音量|声音)?(?:一条|一调|调)(?:小|低)(?:了|啦|点)?");
    // A negated clause is not a command: "不要调大音量" must leave the volume alone.
    // Trailing negation counts too: "降低音量不要" is a refusal, not a down command.
    private static final Pattern NEGATED_VOLUME = Pattern.compile(
            "(?:(?:不要|别|不用|甭|无需|不许)(?:再)?(?:把|将|给)?(?:音量|声音)?(?:调大|调高|调小|调低|放大|增大|加大|减小|降低|开大|关小|大声|小声)"
            + "|(?:(?:音量|声音)(?:调大|调高|调小|调低|放大|增大|加大|减小|降低|开大|关小)"
            + "|(?:调大|调高|调小|调低|放大|增大|加大|减小|降低|开大|关小)(?:音量|声音))"
            + "(?:一点|一点儿|点|一些|一下|些|点儿)?(?:不要|别|不用|甭|无需|不许))");
    // Reported speech is not a volume command: "他说降低音量" / "电视里说降低音量".
    private static final Pattern VOLUME_NARRATED = Pattern.compile(
            ".*(?:说|喊|讲|提到|说道|喊道|叫道|问道|问).*(?:音量|声音)?(?:调大|调高|调小|调低|放大|增大|加大|减小|降低|开大|关小|大声|小声).*");
    // A question about the phrase is not the command itself: "降低音量是什么意思".
    // Tight: the question must directly follow a volume-command phrase, so knowledge
    // questions like "声音为什么有高有低" or "放大镜为什么能放大东西" stay answerable.
    private static final Pattern VOLUME_QUESTION = Pattern.compile(
            "(?:(?:降低|调低|调小|减小|关小|调大|调高|放大|增大|加大|开大)(?:音量|声音)"
            + "|(?:音量|声音)(?:调大|调高|调小|调低|放大|增大|加大|减小|降低|开大|关小))"
            + "(?:是什么意思|什么意思|是什么|啥意思|什么)");
    /**
     * Recognizers drop the leading syllable of short commands: "声音大一点" comes back
     * as "生大一点". During an open session, a short utterance that ends in a volume
     * tail is still a volume request. Long sentences are left alone so narration such
     * as "孩子长大一点" is not turned into a speaker change.
     */
    private static boolean clippedVolume(String text, boolean up) {
        if (text == null) return false;
        String t = text.replaceAll("[\\s，。！？、,.!?~～]|吧|呀|啊|嘛|哦|呢", "");
        if (t.isEmpty() || t.length() > 6 || t.endsWith("长大一点")) return false;
        String[] tails = up
                ? new String[]{"大一点", "大点儿", "大点声", "大声点", "响一点", "大点"}
                : new String[]{"小一点", "小点儿", "小点声", "小声点", "小点"};
        for (String tail : tails) if (t.endsWith(tail)) return true;
        return false;
    }
    private static final Pattern TIME = command("(?:现在)?几点(?:钟)?|报一下时间|现在时间|现在的时间|今天几号|今天日期|今天星期几|星期几");
    private static final Pattern BATTERY = command("(?:电池)?(?:还|剩)?(?:有|剩)?(?:多少|几)(?:格)?电(?:量)?|电量(?:多少)?|剩余电量|(?:电池)?(?:需要|要)?充电吗|(?:电池)?在充电吗|(?:电池)?(?:正在)?充电(?:中|吗|了没|了没有)?|充满了吗|充满电了吗|是不是在充电|(?:电池)?电量(?:还)?够(?:吗|用吗)?");
    private static final Pattern WEATHER = command("(?:今天|现在)?(?:的)?天气(?:怎么样|如何|预报)?|(?:今天)?(?:冷不冷|热不热)|会下雨吗|今天下雨吗|天气多少度|(?:现在|今天)?(?:气温|温度)?(?:是多少|有多少|多少|几)度");
    private static final String WEATHER_DAY = "(?:今天|今日|现在|明天|后天|大后天|昨天|前天|(?:下)?(?:周|星期)[一二三四五六日天]|(?:下)?周末|下周|下星期|下个月|[0-9]{4}-[0-9]{2}-[0-9]{2})";
    private static final String WEATHER_RANGE = "(?:(?:未来|最近|接下来|今后)(?:[0-9]{1,3}|[一二两三四五六七八九十百]{1,4})天|(?:未来)?一周)";
    private static final String WEATHER_HOURS = "(?:(?:未来|接下来|今后)(?:的)?(?:2|两|二)(?:个)?小时(?:内)?|(?:2|两|二)(?:个)?小时内)";
    private static final String WEATHER_WHEN = "(?:" + WEATHER_HOURS + "|" + WEATHER_DAY + "(?:到|至)" + WEATHER_DAY
            + "|" + WEATHER_DAY + "(?:起)?(?:" + WEATHER_RANGE + ")?|" + WEATHER_RANGE + ")";
    private static final String WEATHER_SUBJECT = "(?:天气(?:预报)?(?:情况|状况)?(?:怎么样|怎样|如何|好不好|多少度)?"
            + "|(?:气温|温度)(?:(?:是|有)?多少(?:度)?|几度|怎么样|如何)?|多少度|几度|冷不冷|热不热"
            + "|(?:会不会|会|要|有|有没有)?(?:下雨|下雪)|有雨|有雪|有没有雨|有没有雪"
            + "|(?:要不要|需不需要|需要|要|用不用|用)?带(?:雨)?伞)";
    private static final Pattern WEATHER_QUERY = Pattern.compile(
            "^(?:请你|请|麻烦你|麻烦)?"
            + "(?:(?:帮我|给我)?(?:查一下|查查|查询|查|播报一下|播报|报一下|报|播一下|播|念一下|念|读一下|读|看看|看一下|说一下)"
            + "|告诉我|(?:我)?(?:要|想)(?:听|知道|问))?"
            + "(" + WEATHER_WHEN + ")?([一-鿿]{2,20}?)??(" + WEATHER_WHEN + ")?(?:的)?"
            + WEATHER_SUBJECT + "(?:一下|一遍)?(?:[，,]?(?:给我|帮我)?(?:报|播|念|说)(?:一下|一遍))?"
            + "[呀啊吧啦哦呢吗了嘛]*(?:[，,]?(?:谢谢|多谢|拜托了?))?$");
    private boolean weatherModuleEnabled;

    /** Explicit opt-in keeps standalone cached-data consumers compatible. */
    public void setWeatherModuleEnabled(boolean enabled) { weatherModuleEnabled = enabled; }

    /** Bounded grammar; weather keywords inside songs, quotes or negation are not commands. */
    public static String[] weatherIntent(String text) {
        if (text == null || text.length() > 256) return null;
        text = clean(text).replaceAll("[ \\t\\u3000]+", "");
        // One observed ASR duplication, only next to a bounded date + weather noun.
        text = text.replaceAll("((?:今天|明天|后天|大后天|(?:未来|最近|接下来|今后)(?:[0-9]{1,2}|[一二两三四五六七八九十])天))天天气", "$1天气");
        Matcher m = WEATHER_QUERY.matcher(text);
        if (!m.matches() || (m.group(1) != null && m.group(3) != null)) return null;
        String city = m.group(2) == null ? "" : m.group(2);
        if (city.endsWith("的")) city = city.substring(0, city.length() - 1);
        // "明天是什么天气" used to become a lookup for a city named 是什么; strip the
        // interrogative filler instead of treating it as a place.
        city = city.replaceAll("^(?:是|有|会|能|要|该)", "");
        if (city.matches("本地|当地|这里|这儿|什么|啥|怎么样|怎样|怎么|如何|情况|状况|样子|样|多少|几")) city = "";
        if (city.matches("天+")) return null;
        if (city.matches(".*(?:不|别|没|天气|温度|气温|今天|今日|明天|后天|昨天|前天|周|星期|未来|最近|接下来|今后|现在|小时|分钟|起|月|年|故事|播放|歌曲|音乐|唱|查|播报|看看|告诉|说|听|想|提到|叫|问|觉得|希望|如果|因为|出门|之后|以前|正在|空调|水温|体温|烤箱|冰箱|提醒|记得|我|你|他|她|放|一首|一曲).*")) return null;
        String when = m.group(1) != null ? m.group(1) : m.group(3) != null ? m.group(3) : "今天";
        if (when.matches(WEATHER_HOURS)) when = "未来2小时";
        return new String[]{city, when};
    }
    private static final Pattern MOTION = command("(?:向|往|朝)(?:左|右|前|有|又|由|优)(?:边|面)?(?:看|望|转(?:头|一下)?)|(?:左|右)(?:边|面)?(?:转|扭)(?:一下)?头?|(?:把)?头?回(?:正|中)|转过来|头转一下|转头|(?:把)?头(?:向|往|朝)(?:左|右|中)(?:边|面)?(?:转)?|(?:把)?头转(?:向|往|朝)(?:左|右|中)(?:边|面)?|(?:把)?头?转回(?:来|去)|回原位|回到中间|看(?:左边|右边|前面|前边|中间)|看着我|看看(?:左边|右边)");
    private static final String[][] REPLY_TEXT = {
        {"嗨，小哥在呢！今天想聊点什么？", "你好呀，见到你真高兴！", "哈喽，公子小哥来陪你聊会儿。"},
        {"我是公子小哥，一个爱聊天的机器人小哥。", "叫我公子小哥就好，我会陪你聊天、听歌、听故事。"},
        {"嘿嘿，谢谢夸奖，小哥继续努力！", "收到夸奖啦，今天又多了一点干劲！"},
        {"小书包说自己很有学问，因为每天都装着一肚子书！", "铅笔想参加长跑，橡皮说：你跑错了，我可擦不回来！", "小闹钟为什么不赖床？因为它一醒就把大家都叫醒啦！"},
        {"听见你的开心事，小哥也来凑个热闹！", "今天精神不错，咱们聊点有趣的吧。", "这份开心记下来，下次还能回味。"},
        {"慢慢来，一次做好一小步就很棒，小哥给你加油！", "累了就歇一会儿，准备好了再出发。", "不必一下子做到最好，小哥陪你继续试试。"},
        {"不客气呀，能帮到你我就高兴。", "嘿嘿，收到啦，有事再叫小哥！", "谢谢你的谢谢，小哥继续待命！"}
    };
    private int goodbyeCursor;
    private final int[] replyCursor = new int[REPLY_TEXT.length];
    private static final String[] STORY_TITLES = {"龟兔赛跑", "三只小猪", "小红帽", "小马过河", "乌鸦喝水"};
    private static final String[] STORY_FILES = {"stories/story_guitusaipao.mp3", "stories/story_sanzhixiaozhu.mp3",
            "stories/story_xiaohongmao.mp3", "stories/story_xiaomaguoghe.mp3", "stories/story_wuyasheshui.mp3"};
    private static final String STORY_PREFIX = "(?:(?:给我|帮我)?(?:播放|讲|说|来|听|放)|我想听)(?:一个|一段|个|段)?";
    private static final Pattern STORY_GENERIC = command(STORY_PREFIX + "(?:睡前|童话)?故事|故事");
    // "继续讲" re-opens the story that was playing last (bookmark resume); it must
    // be checked before STORY_GENERIC, which would otherwise swallow the word 故事.
    private static final Pattern STORY_CONTINUE = command(
            "(?:接着|继续|再)(?:讲|说)(?:故事|书|上一段)?|(?:上次|上回|刚才|之前)的?故事");
    private static final Pattern STORY_REQUEST = command("(?:给我|帮我)?(?:讲|说)(?:一个|一段|个|段)?(.{1,40}?)|"
            + STORY_PREFIX + "(.{1,40}?)(?:的)?故事");
    private int storyCursor;
    /** Fallback query queued behind a pinned source, e.g. Navi behind B站儿歌. */
    private Decision pendingMediaFallback;

    /** One-shot: the fallback queued behind the query being dispatched. */
    public Decision takeMediaFallback() { Decision d = pendingMediaFallback; pendingMediaFallback = null; return d; }

    /** The packaged story at an index, used after a failed online search. */
    public Decision packagedStory(int index) {
        return index >= 0 && index < STORY_TITLES.length ? storyAt(index, true) : null;
    }
    private static final String MUSIC_PREFIX = "(?:(?:本地|机内|机器内|在线|网上|网上搜|B站|b站|Navi|navi|网易云|QQ音乐|qq音乐)?"
            + "(?:(?:给我|帮我)?(?:播放|播播放|点播|点歌|放|听|唱|来)|我想听)(?:一首|首|点)?)";
    private static final Pattern MUSIC_GENERIC = command(MUSIC_PREFIX + "(?:音乐|歌曲|歌)|音乐|歌曲");
    private static final Pattern MUSIC_REQUEST = command(MUSIC_PREFIX + "(.{1,64}?)");
    private static final Pattern MUSIC_GENRE = Pattern.compile("^(摇滚|儿歌|轻音乐|纯音乐|民谣|爵士|古典|流行|说唱|舞曲|情歌)(?:的)?(?:歌曲|音乐|歌)?$");
    private String[] musicTitles = new String[0];
    private String[] musicFiles = new String[0];
    private int musicCursor;
    // V1 Binder selector; handled by Navidrome, never a title/waterfall search.
    public static final String NAVI_RANDOM_QUERY = "navidrome:@random";
    private boolean naviOnlyMusic;
    /** CoreService opts in; standalone/offline consumers retain local playlists. */
    public void setNaviOnlyMusic(boolean enabled) { naviOnlyMusic = enabled; }
    public boolean naviOnlyMusic() { return naviOnlyMusic; }
    public Decision randomMusic(boolean woke) { return randomMusic(woke, ""); }
    public Decision randomMusic(boolean woke, String exclude) {
        String suffix = exclude != null && exclude.matches("[A-Za-z0-9_-]{1,64}") ? "/" + exclude : "";
        return new Decision("music_query", NAVI_RANDOM_QUERY + suffix, "", 104, woke);
    }

    /** 头部按钮双击：沿用固定本地缓存应答，不走识别、不生成语音。 */
    public Decision touchDouble() {
        return new Decision("wake", "哎呀，别挠我痒痒肉呀，哈哈！", "prompts/touch_double.mp3", 104, true);
    }
    private static final Pattern MUSIC_RANDOM = command(
            "(?:随机|随便)(?:给我|帮我)?(?:播放|放|来|听)(?:一首|首|点)?(?:音乐|歌曲|歌)"
            + "|(?:播放|放|来|听)(?:一首|首|点)?(?:随机|随便)(?:音乐|歌曲|歌)");
    private String weatherCity = "";
    private String weatherDate = "";
    private String weatherSummary = "";

    public LocalRouter() { }

    /** Optional command gate: standalone router consumers retain their old behavior. */
    public interface Extension { Decision route(String text, boolean admitted, boolean woke, long wallMs); }
    private Extension extension;
    public void setExtension(Extension value) { extension = value; }

    /** Optional immutable local data; no network, playback or threads here. */
    public interface Knowledge { Decision lookup(String text, boolean woke); }
    private Knowledge knowledge;
    public void setKnowledge(Knowledge value) { knowledge = value; }

    /** Live charging state for the battery answer; refreshed by CoreService on each turn. */
    private boolean charging;
    public void setCharging(boolean value) { charging = value; }
    public boolean charging() { return charging; }

    public String[] getStoryTitles() {
        return STORY_TITLES.clone();
    }

    /** "你会讲什么故事" must list what actually ships on the device. */
    private static final Pattern STORY_LIST = command("你?(?:都|能|会)?(?:讲|说|有)(?:哪些|什么|哪几个|几个)(?:样的|样的)?故事|有哪些故事|都有什么故事|故事有哪些");
    private Decision storyList(boolean woke) {
        StringBuilder b = new StringBuilder("小哥会讲");
        for (int i = 0; i < STORY_TITLES.length; i++) {
            if (i > 0) b.append(i == STORY_TITLES.length - 1 ? "和" : "、");
            b.append(STORY_TITLES[i]);
        }
        b.append("，想听哪个呀？");
        return new Decision("reply", b.toString(), "", 104, woke);
    }

    /** Caller supplies packaged/user-owned files. An empty list means no songs. */
    /**
     * 追加外部曲库（/sdcard/xiaobai-music）。仍然是同一套校验：安全相对路径、标题 ≤64 字、
     * 上限 32 首、同名去重。这样「导入歌曲」不必重新打包 APK。
     */
    public void appendMusic(String[] titles, String[] localFiles) {
        if (titles == null || localFiles == null || titles.length == 0
                || titles.length != localFiles.length) return;
        java.util.ArrayList<String> t = new java.util.ArrayList<String>();
        java.util.ArrayList<String> f = new java.util.ArrayList<String>();
        for (int i = 0; i < musicTitles.length; i++) { t.add(musicTitles[i]); f.add(musicFiles[i]); }
        for (int i = 0; i < titles.length && t.size() < 32; i++) {
            String title = titles[i];
            String file = localFiles[i];
            if (title == null || title.length() == 0 || title.length() > 64) continue;
            if (file == null || file.length() > 160 || !Decision.safeLocalFile(file)) continue;
            if (t.contains(title)) continue;
            t.add(title);
            f.add(file);
        }
        musicTitles = t.toArray(new String[0]);
        musicFiles = f.toArray(new String[0]);
    }

    public void setMusicTitles(String[] titles, String[] localFiles) {
        if (titles == null && localFiles == null) {
            musicTitles = new String[0];
            musicFiles = new String[0];
            musicCursor = 0;
            return;
        }
        if (titles == null || localFiles == null || titles.length != localFiles.length || titles.length > 32) {
            throw new IllegalArgumentException("music requires matching arrays of at most 32 entries");
        }
        String[] nextTitles = titles.clone();
        String[] nextFiles = localFiles.clone();
        for (int i = 0; i < nextTitles.length; i++) {
            requireText(nextTitles[i], 64, "music title");
            requireText(nextFiles[i], 160, "music file");
            if (!Decision.safeLocalFile(nextFiles[i])) {
                throw new IllegalArgumentException("music file must be a safe relative resource path");
            }
            for (int j = 0; j < i; j++) {
                if (nextTitles[j].equals(nextTitles[i])) throw new IllegalArgumentException("duplicate music title");
            }
        }
        musicTitles = nextTitles;
        musicFiles = nextFiles;
        musicCursor = 0;
    }

    /** Cache data only. Supply neutral facts, not old auto-location/live speech. */
    public void setWeather(String city, String date, String summary) {
        requireText(city, 32, "city");
        requireText(summary, 256, "summary");
        if (date == null || !date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
            throw new IllegalArgumentException("weather date must be yyyy-MM-dd");
        }
        int year = Integer.parseInt(date.substring(0, 4));
        int month = Integer.parseInt(date.substring(5, 7));
        int day = Integer.parseInt(date.substring(8, 10));
        if (year < 1) throw new IllegalArgumentException("invalid weather year");
        GregorianCalendar calendar = new GregorianCalendar();
        calendar.setLenient(false);
        calendar.clear();
        calendar.set(year, month - 1, day);
        calendar.getTimeInMillis();
        if (summary.contains("今天") || summary.contains("今日") || summary.contains("实时")
                || summary.contains("自动定位") || summary.contains("现在") || summary.contains("当前")) {
            throw new IllegalArgumentException("weather summary must be cached facts only");
        }
        weatherCity = city;
        weatherDate = date;
        weatherSummary = summary;
    }

    /** Match closed quote spans before punctuation cleaning, including nesting. */
    private static boolean quotedWake(String raw) {
        String opening = "\"'“‘「『＂＇", closing = "\"'”’」』＂＇";
        char[] ends = new char[raw.length()];
        int[] starts = new int[raw.length()];
        int depth = 0;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (depth > 0 && ch == ends[depth - 1]) {
                int start = starts[--depth];
                if (QUOTED_WAKE_NAME.matcher(raw).region(start + 1, i).find()) return true;
            } else {
                int quote = opening.indexOf(ch);
                if (quote >= 0) {
                    starts[depth] = i;
                    ends[depth++] = closing.charAt(quote);
                }
            }
        }
        return false;
    }

    public Decision route(String raw, boolean active, boolean media, long nowMs, int batteryPercent) {
        // A fallback queued by the previous command is stale once a new one arrives.
        pendingMediaFallback = null;
        if (raw != null && raw.length() > 256) return ignore();
        // Inspect quotes before clean() removes punctuation at the edges.
        if (raw != null && quotedWake(raw)) return ignore();
        String text = clean(raw);
        boolean narrated = NARRATION.matcher(text).matches();
        // Exact prerecorded replies must never become a fresh wake or fallback.
        for (String[] group : REPLY_TEXT) for (String reply : group)
            if (clean(reply).equals(text)) return ignore();
        // People also run the name straight into the request ("公子小哥你好")
        // with no comma. Unwrap only when the remainder is an explicit daily
        // request, so a name inside narration still cannot open a session.
        boolean directWake = false;
        String directName = leadingWake(text);
        if (directName != null && directName.length() < text.length()) {
            String payload = clean(text.substring(directName.length()));
            for (Pattern daily : DAILY)
                if (!payload.isEmpty() && daily.matcher(payload).matches()) {
                    text = payload;
                    narrated = NARRATION.matcher(text).matches();
                    directWake = true;
                    break;
                }
        }
        // Observed local-ASR truncation: admit only this complete identity call.
        // Do not promote 小哥 to a general wake alias or strip quotes first.
        boolean truncatedIdentity = raw != null
                && raw.matches("[\\s]*小哥[，,、\\s]*你是谁[？?！!。．.\\s]*");
        boolean woke = directWake || truncatedIdentity;
        // 只有 ASR 截断的“小哥，你是谁”才改写成完整身份问法；名字+其它日常请求
        // 必须保留原话，否则“小白小白你好/讲个笑话”都会被答成自我介绍。
        if (truncatedIdentity) text = "你是谁";
        Matcher prefix = WAKE_PREFIX.matcher(text);
        while (prefix.find()) {
            text = clean(text.substring(prefix.end()));
            woke = true;
            prefix = WAKE_PREFIX.matcher(text);
        }
        Matcher suffix = WAKE_SUFFIX.matcher(text);
        while (suffix.find()) {
            text = clean(text.substring(0, suffix.start()));
            woke = true;
            suffix = WAKE_SUFFIX.matcher(text);
        }

        // Reject quoted controls without rejecting quoted song/story titles.
        if (raw != null && QUOTED_VOLUME.matcher(raw).find()
                && (VOLUME_UP.matcher(text).matches() || VOLUME_DOWN.matcher(text).matches())) return ignore();

        // A suffix call after an exact identity/curated question is not reported
        // speech (e.g. 什么叫光合作用，公子小哥). Keep all other narration blocked.
        if (narrated && !(woke && (DAILY[1].matcher(text).matches()
                || (knowledge != null && knowledge.lookup(text, true) != null)))) return ignore();
        if (extension != null) {
            Decision extended = extension.route(text, active || woke, woke, nowMs);
            if (extended != null) return extended;
        }
        if (woke && text.isEmpty()) {
            return new Decision("wake", "在呢！小哥听着呢。", "prompts/zaine.mp3", 104, true);
        }
        if (noise(text)) return ignore();
        boolean mediaStop = !STOP_MENTION.matcher(text).matches() && (STOP.matcher(text).matches()
                || (media && MEDIA_STOP_TAIL.matcher(text).matches()));
        // find(), not matches(): the device recognizer prepends junk syllables
        // ("姐姐没有声音大一点"), and the command itself is still the tail.
        boolean softDown = VOLUME_SOFT_DOWN.matcher(text).find();
        if (NEGATED_VOLUME.matcher(text).find())
            return new Decision("reply", "好，那音量先不动。", "", 0, woke);
        if (VOLUME_NARRATED.matcher(text).find() || VOLUME_QUESTION.matcher(text).find())
            return ignore();
        boolean volumeUp = !softDown && (VOLUME_UP.matcher(text).matches() || VOLUME_UP_ANY.matcher(text).find()
                || VOLUME_SOFT_UP.matcher(text).find()
                || ((active || woke || media) && VOLUME_FUZZY_UP.matcher(text).find())
                || ((active || woke || media) && clippedVolume(text, true)));
        boolean volumeDown = VOLUME_DOWN.matcher(text).matches() || VOLUME_DOWN_ANY.matcher(text).find()
                || (!volumeUp && softDown)
                || (!volumeUp && (active || woke || media) && VOLUME_FUZZY_DOWN.matcher(text).find())
                || (!volumeUp && (active || woke || media) && clippedVolume(text, false));
        int volumeTarget = volumeTarget(text);
        boolean volumeSet = volumeTarget >= 0;
        boolean mute = MUTE.matcher(text).matches();
        boolean hush = HUSH.matcher(text).matches();
        boolean unmute = UNMUTE.matcher(text).matches();
        boolean interrupt = media && (mediaStop || PAUSE.matcher(text).matches()
                || RESUME.matcher(text).matches() || NEXT.matcher(text).matches() || PREVIOUS.matcher(text).matches()
                || hush || volumeUp || volumeDown);
        String[] weatherIntent = weatherModuleEnabled ? weatherIntent(text) : null;
        // Volume is reversible and the most frequent adjustment, so it does not
        // require a wake; battery/weather still answer from idle. Time does NOT:
        // a stray "几点" from the TV used to chime the hour out of nowhere
        // (2026-12-16 loop §七 #3), so time needs a wake, an open window, or the
        // KWS keyword path (CoreService.onKeyword stamps the window itself).
        boolean utility = BATTERY.matcher(text).matches()
                || WEATHER.matcher(text).matches() || weatherIntent != null
                || volumeUp || volumeDown || volumeSet || mute || unmute || sleepTimerMinutes(text) > 0;
        if (!active && !woke && !interrupt && !utility) return ignore();
        if (hush) return control("stop", "好，小哥不说了。", woke);
        if (mediaStop) return control("stop", "好，小哥停止播放。", woke);
        int sleepMinutes = sleepTimerMinutes(text);
        if (sleepMinutes > 0)
            return new Decision("sleep_timer", String.valueOf(sleepMinutes),
                    "", 104, woke);
        if (PAUSE.matcher(text).matches()) return control("pause", "好，先暂停。", woke);
        // "继续讲故事" is a story request, not media resume: RESUME would otherwise
        // swallow it and resume whatever music happened to be paused.
        if (STORY_CONTINUE.matcher(text).matches())
            return storyResume((storyCursor + STORY_TITLES.length - 1) % STORY_TITLES.length, woke);
        if (STORY_LIST.matcher(text).matches()) return storyList(woke);
        if (RESUME.matcher(text).matches()) return control("resume", "好，继续播放。", woke);
        if (NEXT.matcher(text).matches()) return control("next", "好，换下一个。", woke);
        if (PREVIOUS.matcher(text).matches()) return control("previous", "好，换上一个。", woke);
        if (volumeSet) return new Decision("volume_set", String.valueOf(volumeTarget),
                "", 102, woke);
        if (mute) return new Decision("mute", "", "", 102, woke);
        if (unmute) return new Decision("unmute", "", "", 102, woke);
        if (volumeUp) return control("volume_up", "好，声音大一点。", woke);
        if (volumeDown) return control("volume_down", "好，声音小一点。", woke);
        if (TIME.matcher(text).matches()) return time(text, nowMs, woke);
        if (BATTERY.matcher(text).matches()) {
            String answer = batteryPercent < 0 || batteryPercent > 100
                    ? "小哥现在不知道电量，等本地电量信息准备好再告诉你。"
                    : "小哥还有百分之" + batteryPercent + "的电量，"
                        + (charging ? "正在充电。" : "现在没有充电。");
            return new Decision("battery", answer, "", 104, woke);
        }
        if (weatherModuleEnabled && (weatherIntent != null || WEATHER.matcher(text).matches()))
            return new Decision("weather_query", text, "", 104, woke);
        if (WEATHER.matcher(text).matches()) return weather(nowMs, woke);
        if (MOTION.matcher(text).matches()) return motion(text, woke);
        if (SLEEP.matcher(text).matches()) {
            String[] goodbye = {"好嘞，小哥先休息，有事再叫我！", "回头见！祝你接下来的时间顺顺利利。", "拜拜，小哥在这里等你回来。"};
            int index = goodbyeCursor++ % goodbye.length;
            return new Decision("daily_sleep", goodbye[index], "daily/goodbye_" + index + ".mp3", 102, woke);
        }
        if (ABILITY.matcher(text).matches()) {
            if (naviOnlyMusic) return new Decision("reply",
                    "小哥会聊天、讲故事、查时间和电量。点歌用你家的音乐库，播完会随机接着放。", "", 104, woke);
            return new Decision("reply", (weatherModuleEnabled
                    ? "小哥会日常聊天、讲本地故事、播放本地和在线歌曲，还能说时间、电量和天气预报，也会表情和转头互动。在线曲源要联网。"
                    : "小哥会日常聊天、讲本地故事、播放本地和在线歌曲，还能说时间、电量和缓存天气，也会表情和转头互动。在线曲源要联网。")
                    + (knowledge == null ? "" : "还能回答一些本地百科问题。"),
                    "", 104, woke);
        }
        for (int i = 0; i < DAILY.length; i++) {
            if (DAILY[i].matcher(text).matches()) return daily(i, woke);
        }
        // After admission and controls, before broad story/music request verbs.
        if (knowledge != null) {
            Decision answer = knowledge.lookup(text, woke);
            if (answer != null) return answer;
        }
        if (naviOnlyMusic && MUSIC_RANDOM.matcher(text).matches()) return randomMusic(woke);
        Decision requested = mediaRequest(text, woke);
        if (requested != null) return requested;
        Decision story = story(text, woke);
        if (story != null) return story;
        Decision music = music(text, woke);
        if (music != null) return music;
        // 待机状态下，若用户说的话未能匹配任何指令，保持安静忽略，不报“小哥这句还没听懂”。
        // 但这句话带了唤醒词（woke）时必须继续：喊了名字就是明确要对话，交给云端接管。
        if (!active && !woke) return ignore();
        // 放歌时麦克风会收到自己的歌声/和声；没有唤醒词的零散识别不能打断播放，
        // 否则一首歌会被“没听懂”的兜底回复反复掐断。
        if (media && !woke) return ignore();
        return woke ? UNKNOWN_REPLY_WOKE : UNKNOWN_REPLY;
    }

    // Identity distinguishes fallback from ordinary replies without a new wire kind.
    private static final Decision UNKNOWN_REPLY = new Decision("reply",
            "小哥这句还没听懂。可以试试“播放虫儿飞”“讲小红帽”“深圳天气”或者“现在几点”。",
            "", 120, false);
    /** 同一条兜底，但带 wake=true：本轮由唤醒词发起，可以开启对话窗口。 */
    private static final Decision UNKNOWN_REPLY_WOKE = new Decision("reply",
            "小哥这句还没听懂。可以试试“播放虫儿飞”“讲小红帽”“深圳天气”或者“现在几点”。",
            "", 120, true);
    static boolean isUnknownReply(Decision decision) {
        return decision == UNKNOWN_REPLY || decision == UNKNOWN_REPLY_WOKE;
    }

    private static String clean(String value) {
        return value == null ? "" : EDGES.matcher(value.trim()).replaceAll("");
    }

    private static boolean noise(String value) {
        // 应答词/口水词不算问题：窗口内听到“好”“行”不能触发云端闲聊。
        return value.isEmpty() || "嗯".equals(value) || "我".equals(value) || "啊".equals(value)
                || "好".equals(value) || "好的".equals(value) || "行".equals(value)
                || "对".equals(value) || "哦".equals(value) || "嗯嗯".equals(value);
    }

    /** Only explicitly supported robot names, never arbitrary name substrings. */
    static boolean nameOnly(String value) {
        return clean(value).matches(WAKE_NAME);
    }

    /**
     * 连续两次唤醒（“播放小白小白虫儿飞”）时，第二次唤醒词会留在歌名/故事名里，
     * Navidrome 精确匹配必然查不到。只剥多字唤醒名，保留“小白兔”这类正常标题。
     */
    static String stripInnerWake(String value) {
        if (value == null) return "";
        String v = value;
        String[] names = {"公子小哥哥", "公子小哥儿", "公子小白", "小白小白", "白小白", "小白白", "公子小哥", "公子小歌"};
        for (String n : names) v = v.replace(n, "");
        return clean(v);
    }

    private static Pattern command(String body) {
        // Colloquial request markers are stripped before the anchored body is tried.
        // Without this, "帮我看看电池在充电吗" or "能不能向右转头" never reached the
        // intent body at all and fell through to the "没听懂" fallback.
        return Pattern.compile("^(?:请你|请|麻烦你|麻烦|帮我看看|帮我查查|帮我查一下|帮我查|给我看看|给我查查|帮我|给我|我想|我要|能不能|可不可以|可以|你可以|你帮我|你帮我看看|帮忙|看看|看一下)?"
                + "(?:" + body + ")[呀啊吧啦哦呢吗了]*$");
    }

    private Decision daily(int group, boolean woke) {
        int index = replyCursor[group];
        replyCursor[group] = (index + 1) % REPLY_TEXT[group].length;
        // One face per conversational intent, per the shared emotion table:
        // greeting/thanks smile, praise is a proud face, a joke is the playful one,
        // comfort is the sad one; everything else stays neutral.
        int face;
        switch (group) {
            case 0: case 6: face = 101; break;   // 你好 / 谢谢
            case 2: face = 135; break;           // 你真棒
            case 3: face = 137; break;           // 讲个笑话
            case 5: face = 121; break;           // 安慰
            default: face = 104; break;
        }
        return new Decision("daily_text", REPLY_TEXT[group][index], "daily/reply_" + group + "_" + index + ".mp3", face, woke);
    }

    private static Decision ignore() {
        return new Decision("ignore", "", "", 0, false);
    }

    private static Decision control(String kind, String text, boolean woke) {
        return new Decision(kind, text, "", 0, woke);
    }

    // Parse only admitted, bounded commands. Selectors are carried through the existing
    // keyword Binder argument as "source:keyword"; titles themselves retain their case.
    private static final Pattern MEDIA_SELECTOR = Pattern.compile(
            "^(?:(?:用|在|从)\\s*)?(navidrome|navi|bilibili|bili|B站|哔哩哔哩|网易云音乐|网易云|网易|netease|QQ音乐|qqmusic)"
            + "(?=$|\\s|的|里|上|播放|搜索|搜|查找|找|放|听|讲|说|来)(?:里面|里|上)?(?:的)?\\s*",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern MEDIA_LOCATION = Pattern.compile("^(在线|网上|联网|本地|离线)(?:的)?\\s*");
    private static final Pattern MEDIA_VERB = Pattern.compile(
            "^(?:(?:给我|帮我)?(?:播放|播播放|点播|点歌|搜索|搜|查找|找|放|听|唱|讲|说|来)|我想听|我要听)"
            + "(?:一下)?(?:一个|一段|一首|个|段|首|点)?\\s*");
    private static final String STORY_CATEGORY = "(?:(?:儿童|睡前|童话|成语|寓言|神话)?故事|童话|寓言|神话)";

    private static String sourceId(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.equals("navidrome") || n.equals("navi")) return "navidrome";
        if (n.equals("bilibili") || n.equals("bili") || n.equals("b站") || n.equals("哔哩哔哩")) return "bilibili";
        if (n.equals("qqmusic") || n.equals("qq音乐")) return "qqmusic";
        return "netease";
    }

    private Decision mediaRequest(String text, boolean woke) {
        String rest = text.replaceFirst("^(?:请你|请|麻烦你)\\s*", "");
        String selector = "";
        boolean verb = false, narration = false;
        // Consume selectors only at command boundaries, never inside titles. "Online"
        // may qualify a named provider; contradictory providers/locality need clarification.
        boolean locality = false;
        for (int pass = 0; pass < 4; pass++) {
            Matcher source = MEDIA_SELECTOR.matcher(rest);
            Matcher location = MEDIA_LOCATION.matcher(rest);
            if (source.find()) {
                if (!selector.isEmpty() && !selector.equals("online")) return conflictingSource(woke);
                selector = sourceId(source.group(1));
                rest = rest.substring(source.end());
                continue;
            }
            if (location.find()) {
                boolean local = location.group(1).matches("本地|离线");
                if (locality || (local && !selector.isEmpty())) return conflictingSource(woke);
                locality = true;
                if (selector.isEmpty()) selector = local ? "local" : "online";
                rest = rest.substring(location.end());
                continue;
            }
            Matcher action = MEDIA_VERB.matcher(rest);
            if (!verb && action.find()) {
                verb = true;
                narration = action.group().contains("讲") || action.group().contains("说");
                rest = rest.substring(action.end());
                continue;
            }
            break;
        }
        // Match packaged titles before stripping spoken particles.
        int named = -1;
        for (int i = 0; i < STORY_TITLES.length; i++) {
            if (command(Pattern.quote(STORY_TITLES[i]) + "(?:的)?(?:" + STORY_CATEGORY + ")?").matcher(rest).matches()) {
                named = i; break;
            }
        }
        String wanted = rest.replaceFirst("[呀啊吧啦哦呢吗了]*$", "").trim();
        boolean category = wanted.matches(STORY_CATEGORY);
        boolean story = named >= 0 || category || narration
                || wanted.matches(".{1,40}(?:的)?" + STORY_CATEGORY)
                || wanted.matches("(?:儿童|睡前|童话|成语|寓言|神话)?故事.{1,40}");
        if (!verb && !category && named < 0) return null;
        if (wanted.contains("笑话") || wanted.contains("段子")) return null;
        if (wanted.length() > 64) return null;
        if (story) {
            // A named packaged title stays local: the user asked for content that is
            // already on the device, and it is the only path that works offline.
            if (named >= 0 && (selector.isEmpty() || selector.equals("local"))) return storyAt(named, woke);
            if (selector.equals("local")) {
                if (category) return storyAt(storyCursor, woke);
                return new Decision("reply", "小哥本地没有这个故事，可以试试小红帽或三只小猪。", "", 120, woke);
            }
            String query;
            if (category) query = wanted.matches("故事|童话") ? "儿童故事" : wanted;
            else {
                String title = named >= 0 ? STORY_TITLES[named] : wanted
                        .replaceFirst("^" + STORY_CATEGORY, "")
                        .replaceFirst("(?:的)?" + STORY_CATEGORY + "$", "").trim();
                if (title.isEmpty()) return null;
                query = title + " 儿童故事";
            }
            // Generic requests search the internet first; the next packaged story is
            // queued behind the query so a failed search still ends with a story.
            if (selector.isEmpty()) pendingMediaFallback = packagedStory(storyCursor);
            return new Decision("story_query", (selector.isEmpty() ? "online:" : selector + ":") + query, "", 104, woke);
        }
        if (!verb) return null;
        if (naviOnlyMusic) {
            if (wanted.isEmpty() && selector.isEmpty()) {
                return woke ? new Decision("wake", "在呢！小哥听着呢。", "prompts/zaine.mp3", 104, true) : null;
            }
            // Preserve packaged names ending in a spoken particle (e.g. 哈喽).
            String namedTitle = "";
            for (String title : musicTitles)
                if (title.length() > namedTitle.length() && command(Pattern.quote(title)).matcher(rest).matches())
                    namedTitle = title;
            String target = namedTitle.isEmpty() ? wanted : namedTitle;
            // 双唤醒（“播放小白小白虫儿飞”）残留的第二个唤醒词会让标题精确匹配必然失败。
            target = stripInnerWake(target);
            // Only an explicit offline/device request may select a file on the robot.
            if ("local".equals(selector)) {
                Decision local = localNamedMusic(target, woke);
                if (local != null) return local;
            }
            // Named providers remain explicit; ordinary music never enters the public waterfall.
            boolean generic = target.isEmpty() || target.matches("音乐|歌曲|歌|随机(?:音乐|歌曲|歌)?|随便(?:音乐|歌曲|歌)?");
            if ("online".equals(selector)) return naviMusic(target, woke);
            if ("navidrome".equals(selector) && generic) return randomMusic(woke);
            if (!selector.isEmpty()) return new Decision("music_query", selector + ":" + target, "", 104, woke);
            return naviMusic(target, woke);
        }
        if (selector.isEmpty()) return null;
        if (wanted.isEmpty()) wanted = "热门歌曲";
        if (selector.equals("local")) {
            Decision local = music("播放" + wanted, woke);
            return local != null && "music".equals(local.kind) ? local : missingMusic(wanted, woke);
        }
        return new Decision("music_query", selector + ":" + wanted, "", 104, woke);
    }

    private static Decision conflictingSource(boolean woke) {
        return new Decision("reply", "请一次指定一个曲源，或者选择本地、在线播放。", "", 120, woke);
    }

    private Decision motion(String text, boolean woke) {
        // ASR routinely turns 右 into 有/又/由; only trust the homophone when it sits in
        // the direction slot (向/往/朝 + X + 转/看/望), so ordinary 有 never steers the head.
        boolean right = text.contains("右")
                || text.matches(".*(?:向|往|朝)(?:有|又|由|优)(?:边|面)?(?:转|看|望|头).*");
        if (text.contains("左")) return new Decision("motion_left", "好嘞，我向左转啦！", "", 137, woke);
        if (right) return new Decision("motion_right", "好，我向右转啦！", "", 137, woke);
        if (text.matches(".*(?:回正|回中|中间|中位|回来|复位|正中间|转过来|头转一下|看着我|朝我).*"))
            return new Decision("motion_center", "好，我回正啦。", "", 104, woke);
        // The sentence looked like a turn request but no usable direction survived ASR.
        // Never answer "already centred" here: that reported an action that never happened.
        return new Decision("reply", "你想让我往左还是往右转呀？", "", 120, woke);
    }
    private Decision story(String text, boolean woke) {
        if (STORY_CONTINUE.matcher(text).matches())
            return storyResume((storyCursor + STORY_TITLES.length - 1) % STORY_TITLES.length, woke);
        for (int i = 0; i < STORY_TITLES.length; i++) {
            Pattern named = command("(?:" + STORY_PREFIX + ")?"
                    + Pattern.quote(STORY_TITLES[i]) + "(?:的)?(?:故事)?");
            if (named.matcher(text).matches()) return storyAt(i, woke);
        }
        if (STORY_GENERIC.matcher(text).matches()) {
            return storyAt(storyCursor, woke);
        }
        if (STORY_REQUEST.matcher(text).matches()) {
            // “讲个笑话”也长得像讲故事：先排除，交给上面的笑话意图。
            if (text.contains("笑话") || text.contains("段子")) return null;
            return new Decision("reply", "小哥本地没有“" + text + "”这个故事。现在有龟兔赛跑、三只小猪、小红帽、小马过河和乌鸦喝水。",
                    "", 120, woke);
        }
        return null;
    }

    private Decision storyAt(int index, boolean woke) {
        storyCursor = (index + 1) % STORY_TITLES.length;
        return new Decision("story", "好呀，小哥给你讲“" + STORY_TITLES[index] + "”。",
                STORY_FILES[index], 104, woke);
    }

    /** Continue the previous story from its saved position instead of restarting it. */
    private Decision storyResume(int index, boolean woke) {
        storyCursor = (index + 1) % STORY_TITLES.length;
        return new Decision("story_resume", "好呀，接着讲“" + STORY_TITLES[index] + "”。",
                STORY_FILES[index], 104, woke);
    }

    /** Sleep-timer wording ("30分钟后停止播放"); 0 means "not a timer request". */
    static int sleepTimerMinutes(String text) {
        if (text == null) return 0;
        Matcher m = SLEEP_TIMER.matcher(text);
        if (!m.find()) return 0;
        int minutes = cnNumber(m.group(1));
        return minutes >= 1 && minutes <= 720 ? minutes : 0;
    }
    /** 1..3 char Chinese/Arabic numeral ("十" "二十三" "15"); -1 when unparseable. */
    static int cnNumber(String raw) {
        if (raw == null || raw.length() == 0) return -1;
        if (raw.matches("[0-9]{1,3}")) {
            try { return Integer.parseInt(raw); } catch (NumberFormatException ignored) { return -1; }
        }
        // Keep LocalRouter free of StewardCommand so host harnesses that compile
        // only the router still build; same 1..3 digit Chinese numerals.
        String digits = "零一二三四五六七八九";
        String s = raw.replace('两', '二').replace('〇', '零');
        if (s.equals("十")) return 10;
        if (s.length() == 1) { int v = digits.indexOf(s.charAt(0)); return v < 0 ? -1 : v; }
        if (s.matches("[一二三四五六七八九]?十[一二三四五六七八九]?")) {
            int p = s.indexOf('十');
            return (p == 0 ? 1 : digits.indexOf(s.charAt(0))) * 10
                    + (p == s.length() - 1 ? 0 : digits.indexOf(s.charAt(p + 1)));
        }
        return -1;
    }
    /** Absolute volume wording; -1 means "not an absolute request". Levels are 1..15. */
    private static int volumeTarget(String text) {
        if (VOLUME_MAX.matcher(text).matches() || VOLUME_MAX.matcher(text).find()) return 15;
        if (VOLUME_MIN.matcher(text).matches() || VOLUME_MIN.matcher(text).find()) return 3;
        Matcher m = VOLUME_SET.matcher(text);
        // The digit must belong to the volume phrase itself: find() on "音量一条小了"
        // used to read the stray 一 as "set volume to 1" and slam the speaker to the floor.
        if (!m.matches()) return -1;
        String raw = m.group(1);
        if (raw == null) return -1;
        if (raw.length() > 0 && raw.charAt(0) >= '0' && raw.charAt(0) <= '9') {
            try { return Math.min(15, Math.max(1, Integer.parseInt(raw))); }
            catch (NumberFormatException ignored) { return -1; }
        }
        String[] words = {"一","二","三","四","五","六","七","八","九","十","十一","十二","十三","十四","十五"};
        for (int i = 0; i < words.length; i++) if (words[i].equals(raw)) return i + 1;
        return -1;
    }
    public Decision adjacent(String kind, int direction, boolean woke) {
        if ("story".equals(kind)) return storyAt(direction < 0 ? (storyCursor + STORY_TITLES.length - 2) % STORY_TITLES.length : storyCursor, woke);
        if (naviOnlyMusic) return randomMusic(woke);
        if (musicTitles.length == 0) return missingMusic("歌曲", woke);
        return musicAt(direction < 0 ? (musicCursor + musicTitles.length - 2) % musicTitles.length : musicCursor, woke);
    }

    private Decision music(String text, boolean woke) {
        if (MUSIC_GENERIC.matcher(text).matches()) {
            if (naviOnlyMusic) return randomMusic(woke);
            if (musicTitles.length == 0) return missingMusic("歌曲", woke);
            return musicAt(musicCursor, woke);
        }
        // Match registered titles before treating their final characters as particles.
        // Prefer the longest complete title when two catalog names share a prefix.
        int namedIndex = -1;
        for (int i = 0; i < musicTitles.length; i++) {
            if (command(MUSIC_PREFIX + Pattern.quote(musicTitles[i])).matcher(text).matches()
                    && (namedIndex < 0 || musicTitles[i].length() > musicTitles[namedIndex].length())) {
                namedIndex = i;
            }
        }
        if (namedIndex >= 0) return naviOnlyMusic ? naviMusic(musicTitles[namedIndex], woke) : musicAt(namedIndex, woke);
        // Recognition routinely loses the verb: "放首歌" can arrive as "首歌". Asking
        // about a song ("这首歌叫什么") is the case that must stay a question.
        // Must run AFTER the explicit request parse: "点歌虫儿飞" contains 歌 but names a title.
        Matcher request = MUSIC_REQUEST.matcher(text);
        if (!request.matches()) {
            if (naviOnlyMusic && (text.contains("歌") || text.contains("音乐"))
                    && !text.contains("什么") && !text.contains("吗")) return randomMusic(woke);
            return null;
        }
        String wanted = request.group(1);
        // 只叫名字（“播放公子小哥”）要应答，不能当歌名；双唤醒的第二个名字必须剥掉。
        if (nameOnly(wanted)) return new Decision("wake", "在呢！小哥听着呢。", "prompts/zaine.mp3", 104, true);
        wanted = stripInnerWake(wanted);
        if (wanted.isEmpty()) return music("播放音乐", woke);
        if (naviOnlyMusic) return naviMusic(wanted, woke);
        Matcher genre = MUSIC_GENRE.matcher(wanted);
        if (genre.matches()) {
            String tag = genre.group(1);
            for (int offset = 0; offset < musicTitles.length; offset++) {
                int index = (musicCursor + offset) % musicTitles.length;
                if (musicTitles[index].contains(tag)) {
                    return musicAt(index, woke);
                }
            }
            return missingMusic(wanted, woke);
        }
        // A mis-heard robot name ("播放报纸小哥") must never become a song search.
        if (nameOnly(wanted)) return new Decision("wake", "在呢！小哥听着呢。", "prompts/zaine.mp3", 104, true);
        return new Decision("music_query", wanted, "", 104, woke);
    }

    /** Owner's LAN library. Never send a missing title to public music providers. */
    private Decision naviMusic(String wanted, boolean woke) {
        if (nameOnly(wanted)) return new Decision("wake", "在呢！小哥听着呢。", "prompts/zaine.mp3", 104, true);
        if (wanted.isEmpty() || wanted.matches("音乐|歌曲|歌|随机(?:音乐|歌曲|歌)?|随便(?:音乐|歌曲|歌)?"))
            return randomMusic(woke);
        // The home library has no children's genre/playlist; the exact title 儿歌 is a pop song.
        if (wanted.matches("儿歌|童谣|儿童歌曲")) wanted = "虫儿飞（儿童合唱版）";
        // 机内预置儿歌（两只老虎/小星星）优先本地播放：Navidrome 查不到，用户已选定离线曲库。
        Decision packaged = localNamedMusic(wanted, woke);
        if (packaged != null) return packaged;
        return new Decision("music_query", "navidrome:" + wanted, "", 104, woke);
    }

    /** 本地曲库按名字命中（含导入的外部曲库），命中才返回，避免抢在线点歌。 */
    private Decision localNamedMusic(String wanted, boolean woke) {
        if (wanted == null || wanted.length() < 2) return null;
        for (int i = 0; i < musicTitles.length; i++) {
            String title = musicTitles[i];
            if (title.length() >= 2 && (title.equals(wanted) || title.contains(wanted) || wanted.contains(title)))
                return musicAt(i, woke);
        }
        return null;
    }

    private Decision musicAt(int index, boolean woke) {
        musicCursor = (index + 1) % musicTitles.length;
        return new Decision("music", "好，小哥播放本地歌曲“" + musicTitles[index] + "”。",
                musicFiles[index], 104, woke);
    }

    private static Decision missingMusic(String wanted, boolean woke) {
        return new Decision("reply", "小哥本地没有“" + wanted + "”。要先放入你自己的本地歌曲，不会联网找歌哦。",
                "", 120, woke);
    }

    private static Decision time(String request, long nowMs, boolean woke) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(nowMs);
        String answer;
        if (request.contains("星期")) {
            String[] days = {"日", "一", "二", "三", "四", "五", "六"};
            answer = "今天是星期" + days[calendar.get(Calendar.DAY_OF_WEEK) - 1] + "呀。";
        } else if (request.contains("几号") || request.contains("日期")) {
            answer = "今天是" + calendar.get(Calendar.YEAR) + "年" + (calendar.get(Calendar.MONTH) + 1)
                    + "月" + calendar.get(Calendar.DAY_OF_MONTH) + "日呀。";
        } else {
            int minute = calendar.get(Calendar.MINUTE);
            answer = "小哥看了下本地时间，现在是" + calendar.get(Calendar.HOUR_OF_DAY) + "点"
                    + (minute == 0 ? "整" : minute + "分") + "。";
        }
        return new Decision("time", answer, "", 104, woke);
    }

    private static void requireText(String value, int max, String field) {
        if (value == null || value.isEmpty() || value.length() > max || !value.equals(value.trim())) {
            throw new IllegalArgumentException("invalid " + field);
        }
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) throw new IllegalArgumentException("invalid " + field);
        }
    }

    private Decision weather(long nowMs, boolean woke) {
        if (weatherDate.isEmpty()) {
            return new Decision("weather", "小哥还没有离线天气信息，不能猜天气哦。", "", 104, woke);
        }
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(nowMs);
        String date = String.format(Locale.US, "%04d-%02d-%02d", calendar.get(Calendar.YEAR),
                calendar.get(Calendar.MONTH) + 1, calendar.get(Calendar.DAY_OF_MONTH));
        String disclaimer = weatherDate.equals(date) ? "这是本地缓存，不是实时天气。"
                : "这是" + Integer.parseInt(weatherDate.substring(5, 7)) + "月"
                + Integer.parseInt(weatherDate.substring(8, 10)) + "日缓存，不是实时天气。";
        return new Decision("weather", "小哥这里有" + weatherCity + " " + weatherDate + "的缓存："
                + weatherSummary + "。" + disclaimer, "", 104, woke);
    }
}
