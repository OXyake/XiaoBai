package com.xiaobai.core;

/**
 * Pure idle-sleep policy. No Android types and no clock of its own, so the rule
 * that decides when the panel goes dark can be tested without a device.
 */
final class PowerPolicy {
    /** Two silent minutes is long enough to cover reading a reply, short enough to save. */
    static final long DEFAULT_IDLE_MS = 120000L;
    /** Anything shorter would blank the panel while the user is still thinking. */
    static final long MIN_IDLE_MS = 30000L;
    static final long TICK_MS = 15000L;

    private PowerPolicy() { }

    static long idleMs(long configured) {
        return configured < MIN_IDLE_MS ? DEFAULT_IDLE_MS : configured;
    }

    /**
     * A paused song is not activity: the player has stopped making sound, so the panel
     * must be allowed to go dark. Counting it as busy kept the robot lit and awake
     * forever (measured 12-11 20:38: media=true, paused=true, idle 46 min, screen on),
     * because the stale-media net deliberately skips the paused state.
     */
    static boolean busy(boolean media, boolean paused, boolean output) {
        return (media && !paused) || output;
    }

    /**
     * Sleep only when the user has stopped interacting AND nothing is being said or
     * played. Output always wins: blanking the panel mid-song or mid-answer looks like
     * a crash, not a power feature. Ambient noise is deliberately not an interaction —
     * a room with a TV would otherwise keep the robot lit all night.
     */
    static boolean shouldSleep(long now, long lastActivity, boolean enabled, boolean asleep,
                               boolean busy, long idleMs) {
        if (!enabled || asleep || busy) return false;
        return now - lastActivity >= idleMs;
    }
}
