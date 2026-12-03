package com.xiaobai.module;

/** Owner-thread input fence. elapsedRealtime only; no queue or retained payload. */
public final class InputGate {
    public static final long MAX_AGE_MS = 750L;
    public static final long DEBOUNCE_MS = 300L;
    private long sequence;
    private long lastStop = -1, lastWake = -1, lastPress = -1;
    private boolean closed;

    public boolean accept(int kind, long serial, long occurred, long now) {
        if (closed || (kind != LocalProtocol.INPUT_STOP && kind != LocalProtocol.INPUT_WAKE && kind != LocalProtocol.INPUT_PRESS)
                || serial <= sequence || occurred < 0 || now < occurred || now - occurred > MAX_AGE_MS)
            return false;
        sequence = serial; // Even a debounced event is consumed, never replayed later.
        long previous = kind == LocalProtocol.INPUT_STOP ? lastStop : Math.max(lastPress, Math.max(lastStop, lastWake));
        if (previous >= 0 && (now < previous || now - previous < DEBOUNCE_MS)) return false;
        if (kind == LocalProtocol.INPUT_STOP) lastStop = now;
        else if (kind == LocalProtocol.INPUT_WAKE) lastWake = now;
        else lastPress = now;
        return true;
    }
    public void close() { closed = true; }
}
