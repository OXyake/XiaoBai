package com.xiaobai.bilimusic;

import com.xiaobai.module.LocalProtocol;

/**
 * Standard contract for BiliMusic online music source module.
 * Defines commands, anti-hotlinking headers, interaction cues and lifecycle constants.
 * Compatible with Android 4.4 (API 19).
 */
public final class BiliMusicContract {
    private BiliMusicContract() { }

    public static final int VERSION = 1;
    public static final String ACTION = "com.xiaobai.module.BILI_MUSIC_V1";
    public static final String PERMISSION = LocalProtocol.PERMISSION;
    public static final String META_VERSION = LocalProtocol.META_VERSION;

    public static final String ACTION_PLAYER_PLAY = "com.xiaobai.player.PLAY";
    public static final String ACTION_PLAYER_STOP = "com.xiaobai.player.STOP";
    public static final String ACTION_PLAYER_PAUSE = "com.xiaobai.player.PAUSE";
    public static final String EXTRA_URL = "url";
    public static final String EXTRA_TITLE = "title";

    // Command operations
    public static final int OP_SEARCH = 1;
    public static final int OP_RESOLVE = 2;
    public static final int OP_PROXY_URL = 3;
    public static final int OP_INTERACTION = 4;
    public static final int OP_SEARCH_SOURCE = 5;

    // Bundle / JSON keys for source-specified routing
    public static final String KEY_SOURCE = "source";

    // V1 query: "navidrome:@random"; OP_SEARCH_SOURCE: source=Navi, keyword=@random.
    // Only explicit source selection interprets this token, never the waterfall.
    public static final String RANDOM_KEYWORD = "@random";

    // Music sources
    public static final String SOURCE_LOCAL = "local";
    public static final String SOURCE_BILI = "bilibili";
    public static final String SOURCE_NAVIDROME = "navidrome";
    public static final String SOURCE_NETEASE = "netease";
    public static final String SOURCE_QQ = "qqmusic";

    // Response status codes
    public static final int STATUS_SUCCESS = 0;
    public static final int STATUS_NOT_FOUND = 1;
    public static final int STATUS_NETWORK_ERROR = 2;
    public static final int STATUS_PARSE_ERROR = 3;
    public static final int STATUS_TIMEOUT = 4;
    public static final int STATUS_INVALID_ARGUMENT = 5;

    // Standard Bilibili anti-hotlinking headers
    public static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
    public static final String REFERER = "https://www.bilibili.com";
    public static final String ACCEPT = "*/*";

    // Facial expressions (validated against LocalProtocol.face)
    public static final int FACE_BLINK = 101;
    public static final int FACE_STANDBY = 102;
    public static final int FACE_HAPPY = 104;        // Happy expression on playback start
    public static final int FACE_PUZZLED = 120;      // Puzzled expression on error / not found
    public static final int FACE_SAD = 121;
    public static final int FACE_HEARTBEAT = 135;
    public static final int FACE_PLAYFUL = 137;      // Playful expression on playback start
    public static final int FACE_THINK = 141;

    // Head motion cues (safe cues, never uncalibrated raw motor commands)
    public static final String MOTION_GENTLE_SWAY = "gentle_sway";           // Gentle rhythm sway during playback
    public static final String MOTION_HOLD = "hold";                         // Hold current position
    public static final String MOTION_TURN_CENTER = "turn_center";           // Safe return to center (Level 2 calibration)

    // Visualizer cues
    public static final String VISUALIZER_IDLE = "idle";
    public static final String VISUALIZER_WAVE = "wave_active";

    // Bundle / JSON keys
    public static final String KEY_OP = "op";
    public static final String KEY_KEYWORD = "keyword";
    public static final String KEY_BVID = "bvid";
    public static final String KEY_CID = "cid";
    public static final String KEY_SID = "sid";
    public static final String KEY_STATUS = "status";
    public static final String KEY_MESSAGE = "message";
    public static final String KEY_TRACKS = "tracks";
    public static final String KEY_TRACK = "track";
    public static final String KEY_STREAM_URL = "stream_url";
    public static final String KEY_PROXY_URL = "proxy_url";
    public static final String KEY_GENERATION = "generation";
    public static final String KEY_FACE = "face";
    public static final String KEY_MOTION_CUE = "motion_cue";
    public static final String KEY_VISUALIZER = "visualizer";

    public static boolean isValidFace(int face) {
        return LocalProtocol.face(face);
    }
}
