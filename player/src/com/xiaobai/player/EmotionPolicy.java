package com.xiaobai.player;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Pure, deterministic text-to-face policy for the audited installed vendor APK.
 * See device/data/emotion-map.md: enum membership does not imply an emotion.
 * The owner must apply choices through its generation-scoped output boundary
 * and restore the selected choice after speaking, not unconditionally smile.
 */
public final class EmotionPolicy {
    /** Abstain: not a vendor status, and never emit this value. */
    public static final int NO_FACE = 0;
    public static final int BLINK = 101;
    public static final int SLEEP_START = 102;
    public static final int SMILE_START = 104;
    public static final int CRY_START = 106;
    public static final int ANGER = 118;
    public static final int AMAZED = 119;
    public static final int PUZZLED = 120;
    public static final int SAD = 121;
    public static final int HEARTBEAT = 135;
    /** Keep the factory's exact (misspelled) name. */
    public static final int EARNEAST = 136;
    public static final int SQUINT = 137;
    public static final int SPEECHLESS = 139;
    public static final int POOR = 140;
    public static final int CONSIDER = 141;
    public static final int SPEAK_START = 1003;

    private static final Pattern PRAISE = Pattern.compile(
        "^(?:praise|夸奖)[.!。！]*$|\\b(?:good job|well done|you(?: are|'re) (?:really |so |very )?(?:great|smart|clever|awesome))\\b"
        + "|(?:你|小哥|小白)(?:真|太|好|很|特别|非常)(?:棒|聪明|可爱|厉害)|干得漂亮|做得好");

    private static final Pattern FLIRT = Pattern.compile(
        "\\bflirt\\b|\\b(?:i love you|(?<!not )(?<!n\\x27t )love you|kiss me|give me a kiss)\\b|我爱你|(?<!不)(?<!没)(?<!没有)喜欢你|爱你哟|么么哒|亲一个|亲亲|抱抱|比个心|比心");

    private static final Pattern SHAME = Pattern.compile(
        "^(?:shame|害羞|羞涩)[.!。！]*$|\\b(?:i am|i\\x27m|i feel) (?:so |very |really )?(?:shy|embarrassed|ashamed)\\b|(?:我|小哥)(?:有点|好|很|真|太)?(?:害羞|羞涩|不好意思|尴尬)|你(?:害羞|羞涩)(?:了|啦|吗)|别夸我|难为情");

    private static final Pattern CRY = Pattern.compile(
        "^cry[.!。！]*$|\\b(?:i am|i\\x27m|i feel like) crying\\b|(?:我|小哥)(?:好|很|真|特别)?(?:想哭|委屈)|(?<!不)(?<!没)(?<!没有)哭了|哭泣|泪流满面");

    private static final Pattern SADNESS = Pattern.compile(
        "^(?:sad|伤心|难过)[.!。！]*$|\\b(?:i am|i\\x27m|i feel) (?:so |very |really )?(?:sad|lonely|down|depressed)\\b|(?:我|心里)(?:有点|好|很|真|特别|非常)?(?:难过|伤心|孤独|寂寞|失落|不开心)|心情(?:很|非常|特别)?(?:低落|不好)");

    private static final Pattern JOKE = Pattern.compile(
        "^(?:joke|调皮)[.!。！]*$|\\b(?:tell me (?:a |another )?joke|just kidding)\\b|讲(?:个|一个|点)?笑话|开个玩笑|逗我(?:笑|开心)|你(?:真|太)?调皮|淘气|哈哈哈");

    private static final Pattern ANGRY = Pattern.compile(
        "^(?:angry|生气|愤怒)[.!。！]*$|\\b(?:i am|i\\x27m|i feel) (?:so |very |really )?(?:angry|furious|annoyed)\\b|(?:我|小哥)(?:有点|好|很|真|太|非常)?(?:生气|愤怒)|气死我了|气死了|发脾气|给我(?:一个|个)?生气(?:的)?表情");

    private static final Pattern CURIOUS = Pattern.compile(
        "^(?:curious|困惑|好奇)[.!。！]*$|\\b(?:i am|i\\x27m|i feel) (?:so |very |really )?(?:curious|confused|puzzled)\\b|(?:我|小哥)(?:有点|好|很|真|太|非常)?(?:好奇|困惑|不明白)|搞不懂|摸不着头脑|给我(?:一个|个)?困惑(?:的)?表情");

    private static final Pattern THINK = Pattern.compile(
        "^(?:think|思考)[.!。！]*$|\\b(?:let me think|thinking|think about it)\\b|思考一下|让我想想|我想一想|认真想想|让我想一想");

    private static final Pattern SOOTHE = Pattern.compile(
        "^(?:soothe|安慰)[.!。！]*$|\\b(?:cheer up|comfort me|calm down|do not worry|don\\x27t worry)\\b|安慰(?:我|一下)|别难过|不要难过|别伤心|不要伤心|别担心|不要担心|没关系|我陪着你|有我在|放轻松");

    private static final Pattern SURPRISE = Pattern.compile(
        "^(?:surprise|惊讶|吃惊)[.!。！]*$|\\b(?:i am|i\\x27m) (?:so |very |really )?(?:surprised|amazed)\\b|(?:我|小哥)(?:好|很|太|真)?(?:惊讶|吃惊)|震惊了|吓一跳|没想到|给我(?:一个|个)?惊讶(?:的)?表情");

    private static final Pattern EARNEST = Pattern.compile(
        "^(?:qa|knowledge)[.!。！]*$|\\b(?:why|how|what is|what are|who is|explain)\\b|为什么|为何|如何|什么是|怎么(?:形成|产生|回事|办|做|会|灭绝)|是什么|有多(?:大|远|高|长|重)|科普|百科|(?:请|给我)?解释一下|请问|天(?:空)?(?:为啥|怎么)是蓝");

