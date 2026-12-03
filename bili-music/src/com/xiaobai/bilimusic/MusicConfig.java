package com.xiaobai.bilimusic;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Dynamic configuration for music sources and credentials.
 * Credentials (such as Navidrome password) MUST be loaded dynamically from
 * external configuration files or preferences, and NEVER hardcoded.
 * Fully compatible with Android 4.4 (API 19) and Java 7.
 */
public final class MusicConfig {
    public static final String DEFAULT_NAVIDROME_BASE_URL = "http://192.168.124.245:4533";
    public static final String DEFAULT_NAVIDROME_USER = "yake";
    public static final String DEFAULT_LOCAL_MUSIC_DIR = "/sdcard/Music";
    public static final String DEFAULT_LOCAL_CACHE_DIR = "/sdcard/xiaobai/music_cache";

    private final File privateFile;
    private String navidromeBaseUrl;
    private String navidromeUser;
    private String navidromePassword;
    private String localMusicDir;
    private String localCacheDir;

    private boolean localEnabled;
    private boolean biliEnabled;
    private boolean navidromeEnabled;
    private boolean neteaseEnabled;
    private boolean qqMusicEnabled;

    public MusicConfig() {
        this(null);
    }

    private MusicConfig(File privateFile) {
        this.privateFile = privateFile;
        this.navidromeBaseUrl = DEFAULT_NAVIDROME_BASE_URL;
        this.navidromeUser = DEFAULT_NAVIDROME_USER;
        this.navidromePassword = ""; // Never hardcoded! Loaded dynamically.
        this.localMusicDir = DEFAULT_LOCAL_MUSIC_DIR;
        this.localCacheDir = DEFAULT_LOCAL_CACHE_DIR;

        this.localEnabled = true;
        this.biliEnabled = true;
        this.navidromeEnabled = true;
        this.neteaseEnabled = true;
        this.qqMusicEnabled = true;
    }

    public synchronized String getNavidromeBaseUrl() {
        return navidromeBaseUrl;
    }

    public synchronized void setNavidromeBaseUrl(String url) {
        if (url != null && !url.trim().isEmpty()) {
            this.navidromeBaseUrl = url.trim();
        }
    }

    public synchronized String getNavidromeUser() {
        return navidromeUser;
    }

    public synchronized void setNavidromeUser(String user) {
        if (user != null && !user.trim().isEmpty()) {
            this.navidromeUser = user.trim();
        }
    }

    public synchronized String getNavidromePassword() {
        return navidromePassword;
    }

    public synchronized void setNavidromePassword(String password) {
        this.navidromePassword = password != null ? password : "";
    }

    public synchronized String getLocalMusicDir() {
        return localMusicDir;
    }

    public synchronized void setLocalMusicDir(String dir) {
        if (dir != null && !dir.trim().isEmpty()) {
            this.localMusicDir = dir.trim();
        }
    }

    public synchronized String getLocalCacheDir() {
        return localCacheDir;
    }

    public synchronized void setLocalCacheDir(String dir) {
        if (dir != null && !dir.trim().isEmpty()) {
            this.localCacheDir = dir.trim();
        }
    }

    public synchronized boolean isLocalEnabled() {
        return localEnabled;
    }

    public synchronized void setLocalEnabled(boolean enabled) {
        this.localEnabled = enabled;
    }

    public synchronized boolean isBiliEnabled() {
        return biliEnabled;
    }

    public synchronized void setBiliEnabled(boolean enabled) {
        this.biliEnabled = enabled;
    }

    public synchronized boolean isNavidromeEnabled() {
        return navidromeEnabled;
    }

    public synchronized void setNavidromeEnabled(boolean enabled) {
        this.navidromeEnabled = enabled;
    }

    public synchronized boolean isNeteaseEnabled() {
        return neteaseEnabled;
    }

    public synchronized void setNeteaseEnabled(boolean enabled) {
        this.neteaseEnabled = enabled;
    }

    public synchronized boolean isQqMusicEnabled() {
        return qqMusicEnabled;
    }

    public synchronized void setQqMusicEnabled(boolean enabled) {
        this.qqMusicEnabled = enabled;
    }

    /**
     * Checks if Navidrome has sufficient configuration to execute authenticated requests.
     */
    public synchronized boolean isNavidromeReady() {
        return navidromeEnabled
                && navidromeBaseUrl != null && !navidromeBaseUrl.isEmpty()
                && navidromeUser != null && !navidromeUser.isEmpty()
                && navidromePassword != null && !navidromePassword.isEmpty();
    }

