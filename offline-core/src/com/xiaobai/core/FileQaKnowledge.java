package com.xiaobai.core;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 本机可维护的百科：读 /data/local/tmp/xiaobai-qa.json（question/keywords/answer/face），
 * 热加载，优先于安装包内的 qa.tsv。文件坏了就退回打包词表，绝不中断对话。
 */
public final class FileQaKnowledge implements LocalRouter.Knowledge {
    private static final String TAG = "XiaobaiCore";
    public static final String PATH = "/data/local/tmp/xiaobai-qa.json";
    private static final int MAX_BYTES = 524288;
    private static final long RECHECK_MS = 5000L;
    private static final int DEFAULT_FACE = 136;

    private final File file;
    private final LocalRouter.Knowledge fallback;
    private LocalQa index;
    private long stamp = Long.MIN_VALUE;
    private long nextCheck;

    public FileQaKnowledge(File file, LocalRouter.Knowledge fallback) {
        this.file = file;
        this.fallback = fallback;
    }

    @Override public Decision lookup(String text, boolean woke) {
        LocalQa current = reloadIfChanged();
        if (current != null) {
            LocalQa.Entry entry = current.lookup(text);
            if (entry != null) return new Decision("reply", entry.answer, "", entry.face, woke);
        }
        return fallback == null ? null : fallback.lookup(text, woke);
    }

    private LocalQa reloadIfChanged() {
        long now = System.currentTimeMillis();
        if (now < nextCheck) return index;
        nextCheck = now + RECHECK_MS;
        long size = file.length();
        long modified = file.lastModified();
        long observed = (modified << 20) ^ size;
        if (observed == stamp) return index;
        stamp = observed;
        try {
            LocalQa built = parse(file);
            index = built;
            Log.i(TAG, "QA_FILE_READY rows=" + built.size() + " aliases=" + built.keyCount());
        } catch (Exception e) {
            index = null;
            Log.i(TAG, "QA_FILE_REJECT " + e.getClass().getSimpleName());
        }
        return index;
    }

    private static LocalQa parse(File source) throws Exception {
        if (!source.isFile() || source.length() < 2 || source.length() > MAX_BYTES)
            throw new IOException("size");
        byte[] raw = new byte[(int) source.length()];
        DataInputStream in = new DataInputStream(new FileInputStream(source));
        try { in.readFully(raw); } finally { in.close(); }
        JSONArray rows = new JSONArray(new String(raw, "UTF-8"));
        List<LocalQa.Entry> entries = new ArrayList<LocalQa.Entry>(rows.length());
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String question = row.optString("question", "").trim();
            String answer = row.optString("answer", "").trim();
            if (question.isEmpty() || answer.isEmpty()) continue;
            JSONArray keywords = row.optJSONArray("keywords");
            List<String> aliases = new ArrayList<String>();
            if (keywords != null) {
                for (int k = 0; k < keywords.length(); k++) {
                    String alias = keywords.optString(k, "").trim();
                    if (!alias.isEmpty()) aliases.add(alias);
                }
            }
            if (aliases.isEmpty()) aliases.add(question);
            if (aliases.size() > LocalQa.MAX_KEYWORDS_PER_ENTRY)
                aliases = new ArrayList<String>(aliases.subList(0, LocalQa.MAX_KEYWORDS_PER_ENTRY));
            String[] keys = aliases.toArray(new String[aliases.size()]);
            entries.add(new LocalQa.Entry(question, keys, answer, face(row.optInt("face", 0))));
        }
        if (entries.isEmpty()) throw new IOException("empty");
        if (entries.size() > LocalQa.MAX_ENTRIES) throw new IOException("rows");
        return new LocalQa(entries.toArray(new LocalQa.Entry[entries.size()]));
    }

    /** 只接受硬件认识的表情；其它值一律用默认表情，避免整批被拒。 */
    private static int face(int value) {
        switch (value) {
            case 101: case 102: case 104: case 119: case 120: case 136: case 137: case 141:
                return value;
            default:
                return DEFAULT_FACE;
        }
    }
}
