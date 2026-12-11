package com.xiaobai.core;

/**
 * Learns the room, so the speech gate stops trusting a factory-set number.
 *
 * A fixed floor works in the lab where ambient sits at 300-500 RMS.  In a living
 * room with a TV on it climbs to 1200-1800, and every fixed threshold either
 * rejects the owner or accepts the television.  This tracks what the room
 * actually sounds like and raises the bar only as far as the noise goes.
 *
 * Two asymmetries matter:
 *  - A louder room is believed immediately (3/4 weight on the new sample); a
 *    single quiet moment is not proof the noise is gone (1/16 decay).
 *  - The bar is capped: past the cap, only a human close to the robot can pass,
 *    which is the correct failure direction (deaf, not obedient to the TV).
 */
final class NoiseFloor {
    private static final long MIN = 160L;
    private static final long MAX = 2600L;
    /** Absolute floor used before anything has been learned, and as a lower bound. */
    private static final long ABSOLUTE = 900L;
    private static final long CEILING = 2200L;
    private static final long RATIO_NUM = 16L, RATIO_DEN = 10L;

    private long floor;
    private int seen;

    synchronized long value() { return floor; }
    synchronized int observations() { return seen; }

    /** A segment the gate already called noise: this is the room, not a person. */
    synchronized void heardNoise(long rms) {
        if (rms <= 0L) return;
        if (floor == 0L) { floor = clamp(rms); seen = 1; return; }
        floor = rms > floor ? (floor * 3L + rms) / 4L : (floor * 15L + rms) / 16L;
        floor = clamp(floor);
        seen++;
    }

    /**
     * A real command proves the floor is not above speech level.  Pull it back
     * gently (one loud kid should not deafen the robot for the rest of the day),
     * and only towards a third of the segment so a shout cannot drag it up.
     */
    synchronized void heardSpeech(long rms) {
        if (rms <= 0L || floor == 0L) return;
        long target = Math.min(rms / 3L, 1200L);
        floor = clamp((floor * 31L + target) / 32L);
    }

    /** RMS a segment must reach to count as speech right now. */
    synchronized long requirement() {
        if (floor == 0L) return ABSOLUTE;
        long relative = floor * RATIO_NUM / RATIO_DEN;
        if (relative > CEILING) relative = CEILING;
        return Math.max(ABSOLUTE, relative);
    }

    /** Test seam: forget the room (used when capture restarts on new hardware). */
    synchronized void reset() { floor = 0L; seen = 0; }

    private static long clamp(long v) {
        if (v < MIN) return MIN;
        if (v > MAX) return MAX;
        return v;
    }
}
