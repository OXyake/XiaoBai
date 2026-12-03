package com.xiaobai.player;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import org.json.JSONObject;

/** Fixed, readback-verified codec profile over a private loopback bridge. */
public final class AudioProfile {
    private AudioProfile() {}
    public static boolean apply(int step) {
        if (step < 3 || step > 15) return false;
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            conn = (HttpURLConnection)new URL("http://127.0.0.1:8766/cgi-bin/audio_profile?step=" + step).openConnection();
            conn.setConnectTimeout(800);
            conn.setReadTimeout(2500);
            if (conn.getResponseCode() != 200) return false;
            in = conn.getInputStream();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[512];
            int n;
            while ((n = in.read(buffer)) > 0) {
                bytes.write(buffer, 0, n);
                if (bytes.size() > 4096) return false;
            }
            JSONObject json = new JSONObject(bytes.toString("UTF-8"));
            return json.optBoolean("ok", false) && json.optInt("step", -1) == step
                    && json.optInt("lineout", -1) == step * 31 / 15
                    && json.optInt("master", -1) == step * 63 / 15
                    && json.optInt("mic_boost", -1) == 4
                    && json.optInt("adc_gain", -1) == 5
                    && json.optInt("mic_mixer", -1) == 5;
        } catch (Exception ignored) { return false; }
        finally {
            if (in != null) try { in.close(); } catch (Exception ignored) {}
            if (conn != null) conn.disconnect();
        }
    }
}
