package com.xiaobai.core;

import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import org.json.JSONObject;

/**
 * voice-config.json 热加载。文件缺失或解析失败 = 云端对话能力关闭，等同于旧行为。
 * 读取路径按顺序：应用私有 files/ 优先，其次 /data/local（免 root 覆盖调试）。
 */
public final class VoiceConfig {
    private static final String TAG = "XiaobaiCore";
    private static final String[] PATHS = {
        "/data/data/com.xiaobai.core/files/voice-config.json",
        "/data/local/xiaobai-voice/config.json"
    };
    private final String path;
    private long stamp = -1L;
    private JSONObject root;

    private VoiceConfig(String path) { this.path = path; }

    public static VoiceConfig load() {
        for (String p : PATHS) {
            File f = new File(p);
            if (f.isFile() && f.canRead()) return new VoiceConfig(p);
        }
        return new VoiceConfig(null);
    }

    public String source() { return path; }

    /** 调试自测：配置里写 selftest 文本，服务启动后自动问一句（等同于真人说话）。 */
    public String selfTest() {
        JSONObject r = root();
        return r == null ? "" : r.optString("selftest", "");
    }

    private synchronized JSONObject root() {
        if (path == null) return null;
        File f = new File(path);
        if (!f.isFile() || !f.canRead()) return null;
        long t = f.lastModified();
        if (root != null && t == stamp) return root;
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            byte[] buf = new byte[(int) Math.min(16384L, f.length() + 1L)];
            int n = in.read(buf);
            String text = new String(buf, 0, Math.max(0, n), "UTF-8");
            root = new JSONObject(text);
            stamp = t;
            return root;
        } catch (Exception e) {
            Log.i(TAG, "VOICE_CONFIG bad path=" + path + " err=" + e.getClass().getSimpleName());
            root = null;
            stamp = t;
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) { }
        }
    }

    private JSONObject llm() {
        JSONObject r = root();
        if (r == null) return null;
        JSONObject l = r.optJSONObject("llm");
        return l == null ? null : l;
    }

    public boolean chatEnabled() {
        JSONObject l = llm();
        return l != null && l.optBoolean("enabled", false);
    }

    public String chatUrl() {
        JSONObject l = llm();
        String u = l == null ? "" : l.optString("url", "");
        return u;
    }

    public int maxChars() {
        JSONObject l = llm();
        int v = l == null ? 60 : l.optInt("max_chars", 60);
        return v < 12 ? 12 : (v > 120 ? 120 : v);
    }

    public int readTimeoutMs() {
        JSONObject l = llm();
        int v = l == null ? 4500 : l.optInt("read_timeout_ms", 4500);
        return v < 1200 ? 1200 : (v > 15000 ? 15000 : v);
    }

    public int connectTimeoutMs() {
        JSONObject l = llm();
        int v = l == null ? 1500 : l.optInt("connect_timeout_ms", 1500);
        return v < 300 ? 300 : (v > 5000 ? 5000 : v);
    }

    /** 直连智谱模式：设备自己带 key、自己出网，不依赖任何局域网主机。 */
    public boolean direct() {
        JSONObject l = llm();
        if (l == null) return false;
        if ("direct".equals(l.optString("mode", ""))) return true;
        return l.optString("url", "").length() == 0 && apiKeyFile().length() > 0;
    }

    public String apiKeyFile() {
        JSONObject l = llm();
        String p = l == null ? "" : l.optString("api_key_file", "");
        return p == null ? "" : p;
    }

    public String model() {
        JSONObject l = llm();
        String m = l == null ? "" : l.optString("model", "");
        return m == null || m.length() == 0 ? "glm-4-flash" : m;
    }

    public String endpoint() {
        JSONObject l = llm();
        String u = l == null ? "" : l.optString("endpoint", "");
        return u == null || u.length() == 0
                ? "https://open.bigmodel.cn/api/paas/v4/chat/completions" : u;
    }

    public String persona() {
        JSONObject l = llm();
        String s = l == null ? "" : l.optString("persona", "");
        return s == null ? "" : s;
    }
}
