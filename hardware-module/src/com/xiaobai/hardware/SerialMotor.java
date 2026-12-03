package com.xiaobai.hardware;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * Bounded command scheduler for the existing 1..3 head presets.
 * lastLevel is the last successfully WRITTEN target, never measured position.
 * No reference-seek, calibration, angle offset or persistence is implemented.
 * RX stays with the vendor reader; the patched vendor transport rejects TX3.
 */
public final class SerialMotor {
    public static final int LEVEL_RIGHT = 3;
    public static final int LEVEL_CENTER = 1;
    public static final int LEVEL_LEFT = 2;
    static final String DEVICE = "/dev/ttyS3";
    static final byte HEAD = 0x55, HEADER = (byte) 0xAA, END = 0x0D;
    static final byte OP_MARK = 0x02, CHANNEL = 0x03;

    interface Transport { boolean write(byte[] value); }
    private static volatile boolean baudReady;
    /**
     * The MCU link is 115200 8N1, but the tty default is 9600, so frames written
     * before anyone sets the line discipline are silently discarded by the MCU.
     * Set it once per process before the first write (the vendor app may no
     * longer run to do it).
     */
    static void ensureBaud() {
        if (baudReady) return;
        synchronized (SerialMotor.class) {
            if (baudReady) return;
            try {
                Process p = new ProcessBuilder("/system/xbin/busybox", "stty", "-F", DEVICE,
                        "115200", "raw", "-echo").redirectErrorStream(true).start();
                baudReady = p.waitFor() == 0;
            } catch (Exception e) {
                baudReady = false;
            }
        }
    }
    private static final class FileTransport implements Transport {
        private final File device;
        FileTransport(File device) { this.device = device; }
        @Override public boolean write(byte[] value) {
            ensureBaud();
            try (FileOutputStream out = new FileOutputStream(device)) {
                out.write(value); return true;
            } catch (IOException e) { return false; }
        }
    }

    private final Transport transport;
    private final Object lock = new Object();
    private int lastLevel = LEVEL_CENTER;
    private long generation;
    private Thread worker;
    private boolean closed, exclusive, inhibited, outstanding;

    public SerialMotor() { this(new File(DEVICE)); }
    SerialMotor(File device) { this(new FileTransport(device)); }
    SerialMotor(Transport transport) { this.transport = transport; }

    public static boolean validLevel(int level) { return level >= 1 && level <= 3; }
    static byte[] frame(int level) {
        if (!validLevel(level)) throw new IllegalArgumentException("level outside preset range: " + level);
        byte checksum = (byte) (0x00 ^ 0x03 ^ 0x02 ^ level);
        return new byte[]{HEAD, HEADER, 0x00, CHANNEL, OP_MARK, (byte) level, checksum, END};
    }
    static byte[] stopFrame() { return new byte[]{HEAD, HEADER, 0x00, CHANNEL, 0x01, 0x03, 0x01, END}; }
    static byte[] enableFrame() { return new byte[]{HEAD, HEADER, 0x00, CHANNEL, 0x01, 0x01, 0x03, END}; }
    // Motion allowed only when not closed, not exclusive hold, and not latched by fault.
    private boolean allowedLocked() { return !closed && !exclusive && !inhibited; }
    private boolean sendLocked(byte[] value) {
        boolean ok = transport.write(value);
        if (!ok) inhibited = true;
        return ok;
    }
    private boolean markLocked(int level) {
        // STOP disables the driver. Each new explicit target must re-enable it;
        // match the installed vendor's on -> 50ms -> preset sequence.
        if (!sendLocked(enableFrame())) return false;
        outstanding = true;
        try { Thread.sleep(50); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            sendLocked(stopFrame()); outstanding = false; return false;
        }
        if (!sendLocked(frame(level))) {
            sendLocked(stopFrame()); outstanding = false; return false;
        }
        lastLevel = level;
        outstanding = true;
        return true;
    }
    /** Retire before interrupting. Every asynchronous write uses this same lock/fence. */
    private void retireLocked() {
        generation++;
        Thread old = worker; worker = null;
        if (old != null) old.interrupt();
        // No STOP here: releasing the driver lets the head fall to the left rest position.
        // The motor keeps holding the last preset until an explicit close().
    }
    public boolean center() { return mark(LEVEL_CENTER); }
    public boolean mark(int level) {
        synchronized (lock) {
            if (!allowedLocked() || !validLevel(level)) return false;
            retireLocked();
            if (!allowedLocked()) return false;
            // Do not skip repeated targets: a write cache cannot establish physical position.
            if (!markLocked(level)) return false;
            worker = new Thread(new Gesture(this, generation, 0), "SerialMotorSettle");
            worker.start();
            return true;
        }
    }
    public int lastLevel() { synchronized (lock) { return lastLevel; } }
    public boolean inhibited() { synchronized (lock) { return inhibited; } }

