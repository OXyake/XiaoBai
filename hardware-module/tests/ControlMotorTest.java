package com.xiaobai.hardware;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Deterministic transport assertions; never opens a robot device. */
public final class ControlMotorTest {
    private static final class Sink implements SerialMotor.Transport {
        final List<byte[]> writes = new ArrayList<byte[]>();
        boolean fail;
        public synchronized boolean write(byte[] frame) {
            if (fail) return false;
            writes.add(frame.clone()); notifyAll(); return true;
        }
        synchronized int count() { return writes.size(); }
        synchronized byte[] last() { return writes.get(writes.size() - 1); }
        synchronized void await(int count) throws Exception {
            long end = System.currentTimeMillis() + 2000;
            while (writes.size() < count && System.currentTimeMillis() < end) wait(20);
            check(writes.size() >= count, "expected transport write " + count);
        }
    }
    private static void check(boolean ok, String why) { if (!ok) throw new AssertionError(why); }
    private static boolean mark(byte[] frame, int level) { return frame.length == 8 && frame[4] == 2 && frame[5] == level; }
    private static boolean off(byte[] frame) { return frame.length == 8 && frame[4] == 1 && frame[5] == 3 && frame[6] == 1; }

    public static void main(String[] args) throws Exception {
        String mode = args[0];
        Sink sink = new Sink();
        SerialMotor motor = new SerialMotor(sink);
        if ("default-safety".equals(mode)) {
            check(!motor.center(), "default center blocked without calibrated reference");
            check(!motor.look(1) && !motor.look(3), "default look blocked");
            for (int level = 1; level <= 3; level++) check(!motor.mark(level), "default preset blocked");
            motor.sweep();
            check(!motor.endExclusive(), "release cannot authorize motion");
            motor.beginExclusive();
            check(!motor.endExclusive(), "hold then release cannot authorize motion");
            check(!motor.center() && !motor.look(3) && !motor.mark(1), "release leaves motion blocked");
            motor.sweep(); motor.cancel();
            Thread.sleep(1800);
            check(sink.count() == 0, "no enable, preset, or delayed writes");
        } else if ("cancel".equals(mode)) {
            check(motor.look(SerialMotor.LEVEL_LEFT), "look accepted"); sink.await(2);
            motor.cancel(); int stopped = sink.count();
            check(off(sink.last()), "active cancel emits off, never center");
            Thread.sleep(1750);
            check(sink.count() == stopped, "cancelled worker cannot later recenter");
            check(motor.lastLevel() == SerialMotor.LEVEL_LEFT, "request cache is not falsely changed to center");
            motor.cancel(); check(sink.count() == stopped, "idle cancel has no serial side effects");
        } else if ("replacement".equals(mode)) {
            check(motor.look(SerialMotor.LEVEL_LEFT), "first look"); sink.await(2);
            check(motor.look(SerialMotor.LEVEL_RIGHT), "new look supersedes old generation"); sink.await(5);
            check(mark(sink.last(), SerialMotor.LEVEL_RIGHT), "new target wins");
            Thread.sleep(700); check(mark(sink.last(), SerialMotor.LEVEL_RIGHT), "old worker cannot center new gesture");
            Thread.sleep(1100); check(mark(sink.last(), SerialMotor.LEVEL_CENTER), "normal new gesture still returns center");
            int count = sink.count(); Thread.sleep(150); check(sink.count() == count, "no zombie writes");
        } else if ("explicit-center".equals(mode)) {
            check(motor.look(SerialMotor.LEVEL_LEFT), "look"); sink.await(1);
            check(motor.center(), "explicit center supersedes look");
            int count = sink.count(); Thread.sleep(1750);
            check(sink.count() == count + 1 && off(sink.last()), "center settles then disables, no old gesture writes");
            count = sink.count();
            check(motor.center() && sink.count() > count && mark(sink.last(), SerialMotor.LEVEL_CENTER), "repeated center really writes; cache is not feedback");
        } else if ("exclusive".equals(mode)) {
            check(motor.look(SerialMotor.LEVEL_LEFT), "look"); sink.await(1);
            motor.beginExclusive(); int count = sink.count();
            check(off(sink.last()), "exclusive entry retires active move");
            check(!motor.look(SerialMotor.LEVEL_RIGHT) && !motor.center() && !motor.mark(SerialMotor.LEVEL_LEFT), "all ordinary motion blocked during exclusive hold");
            Thread.sleep(1750); check(sink.count() == count, "no center from retired worker");
            check(motor.endExclusive(), "release hold"); check(sink.count() == count, "release itself does not actuate");
            check(motor.center(), "explicit motion allowed after release");
        } else if ("fault".equals(mode)) {
            check(motor.look(3), "look"); sink.await(1);
            motor.inhibit(); int count = sink.count();
            check(off(sink.last()), "fault requests off, not reference seeking");
            check(!motor.center() && !motor.look(1), "fault latched");
            Thread.sleep(1750); check(sink.count() == count, "fault cannot recenter");
            check(!motor.endExclusive(), "ordinary hold release cannot clear fault");
        } else if ("io-failure".equals(mode)) {
            sink.fail = true; check(!motor.look(3), "first failed write reported synchronously");
            sink.fail = false;
            check(!motor.center(), "transport failure inhibits subsequent moves");
            check(sink.count() == 0, "failed side never schedules an automatic center");
        } else if ("close".equals(mode)) {
            check(motor.look(3), "look"); sink.await(1);
            motor.close(); int count = sink.count();
            check(off(sink.last()), "close stops outstanding task without center");
            Thread.sleep(1750); check(sink.count() == count, "closed old worker has no writes");
            check(!motor.center() && !motor.look(1), "closed object rejects motion");
        } else if ("startup".equals(mode)) {
            check(sink.count() == 0, "constructor never actuates"); motor.cancel(); motor.close();
            check(sink.count() == 0, "idle lifecycle never actuates");
        } else throw new AssertionError(mode);
        motor.close();
        System.out.println("PASS " + mode);
    }
}
