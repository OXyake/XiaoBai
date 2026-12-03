package com.xiaobai.core;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** Pure numeric tests: no Android, audio files, device or ASR. */
public final class MicFrameStatsHarness {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    private static Map<String, Double> values(String line) {
        Map<String, Double> out = new HashMap<String, Double>();
        check(line.startsWith("MIC_DIAG "), line);
        for (String part : line.substring(9).split(" ")) {
            String[] pair = part.split("=");
            check(pair.length == 2, part);
            double value = Double.parseDouble(pair[1]);
            check(!Double.isNaN(value) && !Double.isInfinite(value), part);
            out.put(pair[0], value);
        }
        return out;
    }
    private static void near(Map<String, Double> m, String key, double expected) {
        check(m.containsKey(key) && Math.abs(m.get(key) - expected) <= 1e-10 * Math.max(1, Math.abs(expected)),
                key + " expected=" + expected + " actual=" + m.get(key));
    }
    private static void set(MicFrameStats stats, String name, long value) throws Exception {
        Field field = MicFrameStats.class.getDeclaredField(name);
        field.setAccessible(true); field.setLong(stats, value);
    }
    private static void numeric() {
        MicFrameStats stats = new MicFrameStats(0);
        Map<String, Double> empty = values(stats.snapshot(0));
        for (String key : new String[]{"reads", "frames", "samples", "dc", "raw_rms", "ac_rms", "raw_peak", "rail_ratio"})
            near(empty, key, 0);
        stats.read(new short[512], 512);
        Map<String, Double> silence = values(stats.snapshot(0));
        near(silence, "frames", 1); near(silence, "samples", 512); near(silence, "raw_rms", 0);
        stats = new MicFrameStats(0);
        short[] pcm = {1000, 1000, 1000, 32767};
        short[] original = pcm.clone();
        stats.read(pcm, 3); // Poison suffix must be ignored.
        check(Arrays.equals(pcm, original), "PCM modified");
        pcm[0] = -32768; // Statistics must not retain the input.
        Map<String, Double> dc = values(stats.snapshot(0));
        near(dc, "dc", 1000); near(dc, "raw_rms", 1000); near(dc, "ac_rms", 0);
        near(dc, "raw_peak", 1000); near(dc, "rail_ratio", 0);
        stats = new MicFrameStats(0);
        stats.read(new short[]{1, 2}, 2);
        Map<String, Double> fractional = values(stats.snapshot(0));
        near(fractional, "dc", 1.5); near(fractional, "raw_rms", Math.sqrt(2.5)); near(fractional, "ac_rms", .5);
    }
    private static void weighted() {
        MicFrameStats stats = new MicFrameStats(0);
        stats.read(new short[]{3, -3}, 2);
        stats.read(new short[]{10, 10, 10, 10, 10, 10}, 6);
        Map<String, Double> m = values(stats.snapshot(0));
        near(m, "samples", 8); near(m, "dc", 7.5);
        near(m, "raw_rms", Math.sqrt(618.0 / 8));
        near(m, "ac_rms", 1.5); // Per-read mean removal, sample weighted.
        near(m, "raw_peak", 10);
    }
    private static void rails() {
        MicFrameStats stats = new MicFrameStats(0);
        stats.read(new short[]{Short.MIN_VALUE, Short.MAX_VALUE, 32766, -32767, 0}, 5);
        Map<String, Double> m = values(stats.snapshot(0));
        near(m, "raw_peak", 32768); near(m, "rail_ratio", .4); near(m, "dc", -.4);
        double energy = (32768.0*32768 + 32767.0*32767*2 + 32766.0*32766) / 5;
        near(m, "raw_rms", Math.sqrt(energy)); near(m, "ac_rms", Math.sqrt(energy - .16));
        stats = new MicFrameStats(0);
        short[] full = new short[512]; Arrays.fill(full, Short.MIN_VALUE);
        for (int i = 0; i < 100; i++) stats.read(full, full.length);
        m = values(stats.snapshot(0));
        near(m, "samples", 51200); near(m, "raw_rms", 32768); near(m, "ac_rms", 0);
        near(m, "dc", -32768); near(m, "rail_ratio", 1);
    }
    private static void counters() {
        MicFrameStats stats = new MicFrameStats(0);
        stats.read(new short[]{30000}, 0); stats.read(new short[]{30000}, -3);
        stats.read(null, 1); stats.read(new short[1], 2);
        stats.read(new short[]{10, 20}, 2); stats.suppressed();
        stats.read(new short[]{30}, 1); stats.epochDropped();
        Map<String, Double> m = values(stats.snapshot(0));
        near(m, "reads", 6); near(m, "frames", 2); near(m, "samples", 3);
        near(m, "read_errors", 4); near(m, "suppressed_frames", 1); near(m, "epoch_drop_reads", 1);
        near(m, "dc", 20); near(m, "raw_peak", 30);
    }
    private static void limiter() {
        MicFrameStats stats = new MicFrameStats(100);
        stats.read(new short[]{123}, 1);
        check(stats.poll(60099) == null, "early first log");
        check(stats.poll(99) == null && stats.poll(-1) == null, "backward clock");
        String first = stats.poll(60100);
        check(first != null, "missing exact boundary");
        near(values(first), "samples", 1); near(values(first), "window_ms", 60000);
        check(stats.poll(60100) == null && stats.poll(120099) == null, "burst log");
        near(values(stats.poll(120100)), "samples", 0);
        stats.read(new short[]{-200}, 1);
        Map<String, Double> late = values(stats.poll(900000));
        near(late, "samples", 1); near(late, "dc", -200); near(late, "window_ms", 779900);
        check(stats.poll(900001) == null, "catch-up burst");
    }
    private static void bounded() throws Exception {
        MicFrameStats stats = new MicFrameStats(0);
        for (Field field : MicFrameStats.class.getDeclaredFields())
            check(field.getType().isPrimitive(), "retained object: " + field.getName());
        for (Field field : MicFrameStats.class.getDeclaredFields())
            if (!Modifier.isStatic(field.getModifiers()) && field.getType() == long.class
                    && !field.getName().equals("lastLogAt") && !field.getName().equals("sum")
                    && !field.getName().equals("squares") && !field.getName().equals("rails"))
                set(stats, field.getName(), MicFrameStats.LIMIT - 1);
        stats.read(new short[]{Short.MIN_VALUE, Short.MAX_VALUE}, 2);
        stats.read(new short[]{Short.MAX_VALUE}, 1);
        stats.read(null, 0); stats.read(null, -1);
        stats.suppressed(); stats.suppressed(); stats.epochDropped(); stats.epochDropped();
        Map<String, Double> m = values(stats.snapshot(0));
        for (String key : new String[]{"reads", "frames", "samples", "read_errors", "suppressed_frames", "epoch_drop_reads"})
            near(m, key, MicFrameStats.LIMIT);
        near(m, "raw_peak", 32768); near(m, "rail_ratio", 1.0 / MicFrameStats.LIMIT);
        near(m, "raw_rms", Math.sqrt(1073741824.0 / MicFrameStats.LIMIT));
        check(stats.poll(60000) != null, "cap blocks logging");
        stats.read(new short[]{7}, 1);
        near(values(stats.snapshot(0)), "samples", 1);
        near(values(stats.snapshot(0)), "dc", 7);
    }
    public static void main(String[] args) throws Exception {
        if (args[0].equals("numeric")) numeric();
        else if (args[0].equals("weighted")) weighted();
        else if (args[0].equals("rails")) rails();
        else if (args[0].equals("counters")) counters();
        else if (args[0].equals("limiter")) limiter();
        else if (args[0].equals("bounded")) bounded();
        else throw new AssertionError(args[0]);
        System.out.println("PASS " + args[0]);
    }
}
