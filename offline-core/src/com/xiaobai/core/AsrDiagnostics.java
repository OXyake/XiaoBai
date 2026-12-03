package com.xiaobai.core;

/** Numeric-only, fixed-space observations. Never consulted by recognition policy.
 * No PCM, text, task, epoch, token, wall-clock time, I/O or callbacks are retained.
 * All buckets are inclusive upper bounds; the final bucket is overflow.
 */
final class AsrDiagnostics {
    static final long LIMIT = 1000000000L;
    static final long LOG_INTERVAL_MS = 60000L;
    static final int CALLED = 0, SKIPPED = 1, ERROR = 2;
    private static final long[] MS = {10, 50, 100, 250, 500, 1000, 2000, 4000,
            6000, 8000, 9000, 10000, 12000, 20000, 60000};
    private static final long[] RTF = {25, 50, 100, 200, 400, 800, 1600};
    private final long[][] histograms = new long[8][];
    private final long[] outcomes = new long[3];
    private final long[] queue = new long[5];
    private long delivered, discarded, cpuMissing;
    private long lastLogAt;

    AsrDiagnostics(long now) {
        lastLogAt = now;
        for (int i = 0; i < histograms.length; i++)
            histograms[i] = new long[(i == 7 ? RTF : MS).length + 1];
    }

    static long duration(long start, long end) {
        // Ignore invalid clocks rather than letting negative/overflow values look fast.
        if (start < 0 || end < start) return -1;
        return end - start;
    }
    private static long bounded(long value) { return Math.max(0, Math.min(LIMIT, value)); }
    private static long increment(long value) { return value < LIMIT ? value + 1 : LIMIT; }
    private void add(int metric, long value) {
        if (value < 0) return;
        long[] bounds = metric == 7 ? RTF : MS;
        int bucket = 0;
        while (bucket < bounds.length && value > bounds[bucket]) bucket++;
        histograms[metric][bucket] = increment(histograms[metric][bucket]);
    }

    synchronized void worker(int samples, long waitMs, long decodeMs, long cpuMs,
                             long workerMs, int outcome) {
        if (outcome < CALLED || outcome > ERROR) return;
        outcomes[outcome] = increment(outcomes[outcome]);
        add(1, waitMs); add(4, workerMs);
        if (outcome == SKIPPED || decodeMs < 0) return;
        // Audio length includes VAD padding, excludes the native 300ms tail.
        if (samples > 0 && samples <= 128000) {
            add(0, (samples + 15L) / 16L);
            // Clamp before multiplication. Values beyond the final RTF bucket
            // remain overflow; no per-utterance samples or durations are retained.
            add(7, (Math.min(decodeMs, 256000L) * 1600L + samples - 1) / samples);
        }
        add(2, decodeMs);
        if (cpuMs < 0) cpuMissing = increment(cpuMissing); else add(3, cpuMs);
    }

    synchronized void completion(long mainMs, long ageMs, boolean deliver) {
        add(5, mainMs); add(6, ageMs);
        if (deliver) delivered = increment(delivered); else discarded = increment(discarded);
    }

    synchronized void queue(long accepted, long replaced, long expired, long stale, long completed) {
        queue[0] = bounded(accepted); queue[1] = bounded(replaced);
        queue[2] = bounded(expired); queue[3] = bounded(stale); queue[4] = bounded(completed);
    }

    /** Poll only on existing completions. No timer, extra worker or forced flush. */
    synchronized String poll(long now) {
        long elapsed = duration(lastLogAt, now);
        if (elapsed < LOG_INTERVAL_MS) return null;
        lastLogAt = now;
        return snapshot();
    }

    /** Detached aggregate string, package-local for host checks; no external API. */
    synchronized String snapshot() {
        StringBuilder out = new StringBuilder(2048);
        out.append("ASR_DIAG v=1 cap=").append(LIMIT);
        append(out, "queue", queue);
        append(out, "called_skipped_error", outcomes);
        out.append(" delivered=").append(delivered).append(" discarded=").append(discarded)
                .append(" cpu_missing=").append(cpuMissing);
        append(out, "audio_ms", histograms[0]); append(out, "wait_ms", histograms[1]);
        append(out, "decode_ms", histograms[2]); append(out, "decode_cpu_ms", histograms[3]);
        append(out, "worker_ms", histograms[4]); append(out, "main_ms", histograms[5]);
        append(out, "age_ms", histograms[6]); append(out, "rtf_x100", histograms[7]);
        return out.toString();
    }
    private static void append(StringBuilder out, String name, long[] values) {
        out.append(' ').append(name).append('=');
        for (int i = 0; i < values.length; i++) {
            if (i != 0) out.append(',');
            out.append(values[i]);
        }
    }
}
