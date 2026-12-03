package com.xiaobai.module;

/**
 * Versioned contract for BiliMusic online music resolution module.
 * Compatible with Android 4.4 (API 19) and Java 7.
 */
public final class BiliMusicContract {
    private BiliMusicContract() { }

    public static final int VERSION = 1;
    public static final String ACTION = "com.xiaobai.module.BILI_MUSIC_V1";
    public static final String PERMISSION = LocalProtocol.PERMISSION;
    public static final String META_VERSION = LocalProtocol.META_VERSION;

    public static final String PLAYER_PACKAGE = new StringBuilder("com.xiaobai.").append("player").toString();
    public static final String ACTION_PLAYER_PLAY = PLAYER_PACKAGE + ".PLAY";
    public static final String ACTION_PLAYER_STOP = PLAYER_PACKAGE + ".STOP";
    public static final String ACTION_PLAYER_PAUSE = PLAYER_PACKAGE + ".PAUSE";
    public static final String EXTRA_URL = "url";
    public static final String EXTRA_TITLE = "title";

    // Command operations
    public static final int OP_SEARCH = 1;
    public static final int OP_RESOLVE = 2;
    public static final int OP_PROXY_URL = 3;
    public static final int OP_INTERACTION = 4;
    public static final int OP_SEARCH_SOURCE = 5;
    public static final String KEY_SOURCE = "source";
    // V1 query keyword accepts source:keyword (local/bilibili/navidrome/netease/qqmusic)
    // or online:keyword (waterfall excluding local). Plain keywords remain unchanged.

    // Response status codes
    public static final int STATUS_SUCCESS = 0;
    public static final int STATUS_NOT_FOUND = 1;
    public static final int STATUS_NETWORK_ERROR = 2;
    public static final int STATUS_PARSE_ERROR = 3;
    public static final int STATUS_TIMEOUT = 4;
    public static final int STATUS_INVALID_ARGUMENT = 5;

    // Facial expressions
    public static final int FACE_HAPPY = 104;
    public static final int FACE_STANDBY = 102;
    public static final int FACE_PUZZLED = 120;

    // Head motion cues
    public static final String MOTION_GENTLE_SWAY = "gentle_sway";
    public static final String MOTION_HOLD = "hold";
    public static final String MOTION_TURN_CENTER = "turn_center";
    public static final String MOTION_TURN_LEFT = "turn_left";
    public static final String MOTION_TURN_RIGHT = "turn_right";
}
