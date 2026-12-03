package com.xiaobai.module;

/** Versioned local contract. No provider package, class name or vendor action. */
public final class LocalProtocol {
    private LocalProtocol() { }
    public static final int VERSION = 1;
    public static final String PERMISSION = "com.xiaobai.permission.LOCAL_MODULE";
    public static final String AUDIO_SERVICE = "com.xiaobai.module.AUDIO_V1";
    public static final String HARDWARE_SERVICE = "com.xiaobai.module.HARDWARE_V1";
    public static final String INPUT_SERVICE = "com.xiaobai.module.INPUT_V1";
    public static final String VOICE_SERVICE = "com.xiaobai.module.VOICE_V1";
    public static final String INPUT_WAKE_ACTION = "com.xiaobai.input.WAKE_V1";
    public static final String META_VERSION = "com.xiaobai.module.protocol";
    /** Signature-protected panel command entry (see core CommandReceiver). */
    public static final String CORE_COMMAND_ACTION = "com.xiaobai.core.COMMAND_V1";
    public static final String EXTRA_TEXT = "text";
    public static final int PLAY = 10, SPEAK = 11, PAUSE = 12, RESUME = 13,
            STOP = 14, DUCK = 15, PLAY_STREAM = 16, SCENE = 20, VOLUME = 21, INPUT = 30;
    public static final int INPUT_STOP = 1, INPUT_WAKE = 2, INPUT_PRESS = 3;
    public static final int ACCEPTED = 1, STARTED = 2, PAUSED = 3, RESUMED = 4,
            COMPLETED = 5, STOPPED = 6, FAILED = 7, REJECTED = 8;
    public static final int CAP_PLAY = 1, CAP_SPEAK = 2, CAP_DUCK = 4,
            CAP_FACE = 8, CAP_VOLUME = 16, CAP_MOTION = 32, CAP_INPUT = 64, CAP_STREAM = 128;
    public static final int CAP_SCENE_MODE = 256;
    /** SCENE text=listening/thinking with face136/141 and motion_cue=hold.
     * scene_mode remains legacy idle on the wire so old strict validators work.
     */
    public static final int CAP_ATTENTION_FACE = 512;
    /** PLAY_STREAM may carry an ID-bound private bookmark and verified cold resume. */
    public static final int CAP_NAVI_BOOKMARK = 1024;
    public static final long MAX_COMMAND_DELAY_MS = 30000L;
    public static final long MAX_AUDIO_BYTES = 24000000L;

    public static boolean identifier(String value) {
        return value != null && value.matches("[A-Za-z0-9_-]{1,80}");
    }
    public static boolean face(int value) {
        switch (value) {
            case 101: case 102: case 103: case 104: case 106:
            case 118: case 119: case 120: case 121: case 122:
            case 130: case 133: case 135: case 136: case 137:
            case 139: case 140: case 141: case 1003: return true;
            default: return false;
        }
    }
}