    private static final Pattern HAPPY = Pattern.compile(
        "^happy[.!。！]*$|\\b(?:i am|i\\x27m|i feel) (?:so |very |really )?(?:happy|glad|excited)\\b|(?:我|小哥)(?:好|很|真|太|特别|非常)(?:开心|高兴|快乐)|笑一个|给我(?:一个|个)笑脸");

    private static final Pattern CONTROL = Pattern.compile(
        "\\b(?:stop|pause|cancel|mute|shut up)\\b|\\b(?:don\\x27t|do not) (?:play|sing|speak|tell|joke)\\b|停止|暂停|停下|停一下|闭嘴|别(?:放|播|唱|讲|说|逗|亲|抱|笑|开.{0,4}玩笑|思考)|不要(?:再)?(?:放|播|唱|讲|说|亲|抱|笑|开.{0,4}玩笑|思考)|取消");

    private static final Pattern SPEECHLESS_TEXT = Pattern.compile(
        "^speechless[.!。！]*$|\\bi(?: am|\\x27m) speechless\\b|我(?:真|很|有点)?无语|无语了|无言以对");

    private static final Pattern SLEEP = Pattern.compile(
        "^(?:sleep|睡觉|休息|去休息|去睡觉|睡吧|晚安)[.!。！]*$|^(?:小哥|小白|公子小哥)[，, ]*(?:睡觉|休息|去休息|去睡觉|睡吧|晚安)[吧呀啦.!。！]*$");

    private static final Pattern MUSIC_SAD = Pattern.compile(
        "\\b(?:sad|sadness|lonely|farewell|goodbye|heartbreak|broken heart|tears)\\b|悲伤|伤心|难过|孤独|寂寞|孤单|离别|分手|失恋|再见|眼泪|泪水");

    private static final Pattern MUSIC_LOVE = Pattern.compile(
        "\\b(?:love|romance|romantic|sweet|sweetheart|valentine)\\b|爱情|情歌|告白|甜蜜|恋爱|爱你|喜欢你|小幸运");

    private static final Pattern MUSIC_PLAYFUL = Pattern.compile(
        "\\b(?:dance|dancing|party|playful|funny|rock|rap)\\b|摇滚|说唱|舞曲|嘻哈|派对|搞怪|可爱颂");

    private static final Pattern MUSIC_CALM = Pattern.compile(
        "\\b(?:calm|quiet|peaceful|lullaby|ambient|meditation|relaxing)\\b|轻音乐|纯音乐|摇篮曲|冥想|安静|舒缓|睡前|夜曲");

    private static final Pattern TALK = Pattern.compile("^(?:talk|speak|说话表情)[.!。！]*$");

    private EmotionPolicy() { }

    /** A strict presentation allowlist, NOT membership in the entire vendor enum. */
    public static boolean knownFace(int face) {
        switch (face) {
            case BLINK:
            case SLEEP_START:
            case SMILE_START:
            case CRY_START:
            case ANGER:
            case AMAZED:
            case PUZZLED:
            case SAD:
            case HEARTBEAT:
            case EARNEAST:
            case SQUINT:
            case SPEECHLESS:
            case POOR:
            case CONSIDER:
            case SPEAK_START:
                return true;
            default:
                return false;
        }
    }

    /**
     * Returns an allowlisted presentation code or NO_FACE (leave selection alone).
     * Control commands win; QA stays EARNEAST; soothe and shame use documented
     * smile/POOR proxies because the installed enum has no corresponding emotion.
     * This method selects only; it never handles an intent or changes lifecycle.
     */
    public static int faceFor(String text) {
        String value = normalize(text);
        if (CONTROL.matcher(value).find()) return NO_FACE;
        if (EARNEST.matcher(value).find()) return EARNEAST;
        if (SOOTHE.matcher(value).find()) return SMILE_START;
        if (FLIRT.matcher(value).find()) return HEARTBEAT;
        if (SHAME.matcher(value).find()) return POOR;
        if (CRY.matcher(value).find()) return CRY_START;
        if (SADNESS.matcher(value).find()) return SAD;
        if (JOKE.matcher(value).find()) return SQUINT;
        if (ANGRY.matcher(value).find()) return ANGER;
        if (CURIOUS.matcher(value).find()) return PUZZLED;
        if (THINK.matcher(value).find()) return CONSIDER;
        if (SURPRISE.matcher(value).find()) return AMAZED;
        if (HAPPY.matcher(value).find()) return SMILE_START;
        if (SPEECHLESS_TEXT.matcher(value).find()) return SPEECHLESS;
        if (SLEEP.matcher(value).find()) return SLEEP_START;
        if (TALK.matcher(value).find()) return SPEAK_START;
        if (PRAISE.matcher(value).find()) return HEARTBEAT;
        return NO_FACE;
    }

    /**
     * Called only for an already selected music item, never to route a command.
     * Conservative title heuristic, not audio analysis: sad, love, playful, calm,
     * then smile. Calm music never selects SLEEP_START or a battery/weather mode.
     */
    public static int preferredMusicFace(String title) {
        String value = normalize(title);
        if (MUSIC_SAD.matcher(value).find()) return SAD;
        if (MUSIC_LOVE.matcher(value).find()) return HEARTBEAT;
        if (MUSIC_PLAYFUL.matcher(value).find()) return SQUINT;
        if (MUSIC_CALM.matcher(value).find()) return EARNEAST;
        return SMILE_START;
    }

    private static String normalize(String text) {
        return text == null ? "" : text.trim().toLowerCase(Locale.ROOT);
    }
}
