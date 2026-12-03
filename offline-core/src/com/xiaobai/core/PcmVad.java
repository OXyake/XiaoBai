package com.xiaobai.core;

import java.util.Arrays;

/** Pure bounded PCM segmentation. No recording, files or networking. */
public final class PcmVad {
    // 160ms of above-stop energy at 16kHz. Short commands contain unvoiced
    // consonants and pauses: requiring 500ms of voiced energy drops real speech.
    // Count only voiced samples, never pre-roll or trailing silence, so isolated
    // clicks/brief bursts still stay out. Energy/media trigger gates are separate.
    private static final int MIN_VOICED_SAMPLES = 2560;
    // Accepted speech gets 640ms for weak syllables and intra-sentence pauses.
    // Expire subminimum candidates at 320ms so spaced clicks cannot accumulate.
    // Neither pre-roll nor trailing silence should change the pause budget.
    private static final int SPEECH_TRAIL_SAMPLES = 10240;
    private static final int CANDIDATE_TRAIL_SAMPLES = 5120;
    static final int MAX_SAMPLES = 96000;
    private final short[] speech = new short[MAX_SAMPLES];
    // 16 frames is ~512 ms at this device's 512-sample reads: a weak first syllable
    // (放 in "放首歌") reaches the trigger well after the phrase has started.
    private final short[][] preRoll = new short[16][];
    private int preIndex;
    private int used;
    private int voiced;
    private int silence;
    private int warmup = 5;
    private boolean talking;
    private double noise = 1000;
    private double peak;
    private int lastVoiced;

    public void reset() {
        Arrays.fill(preRoll, null); preIndex = 0; used = 0; voiced = 0;
        silence = 0; talking = false; peak = 0; warmup = 5; lastVoiced = 0;
    }
    public boolean talking() { return talking; }

    public short[] accept(short[] pcm, int count, boolean media) {
        if (pcm == null || count < 1 || count > pcm.length || count > 4096)
            throw new IllegalArgumentException("Invalid microphone frame");
        if (warmup > 0) { warmup--; return null; }
        long total = 0;
        for (int i = 0; i < count; i++) total += pcm[i];
        int dc = (int)(total / count);
        short[] clean = new short[count]; long energy = 0;
        for (int i = 0; i < count; i++) {
            clean[i] = (short)Math.max(-32768, Math.min(32767, (int)pcm[i] - dc));
            energy += (long)clean[i] * clean[i];
        }
        double rms = Math.sqrt(energy / (double)count);
        // The 1800 floor sat above real far-field speech on this microphone: a clean
        // "公子小哥" utterance peaks around 1500-2500 per frame, so the VAD frequently
        // never opened at all. Ambient here is ~300-500 after DC removal, so 1300 still
        // leaves a wide margin, and SpeechGate filters whatever slips through.
        double trigger = media ? Math.max(noise * 1.7, 3600) : Math.max(noise * 1.35, 1300);
        if (!talking) {
            if (rms < trigger) {
                // Slow and symmetric. A fast downward rate let the floor chase the
                // quietest frames on this device (~700) while the real ambient band sits
                // near 1150, which put the endpoint threshold *inside* the noise and made
                // every utterance run to the 6 s cap.
                double rate = .02;
                noise = Math.min(2000, Math.max(700, noise * (1 - rate) + rms * rate));
                preRoll[preIndex] = clean; preIndex = (preIndex + 1) % preRoll.length;
                return null;
            }
            talking = true;
            for (int i = 0; i < preRoll.length; i++) {
                short[] pre = preRoll[(preIndex + i) % preRoll.length];
                if (pre != null) append(pre);
            }
        }
        peak = Math.max(peak, rms);
        // The endpoint floor must sit above the measured ambient floor. At 1.25x noise the
        // stop level lands inside the ambient band, silence never accumulates and every
        // utterance fills the whole buffer; decode latency then scales with audio length.
        // The endpoint must sit clearly above the ambient band, otherwise silence never
        // accumulates and the segment grows until the buffer cap cuts it mid-sentence.
        double stop = Math.max(Math.min(noise * 1.25, 1900.0),
                Math.min(peak * .35, media ? 2800 : 1900));
        stop = Math.max(stop, media ? 2800 : 1500);
        if (rms >= stop) { voiced += count; silence = 0; lastVoiced = used + count; } else silence += count;
        append(clean);
        int trail = voiced >= MIN_VOICED_SAMPLES ? SPEECH_TRAIL_SAMPLES : CANDIDATE_TRAIL_SAMPLES;
        int maximum = media ? 64000 : speech.length;
        if (silence < trail && used < maximum) return null;
        int len = used >= maximum && lastVoiced > 0 ? Math.min(used, lastVoiced + trail) : used;
        // Endpoint timing stays unchanged. Only discard proven digital silence:
        // below-stop energy alone may still be a weak final syllable. Keep the
        // original output on capacity cutoffs or any nonzero discarded sample.
        if (silence >= SPEECH_TRAIL_SAMPLES && used < maximum && lastVoiced > 0) {
            int trimmed = Math.min(len, lastVoiced + 2560); // retain 160ms at 16kHz
            boolean silentTail = true;
            for (int i = trimmed; i < len; i++) {
                if (speech[i] != 0) { silentTail = false; break; }
            }
            if (silentTail) len = trimmed;
        }
        short[] result = voiced >= MIN_VOICED_SAMPLES && peak >= 1300 ? Arrays.copyOf(speech, len) : null;
        Arrays.fill(preRoll, null); used = 0; voiced = 0; silence = 0; talking = false; peak = 0; lastVoiced = 0;
        return result;
    }
    private void append(short[] frame) {
        int n = Math.min(frame.length, speech.length - used);
        System.arraycopy(frame, 0, speech, used, n); used += n;
    }
}
