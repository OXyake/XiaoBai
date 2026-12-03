package com.xiaobai.core;

/**
 * Chooses a face from the reply text. Screen only: it never produces head-motion cues,
 * so the calibrated centre stays untouched.
 */
public final class Emotion {
    public static final int NEUTRAL = 104;
    public static final int SAD = 106;
    public static final int ANGRY = 118;
    public static final int AMAZED = 119;
    public static final int PUZZLED = 120;
    public static final int HEART = 135;
    public static final int LISTEN = 136;
    public static final int SQUINT = 137;
    public static final int SPEECHLESS = 139;
    public static final int POOR = 140;

    private Emotion() { }

    public static String name(int face) {
        switch (face) {
            case SAD: return "sad";
            case ANGRY: return "angry";
            case AMAZED: return "amazed";
            case PUZZLED: return "puzzled";
            case HEART: return "heart";
            case LISTEN: return "listening";
            case SQUINT: return "squint";
            case SPEECHLESS: return "speechless";
            case POOR: return "poor";
            default: return "happy";
        }
    }

    /** Ordered: the first matching mood wins, so specific beats generic. */
    public static int faceFor(String text, int fallback) {
        if (text == null || text.isEmpty()) return fallback;
        if (has(text, "没听懂", "听不懂", "不明白", "什么意思", "再说一遍", "你说什么")) return PUZZLED;
        if (has(text, "抱歉", "对不起", "没办法", "帮不上", "做不到")) return SPEECHLESS;
        if (has(text, "喜欢你", "爱你", "抱抱", "亲一个", "宝贝", "最好了")) return HEART;
        if (has(text, "别难过", "不开心", "伤心", "累了吧", "哭")) return SAD;
        if (has(text, "讨厌", "不许", "别闹", "生气")) return ANGRY;
        if (has(text, "哇", "厉害", "居然", "没想到", "太棒")) return AMAZED;
        if (has(text, "没钱", "买不起", "穷")) return POOR;
        if (has(text, "哈哈", "真逗", "好笑", "嘻嘻")) return SQUINT;
        return fallback;
    }

    private static boolean has(String text, String... needles) {
        for (String needle : needles) if (text.contains(needle)) return true;
        return false;
    }
}
