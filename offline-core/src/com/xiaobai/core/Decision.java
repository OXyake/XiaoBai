package com.xiaobai.core;

import java.util.regex.Pattern;

/** Immutable, data-only output. The owner executes media/TTS, never this class. */
public final class Decision {
    private static final Pattern LOCAL_RESOURCE = Pattern.compile(
            "(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_-]+\\.(?:mp3|wav|ogg|mid|midi)");
    public final String kind;
    public final String text;
    public final String localFile;
    public final int face;
    public final boolean wake;

    public Decision(String kind, String text, String localFile, int face, boolean wake) {
        if (kind == null || !knownKind(kind)) throw new IllegalArgumentException("unknown decision kind");
        if (text == null) throw new IllegalArgumentException("decision text must not be null");
        if (localFile == null || (!localFile.isEmpty() && !safeLocalFile(localFile))) {
            throw new IllegalArgumentException("decision file must be empty or a safe relative resource path");
        }
        this.kind = kind;
        this.text = text;
        this.localFile = localFile;
        this.face = face;
        this.wake = wake;
    }

    static boolean safeLocalFile(String path) {
        return path != null && path.length() <= 160 && LOCAL_RESOURCE.matcher(path).matches();
    }

    private static boolean knownKind(String kind) {
        switch (kind) {
            case "daily_text": case "daily_sleep": case "ignore": case "wake": case "reply": case "story": case "music":
            case "stop": case "pause": case "resume": case "next": case "previous":
            case "volume_up": case "volume_down": case "volume_set": case "mute": case "unmute":
            case "sleep": case "steward":
            case "sleep_timer":
            case "time": case "battery": case "weather": case "weather_query": case "music_query": case "story_query":
            case "story_resume":
            case "motion_left": case "motion_right": case "motion_center":
                return true;
            default: return false;
        }
    }
}
