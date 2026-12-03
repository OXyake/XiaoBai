package com.xiaobai.module;

/**
 * Versioned local protocol contract.
 * Strictly compatible with Android 4.4 (API 19).
 */
public final class LocalProtocol {
    private LocalProtocol() { }

    public static final int VERSION = 1;
    public static final String PERMISSION = "com.xiaobai.permission.LOCAL_MODULE";
    public static final String AUDIO_SERVICE = "com.xiaobai.module.AUDIO_V1";
    public static final String HARDWARE_SERVICE = "com.xiaobai.module.HARDWARE_V1";
    public static final String INPUT_SERVICE = "com.xiaobai.module.INPUT_V1";
    public static final String BILI_MUSIC_SERVICE = "com.xiaobai.module.BILI_MUSIC_V1";
    public static final String META_VERSION = "com.xiaobai.module.protocol";

    public static final int PLAY = 10, SPEAK = 11, PAUSE = 12, RESUME = 13,
            STOP = 14, DUCK = 15, SCENE = 20, VOLUME = 21, INPUT = 30;

    public static final int ACCEPTED = 1, STARTED = 2, PAUSED = 3, RESUMED = 4,
            COMPLETED = 5, STOPPED = 6, FAILED = 7, REJECTED = 8;

    public static final int CAP_PLAY = 1, CAP_SPEAK = 2, CAP_DUCK = 4,
            CAP_FACE = 8, CAP_VOLUME = 16, CAP_MOTION = 32, CAP_INPUT = 64,
            CAP_MUSIC_SOURCE = 128;

    public static final long MAX_COMMAND_DELAY_MS = 30000L;
    public static final long MAX_AUDIO_BYTES = 24000000L;

    public static boolean identifier(String value) {
        return value != null && value.matches("[A-Za-z0-9_-]{1,80}");
    }

    public static boolean face(int value) {
        switch (value) {
            case 101: // BLINK
            case 102: // SLEEP_START / STANDBY
            case 103:
            case 104: // SMILE_START / HAPPY
            case 106: // CRY_START
            case 118: // ANGER
            case 119: // AMAZED
            case 120: // PUZZLED
            case 121: // SAD
            case 122:
            case 130:
            case 133:
            case 135: // HEARTBEAT
            case 136: // EARNEAST
            case 137: // SQUINT / PLAYFUL
            case 139: // SPEECHLESS
            case 140: // POOR
            case 141: // CONSIDER / THINK
            case 1003: // SPEAK_START
                return true;
            default:
                return false;
        }
    }
}
