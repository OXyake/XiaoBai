package com.xiaobai.core;

import java.io.File;
import java.io.FileOutputStream;

/**
 * 当前曲目名的跨进程广播。
 *
 * <p>媒体位置和时长由音频模块每秒写 now.json（它持有 MediaPlayer）；曲目名只有核心知道
 * （点歌结果是模型/接口给的标题，本地资源是文件名）。所以两者分文件写进同一个共享目录，
 * 由 8080 屏幕侧的 musicshow 合并显示。</p>
 *
 * <p>只写标题：不写 URL、不写歌词、不写任何凭证。</p>
 */
final class NowPlaying {
    static final String DIR = "/data/local/tmp/xiaobai-now";
    private static final String TITLE_FILE = "title.json";

    private NowPlaying() { }

    static void write(String title) {
        if (title == null || title.length() == 0) return;
        File dir = new File(DIR);
        dir.mkdirs();
        File f = new File(dir, TITLE_FILE);
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(f);
            out.write(("{\"title\":\"" + escape(title) + "\"}").getBytes("UTF-8"));
            out.close();
            out = null;
            f.setReadable(true, false);
        } catch (Exception ignored) {
        } finally {
            if (out != null) try { out.close(); } catch (Exception ignored) { }
        }
    }

    static void clear() {
        try { new File(DIR, TITLE_FILE).delete(); } catch (RuntimeException ignored) { }
    }

    /** 本地资源名转成人话：stories/story_xiaohongmao.mp3 -> 小红帽。 */
    static String pretty(String relative) {
        if (relative == null) return "";
        String name = relative;
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        if (name.startsWith("story_")) name = name.substring(6);
        if ("guitusaipao".equals(name)) return "龟兔赛跑";
        if ("sanzhixiaozhu".equals(name)) return "三只小猪";
        if ("wuyasheshui".equals(name)) return "乌鸦喝水";
        if ("xiaohongmao".equals(name)) return "小红帽";
        if ("xiaomaguoghe".equals(name)) return "小马过河";
        return name;
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
