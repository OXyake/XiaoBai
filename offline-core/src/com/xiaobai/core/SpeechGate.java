package com.xiaobai.core;

/**
 * Decides whether a captured segment is worth a decoder run.
 *
 * Segments shorter than the VAD can emit are not judged: production never makes
 * one, and refusing to judge is safer than calling a short buffer noise and
 * silently deafening the robot.
 */
final class SpeechGate {
    static final int NOISE = 0, SPEECH = 1, UNKNOWN = 2;

    private static final int FRAME = 1600;           // 100 ms at 16 kHz
    private static final int MIN_JUDGEABLE = 3200;   // 200 ms; below this, do not judge
    static final int CLOUD_MIN_SAMPLES = 12800;      // 0.8 s before a paid call is allowed
    // These were 1500/2000/10%, which rejected real speech on this microphone: a clean
    // "公子小哥" recording measures a per-frame mean of only ~1090, so the robot answered
    // nothing while the segment showed up as gate=noise. Ambient after AEC sits ~300-500,
    // so there is plenty of room between the two.
    private static final double MEAN_FLOOR = 900.0;
    private static final double LOUD_FRAME = 1400.0;
    private static final int LOUD_PERCENT = 5;

    private SpeechGate() { }

    static int verdict(short[] samples) {
        if (samples == null || samples.length < MIN_JUDGEABLE) return UNKNOWN;
        int frames = 0, loud = 0; double total = 0.0;
        for (int start = 0; start + FRAME <= samples.length; start += FRAME) {
            long energy = 0;
            for (int i = start; i < start + FRAME; i++) { long v = samples[i]; energy += v * v; }
            double rms = Math.sqrt(energy / (double) FRAME);
            total += rms; frames++;
            if (rms >= LOUD_FRAME) loud++;
        }
        if (frames == 0) return UNKNOWN;
        boolean speech = total / frames >= MEAN_FLOOR && loud * 100 >= frames * LOUD_PERCENT;
        return speech ? SPEECH : NOISE;
    }

    static boolean isSpeech(short[] samples) { return verdict(samples) == SPEECH; }

    /** Mean RMS of the whole segment, for on-device threshold calibration. */
    static long rms(short[] samples) {
        if (samples == null || samples.length == 0) return 0;
        long energy = 0;
        for (int i = 0; i < samples.length; i++) { long v = samples[i]; energy += v * v; }
        return Math.round(Math.sqrt(energy / (double) samples.length));
    }
}
