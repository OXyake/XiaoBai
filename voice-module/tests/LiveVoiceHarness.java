package com.xiaobai.voice;

import java.io.*;
import java.security.MessageDigest;
import org.json.JSONObject;

/** CLI-only live evidence runner. Not included in the APK; no transcript logging. */
public final class LiveVoiceHarness {
    private static byte[] read(File file) throws Exception {
        try (FileInputStream input = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[4096]; int n;
            while ((n = input.read(b)) != -1) out.write(b, 0, n);
            return out.toByteArray();
        }
    }
    public static void main(String[] args) throws Exception {
        XfyunEngine engine = new XfyunEngine(new File(args[0]));
        byte[] pcm = read(new File(args[1]));
        long start = System.nanoTime();
        String result = engine.transcribe(pcm, pcm.length);
        long first = (System.nanoTime() - start) / 1000000;
        JSONObject evidence = new JSONObject().put("configured", engine.ready()).put("pcm_bytes", pcm.length)
                .put("elapsed_ms", first).put("recognized_chars", result.length()).put("nonempty", !result.isEmpty());
        if (result.isEmpty()) {
            start = System.nanoTime();
            engine.transcribe(pcm, pcm.length);
            evidence.put("immediate_retry_ms", (System.nanoTime()-start)/1000000);
        }
        if (args.length > 2) {
            String normalized = result.replaceAll("[\\p{P}\\s]", "");
            evidence.put("expected_match", normalized.equals(args[2].replaceAll("[\\p{P}\\s]", "")));
        }
        engine.close();
        System.out.println(evidence.toString());
        if (result.isEmpty() || (args.length > 2 && !evidence.getBoolean("expected_match"))) System.exit(2);
    }
}
