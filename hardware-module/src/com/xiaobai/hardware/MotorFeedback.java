package com.xiaobai.hardware;

/** Validated coarse firmware feedback. These codes do NOT measure degrees. */
final class MotorFeedback {
    /** Bounded resynchronizer for observed six-byte RX records, not the TX format. */
    static final class Stream {
        private String pending = "";
        java.util.List<MotorFeedback> accept(String hex) {
            java.util.List<MotorFeedback> result = new java.util.ArrayList<MotorFeedback>();
            if (hex == null || hex.length() > 2048 || (hex.length() & 1) != 0) { pending = ""; return result; }
            for (int i = 0; i < hex.length(); i++) if (Character.digit(hex.charAt(i), 16) < 0) { pending = ""; return result; }
            pending += hex.toLowerCase(java.util.Locale.US);
            while (pending.length() >= 12) {
                MotorFeedback value = parse(pending.substring(0, 12));
                if (value != null) { result.add(value); pending = pending.substring(12); }
                else pending = pending.substring(2);
            }
            return result;
        }
    }
    final String raw;
    final int preset;
    final boolean protection;
    private MotorFeedback(String raw, int preset, boolean protection) {
        this.raw = raw; this.preset = preset; this.protection = protection;
    }
    static MotorFeedback parse(String hex) {
        if (hex == null || hex.length() != 12) return null;
        int[] bytes = new int[6];
        for (int i = 0; i < bytes.length; i++) {
            int hi = Character.digit(hex.charAt(2 * i), 16);
            int lo = Character.digit(hex.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) return null;
            bytes[i] = hi * 16 + lo;
            if (bytes[i] > 9) return null;
        }
        if (bytes[0] != 0 || bytes[1] != 4 || bytes[2] != 2
                || (bytes[0] ^ bytes[1] ^ bytes[2] ^ bytes[3] ^ bytes[4]) != bytes[5]) return null;
        StringBuilder code = new StringBuilder(6);
        for (int value : bytes) code.append(value);
        String raw = code.toString();
        boolean protection = bytes[3] == 3 || raw.equals("042035") || raw.equals("042042")
                || raw.equals("042053") || raw.equals("042060") || raw.equals("042071")
                || raw.equals("042024") || raw.equals("042017");
        int preset = bytes[3] == 1 && bytes[4] >= 1 && bytes[4] <= 7 ? bytes[4] : 0;
        return new MotorFeedback(raw, preset, protection);
    }
}
