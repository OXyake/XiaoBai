package com.xiaobai.hardware;

import java.io.File;
import java.io.FileInputStream;

/** Host-only assertions for the calibrated serial motor; no device access. */
public final class SerialMotorTest {
    static int checks;
    static void check(boolean ok, String why) { checks++; if (!ok) throw new AssertionError(why); }
    static String bytes(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format("%02x,", x)); return s.toString(); }

    public static void main(String[] args) throws Exception {
        String mode = args.length > 0 ? args[0] : "all";
        if ("frames".equals(mode) || "all".equals(mode)) {
            for (int level = 1; level <= 3; level++) {
                byte[] f = SerialMotor.frame(level);
                byte xor = (byte) (0x00 ^ 0x03 ^ 0x02 ^ level);
                byte[] want = {(byte)0x55, (byte)0xAA, 0x00, 0x03, 0x02, (byte)level, xor, 0x0D};
                check(bytes(f).equals(bytes(want)), "frame level " + level + ": " + bytes(f));
            }
            for (int bad : new int[]{0, 4, 5, 7, -1, 90, 270}) {
                boolean thrown = false;
                try { SerialMotor.frame(bad); } catch (IllegalArgumentException e) { thrown = true; }
                check(thrown, "level " + bad + " rejected");
                check(!SerialMotor.validLevel(bad), "validLevel rejects " + bad);
            }
            check(SerialMotor.validLevel(1) && SerialMotor.validLevel(2) && SerialMotor.validLevel(3), "calibrated levels valid");
        }
        if ("mark".equals(mode) || "all".equals(mode)) {
            File temp = File.createTempFile("motor-ok", ".bin");
            SerialMotor motor = new SerialMotor(temp);
            check(motor.lastLevel() == SerialMotor.LEVEL_CENTER, "starts centered");
            check(motor.mark(3), "mark writes");
            byte[] got = new byte[8];
            try (FileInputStream in = new FileInputStream(temp)) { check(in.read(got) == 8, "eight bytes"); }
            check(bytes(got).equals(bytes(SerialMotor.frame(3))), "device received mark(3) frame");
            check(motor.lastLevel() == 3, "lastLevel tracked");
            check(motor.center(), "center writes");
            try (FileInputStream in = new FileInputStream(temp)) { in.read(got); }
            check(bytes(got).equals(bytes(SerialMotor.frame(2))), "center sends level 2");
            check(!new SerialMotor(new File(temp.getParentFile(), "missing-dir/motor.bin")).mark(2), "unwritable device fails closed");
            check(!motor.mark(7) && !motor.mark(0), "uncalibrated levels never written");
            temp.delete();
        }
        if ("sweep".equals(mode) || "all".equals(mode)) {
            File temp = File.createTempFile("motor-sweep", ".bin");
            SerialMotor motor = new SerialMotor(temp);
            motor.sweep();
            Thread.sleep(150);
            check(motor.lastLevel() == 3, "sweep looks left first");
            motor.sweep(); // busy: a second request must not queue a loop
            Thread.sleep(1900);
            check(motor.lastLevel() == 2, "sweep returns to center");
            motor.mark(3);
            Thread.sleep(1100); // Explicit preset now has a bounded driver-off settle task.
            motor.sweep(); // off-center head goes home only
            Thread.sleep(900);
            check(motor.lastLevel() == 2, "off-center sweep returns home");
            motor.cancel(); // no worker: must not touch state
            check(motor.lastLevel() == 2, "cancel without worker is inert");
            motor.close();
            check(!motor.mark(2), "closed motor writes nothing");
            motor.sweep();
            Thread.sleep(120);
            check(motor.lastLevel() == 2, "closed motor never gestures");
            temp.delete();
        }
        if ("cancel".equals(mode) || "all".equals(mode)) {
            File temp = File.createTempFile("motor-cancel", ".bin");
            SerialMotor motor = new SerialMotor(temp);
            motor.mark(3);
            Thread.sleep(1100);
            motor.sweep(); // home-only branch sends 2, then settles with no cancel recenter
            Thread.sleep(120);
            motor.cancel();
            Thread.sleep(400);
            check(motor.lastLevel() == 2, "cancelled sweep leaves head centered");
            motor.close();
            temp.delete();
        }
        System.out.println("PASS " + mode + " checks=" + checks);
    }
}
