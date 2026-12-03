package com.xiaobai.player;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import org.json.JSONObject;

/** Narrow loopback bridge: never grants the app arbitrary root access. */
public final class HardwareMixer {
    private static final String ENDPOINT = "http://127.0.0.1:8766/cgi-bin/mixer";

    private HardwareMixer() {}

    public static boolean apply(int step) {
        if (step < 3 || step > 15) return false;
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            conn = (HttpURLConnection)new URL(ENDPOINT + "?step=" + step).openConnection();
            conn.setConnectTimeout(800);
            conn.setReadTimeout(2000);
            if (conn.getResponseCode() != 200) return false;
            in = conn.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[512];
            int count;
            while ((count = in.read(b)) > 0) {
                out.write(b, 0, count);
                if (out.size() > 4096) return false;
            }
            JSONObject json = new JSONObject(out.toString("UTF-8"));
            return json.optBoolean("ok", false)
                    && json.optInt("step", -1) == step
                    && json.optInt("lineout", -1) == (step * 31) / 15
                    && json.optInt("master", -1) == (step * 63) / 15;
        } catch (Exception e) {
            return false;
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) {}
            if (conn != null) conn.disconnect();
        }
    }
}