    /**
     * Loads configuration from standard system candidate paths.
     */
    public static MusicConfig loadDefault() {
        File privateFile = new File("/data/data/com.xiaobai.bilimusic/music_config.json");
        return loadDefault(privateFile, new File("/sdcard/xiaobai/music_config.json"), privateFile, new File("/sdcard/music_config.json"),
                new File("/root/work/xiaobai-ai/music_config.json"));
    }

    static MusicConfig loadDefault(File privateFile, File... candidates) {
        MusicConfig config = new MusicConfig(privateFile);
        for (File f : candidates) {
            if (f.isFile() && f.canRead()) {
                try {
                    config.loadFromFile(f);
                    break;
                } catch (Exception ignored) { }
            }
        }
        return config;
    }

    /** Bookmark lookup reads only the app-private file, never an external override or stale password. */
    MusicConfig forBookmark() throws IOException, JSONException {
        if (privateFile == null) return this; // Explicitly supplied in-memory configuration.
        MusicConfig current = new MusicConfig();
        current.loadFromFile(privateFile);
        return current;
    }

    /** Loads and merges settings from a JSON file. */
    public synchronized void loadFromFile(File file) throws IOException, JSONException {
        if (file == null || !file.isFile()) {
            throw new IOException("File does not exist: " + file);
        }
        InputStream in = new FileInputStream(file);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[2048];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            String content = new String(out.toByteArray(), "UTF-8");
            loadFromJson(content);
        } finally {
            try { in.close(); } catch (IOException ignored) { }
        }
    }

    /**
     * Parses JSON configuration string and updates settings.
     */
    public synchronized void loadFromJson(String jsonStr) throws JSONException {
        if (jsonStr == null || jsonStr.trim().isEmpty()) return;
        JSONObject json = new JSONObject(jsonStr);

        if (json.has("navidrome")) {
            JSONObject navi = json.getJSONObject("navidrome");
            if (navi.has("base_url")) setNavidromeBaseUrl(navi.getString("base_url"));
            if (navi.has("user")) setNavidromeUser(navi.getString("user"));
            if (navi.has("password")) setNavidromePassword(navi.getString("password"));
            if (navi.has("enabled")) setNavidromeEnabled(navi.getBoolean("enabled"));
        } else {
            if (json.has("navidrome_base_url")) setNavidromeBaseUrl(json.getString("navidrome_base_url"));
            if (json.has("navidrome_user")) setNavidromeUser(json.getString("navidrome_user"));
            if (json.has("navidrome_password")) setNavidromePassword(json.getString("navidrome_password"));
            if (json.has("navidrome_enabled")) setNavidromeEnabled(json.getBoolean("navidrome_enabled"));
        }

        if (json.has("local_music_dir")) setLocalMusicDir(json.getString("local_music_dir"));
        if (json.has("local_cache_dir")) setLocalCacheDir(json.getString("local_cache_dir"));
        if (json.has("local_enabled")) setLocalEnabled(json.getBoolean("local_enabled"));
        if (json.has("bili_enabled")) setBiliEnabled(json.getBoolean("bili_enabled"));
        if (json.has("netease_enabled")) setNeteaseEnabled(json.getBoolean("netease_enabled"));
        if (json.has("qqmusic_enabled")) setQqMusicEnabled(json.getBoolean("qqmusic_enabled"));
    }

    /**
     * Serializes current configuration to JSONObject.
     */
    public synchronized JSONObject toJson(boolean maskPassword) {
        JSONObject obj = new JSONObject();
        try {
            JSONObject navi = new JSONObject();
            navi.put("base_url", navidromeBaseUrl);
            navi.put("user", navidromeUser);
            navi.put("password", maskPassword ? "******" : navidromePassword);
            navi.put("enabled", navidromeEnabled);
            navi.put("ready", isNavidromeReady());
            obj.put("navidrome", navi);

            obj.put("local_music_dir", localMusicDir);
            obj.put("local_cache_dir", localCacheDir);
            obj.put("local_enabled", localEnabled);
            obj.put("bili_enabled", biliEnabled);
            obj.put("netease_enabled", neteaseEnabled);
            obj.put("qqmusic_enabled", qqMusicEnabled);
        } catch (JSONException ignored) { }
        return obj;
    }
}
