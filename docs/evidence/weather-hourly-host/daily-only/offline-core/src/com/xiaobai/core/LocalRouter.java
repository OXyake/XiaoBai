package com.xiaobai.core;

import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.Matcher;

/** Data-only offline routing; use one owner thread. Supplied files must exist. */
public final class LocalRouter {
    private static final Pattern EDGES = Pattern.compile("^[\\s\\p{P}]+|[\\s\\p{P}]+$");
    private static final String WAKE_NAME = "(?:公子小哥哥|公子小哥|公子小歌)";
    // A spoken particle can also begin a payload (for example, 哈喽).
    private static final String CALL_TAIL = "(?:[呀啊呢吧哦啦呐\\s\\p{P}]|哈(?!喽))*";
    private static final Pattern WAKE_PREFIX = Pattern.compile(
            "^(?:(?:喂|哎|诶|嗯|啊|那个|请)[\\s\\p{P}]*)*" + WAKE_NAME + CALL_TAIL);
    private static final Pattern WAKE_SUFFIX = Pattern.compile(WAKE_NAME + CALL_TAIL + "$");

    private static final Pattern[] DAILY = {
        command("你好|嗨|哈喽|早上好|中午好|下午好|晚上好|早啊|在吗|在不在|打个招呼"),
        command("你是谁|你?叫什么名字|你?叫什么|你叫啥|介绍一下自己|你的名字|你是什么"),
        command("你?(?:真|好|太|很)?(?:棒|聪明|可爱|乖|厉害|能干)|太厉害了|我?喜欢你|夸夸你|干得漂亮"),
        command("(?:讲|来|说)(?:个|一个)?(?:笑话|段子)|逗我开心|开心一下|无聊|我好无聊"),
        command("你(?:今天)?心情怎么样|你(?:今天)?开心吗|我(?:今天)?(?:很|好|真|特别|非常)?(?:开心|高兴)"),
        command("我(?:今天)?(?:很|好|真|有点|特别|非常)?(?:难过|不开心|伤心|孤独|委屈)|安慰我(?:一下)?|我心情不好"),
        command("谢谢(?:你|小哥)?|多谢(?:你|小哥)?|辛苦了")
    };
    private static final Pattern SLEEP = command("(?:去)?(?:睡觉|休息)|我要睡觉了|睡吧|休眠|晚安|再见|拜拜|不聊了|退下|跪安");
    private static final Pattern ABILITY = command("你?(?:能|会)做什么|你会什么|有什么功能|功能有哪些|会干嘛");
    private static final String MEDIA_NAME = "(?:音乐|歌曲|歌|故事)";
    private static final String STOP_ACTION = "(?:停止(?:播放)?|停下|关掉)";
    private static final String PAUSE_ACTION = "(?:先)?(?:暂停(?:播放|一下)?|停一下|停一会儿)";
    private static final String RESUME_ACTION = "(?:继续(?:播放|放|讲|听)?|恢复播放|接着(?:播放|放|讲|听))";
    private static final Pattern STOP = command(STOP_ACTION + MEDIA_NAME + "?|" + MEDIA_NAME + STOP_ACTION
            + "|闭嘴|安静|别吵|别说了|关掉播放|我?(?:别|不要|不许|不想|不用|不再)(?:再)?(?:播放|放|播|唱|听|讲|说)(?:.{0,60})");
    private static final Pattern PAUSE = command(PAUSE_ACTION + MEDIA_NAME + "?|" + MEDIA_NAME + PAUSE_ACTION);
    private static final Pattern RESUME = command(RESUME_ACTION + MEDIA_NAME + "?|" + MEDIA_NAME + RESUME_ACTION);
    private static final Pattern PREVIOUS = command("上一首|上一曲|上一个|前一首|前一个");
    private static final Pattern NARRATION = Pattern.compile("(?:.*(?:主角叫|名字叫|名叫|叫作)|(?:公子小哥哥|公子小哥|公子小歌)(?:在故事|在电视|是故事|昨天|曾经|正在).*)");
    private static final Pattern NEXT = command("下一首|下一曲|下一个|换一首|换一个|切歌");
    private static final Pattern VOLUME_UP = command("大声一点|音量大一点|调大音量|声音调大一点|音量调大|大点声");
    private static final Pattern VOLUME_DOWN = command("小声一点|音量小一点|调小音量|声音调小一点|音量调小|小点声");
    private static final Pattern TIME = command("(?:现在)?几点(?:钟)?|报一下时间|现在时间|现在的时间|今天几号|今天日期|今天星期几|星期几");
    private static final Pattern BATTERY = command("还有多少电|电量(?:多少)?|剩余电量|还剩多少电|需要充电吗|要充电吗");
    private static final Pattern WEATHER = command("(?:今天|现在)?(?:的)?天气(?:怎么样|如何|预报)?|(?:今天)?(?:冷不冷|热不热)|会下雨吗|今天下雨吗|天气多少度");
    private static final String WEATHER_DAY = "(?:今天|今日|现在|明天|后天|大后天|昨天|前天|(?:下)?(?:周|星期)[一二三四五六日天]|(?:下)?周末|下周|下星期|下个月|[0-9]{4}-[0-9]{2}-[0-9]{2})";
    private static final String WEATHER_RANGE = "(?:(?:未来|最近|接下来|今后)(?:[0-9]{1,3}|[一二两三四五六七八九十百]{1,4})天|(?:未来)?一周)";
    private static final String WEATHER_WHEN = "(?:" + WEATHER_DAY + "(?:到|至)" + WEATHER_DAY
            + "|" + WEATHER_DAY + "(?:起)?(?:" + WEATHER_RANGE + ")?|" + WEATHER_RANGE + ")";
    private static final String WEATHER_SUBJECT = "(?:天气(?:预报)?(?:怎么样|怎样|如何|好不好|多少度)?"
            + "|(?:气温|温度)(?:(?:是|有)?多少(?:度)?|几度|怎么样|如何)?|多少度|几度|冷不冷|热不热"
            + "|(?:会不会|会|要|有|有没有)?(?:下雨|下雪)|有雨|有雪|有没有雨|有没有雪"
            + "|(?:要不要|需不需要|需要|要|用不用|用)?带(?:雨)?伞)";
    private static final Pattern WEATHER_QUERY = Pattern.compile(
            "^(?:请你|请|麻烦你|麻烦)?(?:(?:帮我|给我)?(?:查一下|查查|查询|查|播报一下|播报|报一下|看看|看一下)|告诉我)?"
            + "(" + WEATHER_WHEN + ")?([一-鿿]{2,20}?)??(" + WEATHER_WHEN + ")?(?:的)?"
            + WEATHER_SUBJECT + "[呀啊吧啦哦呢吗了嘛]*$");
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
        if (city.matches("本地|当地|这里|这儿")) city = "";
        if (city.matches("天+")) return null;
        if (city.matches(".*(?:不|别|没|天气|温度|气温|今天|今日|明天|后天|昨天|前天|周|星期|未来|最近|接下来|今后|现在|小时|分钟|起|月|年|故事|播放|歌曲|音乐|唱|查|播报|看看|告诉|说|听|想|提到|叫|问|觉得|希望|如果|因为|出门|之后|以前|正在|空调|水温|体温|烤箱|冰箱|提醒|记得|我|你|他|她|放|一首|一曲).*")) return null;
        String when = m.group(1) != null ? m.group(1) : m.group(3) != null ? m.group(3) : "今天";
        return new String[]{city, when};
    }
    private static final Pattern MOTION = command("向(?:左|右|前)看|往(?:左|右)看|(?:左|右)转|回正|转过来|头转一下|转头|看(?:左边|右边|前面|前边|中间)|看着我|看看(?:左边|右边)");
    private static final String[][] REPLY_TEXT = {
        {"你好呀！小哥在呢，今天有什么开心事跟我说说？", "嗨！随时待命，今天有什么吩咐尽管说！", "哈喽哈喽！看到你真高兴，快来跟我聊会儿天吧！"},
        {"我是公子小哥，家里最聪明、最帅气的智能陪伴机器人！", "我是公子小哥呀，离线也能陪你聊几句、讲故事。"},
        {"哎呀，低调低调！小哥我会的还多着呢，多夸夸我，我更卖力！", "听到你的夸奖，小哥心里乐开了花，以后一定好好为你服务！"},
        {"有一天小鸭子在排队，它想跟前面的鸭子对齐，就说：对齐鸭，对齐鸭，你咋不对齐鸭！哈哈！", "一块三分熟的牛排和一块五分熟的牛排在街上相遇，为什么没有打招呼？因为它们不熟呀！", "有一天橡皮糖在街上散步，走着走着突然喊：哎呀，我脚软了！"},
        {"能陪你聊聊天，小哥就很开心呀！", "小哥今天精神满满，也想听听你的开心事。", "你开心，小哥也跟着开心！"},
        {"小哥在呢。难过的时候不用硬撑，慢慢说，我陪着你。", "先放松一下，慢慢呼吸。小哥陪你坐一会儿。", "给你一个小小的拥抱。要不要听个故事缓一缓？"},
        {"不客气呀，有事再叫小哥。", "嘿嘿，能帮到你就好！", "收到你的谢谢啦，小哥心里暖暖的。"}
    };
    private static final String[][] REPLY_FILE = {
        {"prompts/greet_1.mp3", "prompts/greet_2.mp3", "prompts/greet_3.mp3"},
        {"prompts/identity_1.mp3", ""},
        {"prompts/praise_1.mp3", "prompts/praise_2.mp3"},
        {"prompts/joke_1.mp3", "prompts/joke_2.mp3", "prompts/joke_3.mp3"},
        {"", "", ""}, {"", "", ""}, {"", "", ""}
    };
    private final int[] replyCursor = new int[REPLY_TEXT.length];
    private static final String[] STORY_TITLES = {"龟兔赛跑", "三只小猪", "小红帽", "小马过河", "乌鸦喝水"};
    private static final String[] STORY_FILES = {"stories/story_guitusaipao.mp3", "stories/story_sanzhixiaozhu.mp3",
            "stories/story_xiaohongmao.mp3", "stories/story_xiaomaguoghe.mp3", "stories/story_wuyasheshui.mp3"};
    private static final String STORY_PREFIX = "(?:(?:给我|帮我)?(?:播放|讲|说|来|听|放)|我想听)(?:一个|一段|个|段)?";
    private static final Pattern STORY_GENERIC = command(STORY_PREFIX + "(?:睡前|童话)?故事|故事");
    private static final Pattern STORY_REQUEST = command("(?:给我|帮我)?(?:讲|说)(?:一个|一段|个|段)?(.{1,40}?)|"
            + STORY_PREFIX + "(.{1,40}?)(?:的)?故事");
    private int storyCursor;
    private static final String MUSIC_PREFIX = "(?:(?:给我|帮我)?(?:播放|播播放|放|听|唱|来)|我想听)(?:一首|首|点)?";
    private static final Pattern MUSIC_GENERIC = command(MUSIC_PREFIX + "(?:音乐|歌曲|歌)|音乐|歌曲");
    private static final Pattern MUSIC_REQUEST = command(MUSIC_PREFIX + "(.{1,64}?)");
    private static final Pattern MUSIC_GENRE = Pattern.compile("^(摇滚|儿歌|轻音乐|纯音乐|民谣|爵士|古典|流行|说唱|舞曲|情歌)(?:的)?(?:歌曲|音乐|歌)?$");
    private String[] musicTitles = new String[0];
    private String[] musicFiles = new String[0];
    private int musicCursor;
    private String weatherCity = "";
    private String weatherDate = "";
    private String weatherSummary = "";

    public LocalRouter() { }

    /** Optional immutable local data; no network, playback or threads here. */
    public interface Knowledge { Decision lookup(String text, boolean woke); }
    private Knowledge knowledge;
    public void setKnowledge(Knowledge value) { knowledge = value; }

    public String[] getStoryTitles() {
        return STORY_TITLES.clone();
    }

    /** Caller supplies packaged/user-owned files. An empty list means no songs. */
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

    public Decision route(String raw, boolean active, boolean media, long nowMs, int batteryPercent) {
        if (raw != null && raw.length() > 256) return ignore();
        String text = clean(raw);
        if (!active && (NARRATION.matcher(text).matches() || text.matches(".*(?:主角叫|名字叫|名叫|叫作)(?:公子小哥哥|公子小哥|公子小歌)[呀啊呢吧哦啦呐]*"))) return ignore();
        boolean woke = false;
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
        if (woke && text.isEmpty()) {
            return new Decision("wake", "在呢！小哥听着呢。", "prompts/zaine.mp3", 104, true);
        }
        if (noise(text)) return ignore();
        boolean interrupt = media && (STOP.matcher(text).matches() || PAUSE.matcher(text).matches()
                || RESUME.matcher(text).matches() || NEXT.matcher(text).matches() || PREVIOUS.matcher(text).matches()
                || VOLUME_UP.matcher(text).matches() || VOLUME_DOWN.matcher(text).matches());
        String[] weatherIntent = weatherModuleEnabled ? weatherIntent(text) : null;
        boolean utility = TIME.matcher(text).matches() || BATTERY.matcher(text).matches()
                || WEATHER.matcher(text).matches() || weatherIntent != null;
        if (!active && !woke && !interrupt && !utility) return ignore();
        if (STOP.matcher(text).matches()) return control("stop", "好，小哥停止播放。", woke);
        if (PAUSE.matcher(text).matches()) return control("pause", "好，先暂停。", woke);
        if (RESUME.matcher(text).matches()) return control("resume", "好，继续播放。", woke);
        if (NEXT.matcher(text).matches()) return control("next", "好，换下一个。", woke);
        if (PREVIOUS.matcher(text).matches()) return control("previous", "好，换上一个。", woke);
        if (VOLUME_UP.matcher(text).matches()) return control("volume_up", "好，声音大一点。", woke);
        if (VOLUME_DOWN.matcher(text).matches()) return control("volume_down", "好，声音小一点。", woke);
        if (TIME.matcher(text).matches()) return time(text, nowMs, woke);
        if (BATTERY.matcher(text).matches()) {
            String answer = batteryPercent < 0 || batteryPercent > 100
                    ? "小哥现在不知道电量，等本地电量信息准备好再告诉你。"
                    : "小哥还有百分之" + batteryPercent + "的电量。";
            return new Decision("battery", answer, "", 104, woke);
        }
        if (weatherModuleEnabled && (weatherIntent != null || WEATHER.matcher(text).matches()))
            return new Decision("weather_query", text, "", 104, woke);
        if (WEATHER.matcher(text).matches()) return weather(nowMs, woke);
        if (MOTION.matcher(text).matches()) {
            return new Decision("motion_blocked", "头部运动暂时关闭，小哥只用声音陪你哦。", "", 0, woke);
        }
        if (SLEEP.matcher(text).matches()) {
            return new Decision("sleep", "好嘞，小哥先去打个盹，有事随时大声喊我唤醒哦，晚安！",
                    "prompts/sleep_1.mp3", 102, woke);
        }
        if (ABILITY.matcher(text).matches()) {
            return new Decision("reply", (weatherModuleEnabled
                    ? "小哥会离线日常对话、讲本地故事、播放本地歌曲，还能说时间和电量。天气由独立天气模块按需查询，请告诉我城市。头部运动暂时关闭。"
                    : "小哥会离线日常对话、讲本地故事、播放已放进本地的歌曲，还能按需说时间、电量和缓存天气。头部运动暂时关闭，不联网哦。")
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
        Decision story = story(text, woke);
        if (story != null) return story;
        Decision music = music(text, woke);
        if (music != null) return music;
        return new Decision("reply", "小哥现在只会离线的日常对话，这个我还不懂。可以让我讲故事呀。",
                "", 120, woke);
    }

    private static String clean(String value) {
        return value == null ? "" : EDGES.matcher(value.trim()).replaceAll("");
    }

    private static boolean noise(String value) {
        return value.isEmpty() || "嗯".equals(value) || "我".equals(value) || "啊".equals(value);
    }

    private static Pattern command(String body) {
        return Pattern.compile("^(?:请你|请|麻烦你)?(?:" + body + ")[呀啊吧啦哦呢吗了]*$");
    }

    private Decision daily(int group, boolean woke) {
        int index = replyCursor[group];
        replyCursor[group] = (index + 1) % REPLY_TEXT[group].length;
        int face = group == 0 && index == 1 ? 101 : 104;
        return new Decision("reply", REPLY_TEXT[group][index], REPLY_FILE[group][index], face, woke);
    }

    private static Decision ignore() {
        return new Decision("ignore", "", "", 0, false);
    }

    private static Decision control(String kind, String text, boolean woke) {
        return new Decision(kind, text, "", 0, woke);
    }

    private Decision story(String text, boolean woke) {
        for (int i = 0; i < STORY_TITLES.length; i++) {
            Pattern named = command("(?:" + STORY_PREFIX + ")?"
                    + Pattern.quote(STORY_TITLES[i]) + "(?:的)?(?:故事)?");
            if (named.matcher(text).matches()) return storyAt(i, woke);
        }
        if (STORY_GENERIC.matcher(text).matches()) {
            return storyAt(storyCursor, woke);
        }
        if (STORY_REQUEST.matcher(text).matches()) {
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

    public Decision adjacent(String kind, int direction, boolean woke) {
        if ("story".equals(kind)) return storyAt(direction < 0 ? (storyCursor + STORY_TITLES.length - 2) % STORY_TITLES.length : storyCursor, woke);
        if (musicTitles.length == 0) return missingMusic("歌曲", woke);
        return musicAt(direction < 0 ? (musicCursor + musicTitles.length - 2) % musicTitles.length : musicCursor, woke);
    }

    private Decision music(String text, boolean woke) {
        if (MUSIC_GENERIC.matcher(text).matches()) {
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
        if (namedIndex >= 0) return musicAt(namedIndex, woke);
        Matcher request = MUSIC_REQUEST.matcher(text);
        if (!request.matches()) return null;
        String wanted = request.group(1);
        Matcher genre = MUSIC_GENRE.matcher(wanted);
        if (genre.matches()) {
            String tag = genre.group(1);
            for (int offset = 0; offset < musicTitles.length; offset++) {
                int index = (musicCursor + offset) % musicTitles.length;
                if (musicTitles[index].contains(tag)) {
                    return musicAt(index, woke);
                }
            }
        }
        return missingMusic(wanted, woke);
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