    /** Existing bounded gesture retained for API compatibility; playback never invokes it. */
    public void sweep() {
        synchronized (lock) {
            if (!allowedLocked() || worker != null) return;
            if (lastLevel != LEVEL_CENTER) { mark(LEVEL_CENTER); return; }
            startLocked(LEVEL_LEFT, 900);
        }
    }
    /** Replace a gesture rather than queuing it; only normal completion may return center. */
    public boolean look(int level) {
        synchronized (lock) {
            if (!allowedLocked() || !validLevel(level) || level == LEVEL_CENTER) return false;
            return startLocked(level, 1600);
        }
    }
    private boolean startLocked(int level, long holdMs) {
        retireLocked();
        if (!allowedLocked() || !markLocked(level)) return false;
        long ticket = generation;
        worker = new Thread(new Gesture(this, ticket, holdMs), "SerialMotorGesture");
        worker.start();
        return true;
    }
    public void cancel() { synchronized (lock) { retireLocked(); } }
    /** Hold is a non-actuating maintenance gate, not an unverified calibration command. */
    public void beginExclusive() { synchronized (lock) { exclusive = true; retireLocked(); } }
    public boolean endExclusive() {
        synchronized (lock) {
            if (closed || inhibited) return false;
            exclusive = false; return true;
        }
    }
    /** Fault latch; only explicit service recovery can create a new scheduler. */
    public void inhibit() { synchronized (lock) { inhibited = true; retireLocked(); } }
    /**
     * Process teardown (service kill, watchdog restart, reboot) must NOT send STOP:
     * the stop frame disables the driver, and the released head is pulled to the far
     * left rest position by the mechanism. Keeping the last preset energized means the
     * head stays where it is across a reboot. Only a real owner handoff calls close().
     */
    public void park() { synchronized (lock) { closed = true; retireLocked(); } }
    public void close() { synchronized (lock) { closed = true; retireLocked(); sendLocked(stopFrame()); } }

    private static final class Gesture implements Runnable {
        private final SerialMotor owner;
        private final long ticket, holdMs;
        Gesture(SerialMotor owner, long ticket, long holdMs) {
            this.owner = owner; this.ticket = ticket; this.holdMs = holdMs;
        }
        @Override public void run() {
            try {
                Thread.sleep(holdMs);
                synchronized (owner.lock) {
                    if (!owner.allowedLocked() || owner.generation != ticket
                            || owner.worker != Thread.currentThread() || Thread.currentThread().isInterrupted()) return;
                    // A failed side write never reaches here. No retry/reference seek on failure.
                    if (holdMs > 0 && !owner.markLocked(LEVEL_CENTER)) return;
                }
                Thread.sleep(1000);
                synchronized (owner.lock) {
                    if (!owner.allowedLocked() || owner.generation != ticket
                            || owner.worker != Thread.currentThread() || Thread.currentThread().isInterrupted()) return;
                    // Deliberately keep the driver enabled after reaching a preset. Disabling it
                    // drops the holding torque and the mechanism falls back to the far-left rest
                    // position, which is exactly the "head sits at the left" symptom.
                    owner.outstanding = true;
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt(); // No recenter on cancel, fault, close or replacement.
            } finally {
                synchronized (owner.lock) {
                    if (owner.generation == ticket && owner.worker == Thread.currentThread()) owner.worker = null;
                }
            }
        }
    }
}
