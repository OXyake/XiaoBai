package com.xiaobai.core;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure text rules for long-term memory: no Android, no storage, easy to test. */
final class MemoryFacts {
    static final String NAME = "name", LIKE = "like", DISLIKE = "dislike",
            HOME = "home", BIRTHDAY = "birthday", NOTE = "note";

    private static final Pattern SET_NAME = Pattern.compile("^(?:我叫|我的名字是|我名字叫|叫我|记住我叫|记一下我叫|帮我记住我叫)([一-龥A-Za-z0-9]{1,10})$");
    private static final Pattern SET_LIKE = Pattern.compile("^我最?喜欢(.{1,16})$");
    private static final Pattern SET_DISLIKE = Pattern.compile("^我(?:最)?不喜欢(.{1,16})$");
    private static final Pattern SET_HOME = Pattern.compile("^我(?:住在|家在|家住在)(.{1,16})$");
    private static final Pattern SET_BIRTHDAY = Pattern.compile("^我的生日(?:是|在)?(.{1,16})$");
    private static final Pattern SET_NOTE = Pattern.compile("^(?:记住|记一下|帮我记住)(.{1,30})$");

    private static final Pattern ASK_NAME = Pattern.compile("^(?:我叫什么|我叫什么名字|我是谁|我的名字(?:是什么|叫什么)|你记得我叫什么|你记得我叫什么名字)$");
    private static final Pattern ASK_LIKE = Pattern.compile("^(?:我喜欢什么|我爱吃什么|我喜欢啥)$");
    private static final Pattern ASK_HOME = Pattern.compile("^(?:我住在哪|我家在哪|我住哪儿)$");
    private static final Pattern ASK_BIRTHDAY = Pattern.compile("^我的生日(?:是哪天|是什么时候|呢)?$");
    private static final Pattern ASK_ALL = Pattern.compile("^(?:你记得什么|你记住了什么|你记得我吗|你还记得吗)$");

    private MemoryFacts() { }

    static String keyOf(String text) {
        String t = clean(text);
        // "我叫什么" is a question, not a declaration: questions must win.
        if (questionKey(t) != null) return null;
        if (SET_NAME.matcher(t).matches() && !interrogative(valueOf(t))) return NAME;
        // "我喜欢你" is affection aimed at the robot, not a stored preference.
        if (SET_LIKE.matcher(t).matches() && !"你".equals(valueOf(t))) return LIKE;
        if (SET_DISLIKE.matcher(t).matches()) return DISLIKE;
        if (SET_HOME.matcher(t).matches()) return HOME;
        if (SET_BIRTHDAY.matcher(t).matches()) return BIRTHDAY;
        if (SET_NOTE.matcher(t).matches()) return NOTE;
        return null;
    }

    static String valueOf(String text) {
        String t = clean(text);
        Matcher m;
        m = SET_NAME.matcher(t); if (m.matches()) return m.group(1);
        m = SET_LIKE.matcher(t); if (m.matches()) return m.group(1);
        m = SET_DISLIKE.matcher(t); if (m.matches()) return m.group(1);
        m = SET_HOME.matcher(t); if (m.matches()) return m.group(1);
        m = SET_BIRTHDAY.matcher(t); if (m.matches()) return m.group(1);
        m = SET_NOTE.matcher(t); if (m.matches()) return m.group(1);
        return null;
    }

    static String questionKey(String text) {
        String t = clean(text);
        if (ASK_NAME.matcher(t).matches()) return NAME;
        if (ASK_LIKE.matcher(t).matches()) return LIKE;
        if (ASK_HOME.matcher(t).matches()) return HOME;
        if (ASK_BIRTHDAY.matcher(t).matches()) return BIRTHDAY;
        if (ASK_ALL.matcher(t).matches()) return "*";
        return null;
    }

    /** A name never contains an interrogative; "我叫什么" would otherwise become a name. */
    static boolean interrogative(String value) {
        return value != null && (value.contains("什么") || value.contains("谁")
                || value.contains("啥") || value.contains("哪") || value.contains("吗"));
    }

    static String clean(String text) {
        return text == null ? "" : text.replaceAll("[ 　，。！？、,.!?~]+$", "").trim();
    }

    static String confirm(String key, String value) {
        switch (key) {
            case NAME: return "以后我就叫你" + value + "。";
            case LIKE: return "你说你喜欢" + value + "。";
            case DISLIKE: return "你说你不喜欢" + value + "。";
            case HOME: return "你住在" + value + "。";
            case BIRTHDAY: return "你的生日是" + value + "。";
            default: return "我记住了：" + value + "。";
        }
    }

    static String answer(String key, String value) {
        if (value == null || value.isEmpty()) return "这件事你还没告诉过我呢。";
        switch (key) {
            case NAME: return "你叫" + value + "呀。";
            case LIKE: return "你喜欢" + value + "。";
            case DISLIKE: return "你不喜欢" + value + "。";
            case HOME: return "你住在" + value + "。";
            case BIRTHDAY: return "你的生日是" + value + "。";
            default: return "你说过：" + value + "。";
        }
    }
}
