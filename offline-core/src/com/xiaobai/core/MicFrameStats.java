package com.xiaobai.core;

/** Capture-thread-only numeric windows; no PCM references, I/O or policy decisions.
 * Amplitudes are in raw signed-16-bit units. AC energy removes each read's exact
 * mean (not PcmVad's integer/clamped correction). All means/ratios are weighted
 * by measured samples, not by reads. Rails mean exactly -32768 or +32767.
 */
final class MicFrameStats {
    static final long LOG_INTERVAL_MS = 60000L;
    static final long LIMIT = 1000000000L;
    private long lastLogAt;
    private long reads, frames, samples, readErrors, suppressedFrames, epochDropReads;
    private long sum, squares, rails;
    private double acSquares;
    private int peak;

    MicFrameStats(long now) { lastLogAt = now; }

    private static long increment(long n) { return n < LIMIT ? n + 1 : LIMIT; }

    /** Inspect only the returned prefix, before suppression or epoch clearing.
     * Counters saturate; only the first LIMIT samples per window are measured.
     * The sample cap also keeps signed sums and squared sums within long range.
     */
    void read(short[] pcm, int count) {
        reads = increment(reads);
        if (count <= 0 || pcm == null || count > pcm.length) {
            readErrors = increment(readErrors); return;
        }
        frames = increment(frames);
        int n = (int)Math.min(count, LIMIT - samples);
        if (n == 0) return;
        long total = 0, energy = 0;
        for (int i = 0; i < n; i++) {
            int value = pcm[i];
            total += value; energy += (long)value * value;
            peak = Math.max(peak, Math.abs(value));
            if (value == Short.MIN_VALUE || value == Short.MAX_VALUE) rails++;
        }
        samples += n; sum += total; squares += energy;
        acSquares += Math.max(0, energy - (double)total * total / n);
    }

    void suppressed() { suppressedFrames = increment(suppressedFrames); }
    void epochDropped() { epochDropReads = increment(epochDropReads); }

    /** Called only by the existing capture loop; no timer or forced stop flush.
     * The limiter survives recorder sessions and stop/start on the same capture.
     */
    String poll(long now) {
        if (lastLogAt < 0 || now < lastLogAt || now - lastLogAt < LOG_INTERVAL_MS) return null;
        String result = snapshot(now - lastLogAt);
        lastLogAt = now;
        reads = frames = samples = readErrors = suppressedFrames = epochDropReads = 0;
        sum = squares = rails = 0; acSquares = 0; peak = 0;
        return result;
    }

    /** Detached numeric aggregate; package-local for deterministic host checks. */
    String snapshot(long windowMs) {
        double denominator = samples == 0 ? 1 : samples;
        return new StringBuilder(384).append("MIC_DIAG v=1 window_ms=").append(windowMs)
                .append(" cap=").append(LIMIT)
                .append(" reads=").append(reads).append(" frames=").append(frames)
                .append(" samples=").append(samples).append(" read_errors=").append(readErrors)
                .append(" suppressed_frames=").append(suppressedFrames)
                .append(" epoch_drop_reads=").append(epochDropReads)
                .append(" dc=").append(sum / denominator)
                .append(" raw_rms=").append(Math.sqrt(squares / denominator))
                .append(" ac_rms=").append(Math.sqrt(acSquares / denominator))
                .append(" raw_peak=").append(peak)
                .append(" rail_ratio=").append(rails / denominator).toString();
    }
}
