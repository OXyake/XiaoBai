package com.xiaobai.probe;

/** Thread-safe admission and capture draining; all times are monotonic milliseconds. */
public final class WakeGate {
    private final long debounce, cooldown;
    private boolean closed, busy, seen;
    private long last, until;
    private int drain;
    public WakeGate(long debounce, long cooldown) {
        if (debounce < 0 || cooldown < 0) throw new IllegalArgumentException();
        this.debounce=debounce; this.cooldown=cooldown;
    }
    public synchronized String wake(long now) {
        if (closed) return "closed";
        if (busy) return "prompt";
        if (now < until || drain > 0) return "cooldown";
        if (seen && now-last < debounce) return "debounce";
        seen=true; last=now; busy=true;
        return "accepted";
    }
    public synchronized void completed(long now) {
        if (closed || !busy) return;
        busy=false; until=now+cooldown; drain=4;
    }
    public synchronized boolean feed(long now) {
        if (closed || busy || now < until) return false;
        // Drain the full factory queue after cooldown before admitting new input.
        if (drain > 0) { drain--; return false; }
        return true;
    }
    public synchronized void close() { closed=true; busy=false; drain=0; }
    public synchronized boolean isClosed() { return closed; }
}
