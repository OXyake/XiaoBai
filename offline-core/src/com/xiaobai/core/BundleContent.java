package com.xiaobai.core;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import android.util.Log;

/** Installs only signed APK assets and loads an explicit dated content catalog. */
public final class BundleContent {
    private BundleContent() { }
    public static AssetStore load(Context context, LocalRouter router) throws Exception {
        router.setKnowledge(new FileQaKnowledge(new File(FileQaKnowledge.PATH), null));
        InputStream input = context.getAssets().open("bundle.json");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            byte[] b = new byte[4096]; int n;
            while ((n = input.read(b)) != -1) {
                bytes.write(b, 0, n);
                if (bytes.size() > 32768) throw new IllegalArgumentException("Bundle catalog limit");
            }
        } finally { input.close(); }
        JSONObject bundle = new JSONObject(bytes.toString("UTF-8"));
        JSONArray files = bundle.getJSONArray("files");
        if (files.length() < 7 || files.length() > 128) throw new IllegalArgumentException("Bundle item limit");
        AssetStore store = new AssetStore(new File(context.getFilesDir(), "content"));
        for (int i = 0; i < files.length(); i++) {
            JSONObject file = files.getJSONObject(i); String path = file.getString("file");
            // Optional knowledge failure must not disable wake/stop/media.
            if ("knowledge/qa.tsv".equals(path)) continue;
            InputStream asset = context.getAssets().open(path);
            try { store.install(path, asset, file.getLong("bytes"), file.getString("sha256")); }
            finally { asset.close(); }
        }
        JSONArray music = bundle.getJSONArray("music");
        String[] titles = new String[music.length()]; String[] paths = new String[music.length()];
        for (int i = 0; i < music.length(); i++) {
            JSONObject song = music.getJSONObject(i);
            titles[i] = song.getString("title"); paths[i] = song.getString("file");
            if (!store.resolve(paths[i]).isFile()) throw new IllegalArgumentException("Music asset missing");
        }
        router.setMusicTitles(titles, paths);
        JSONObject weather = bundle.optJSONObject("weather");
        if (weather != null) router.setWeather(weather.getString("city"), weather.getString("date"), weather.getString("summary"));
        loadKnowledge(context, router, store, bundle, files);
        return store;
    }

    private static void loadKnowledge(Context context, LocalRouter router, AssetStore store,
                                      JSONObject bundle, JSONArray files) {
        if (!bundle.has("qa")) return; // Older signed bundles remain supported.
        try {
            JSONObject qa = bundle.getJSONObject("qa");
            if (qa.getInt("schema_version") != 1 || !"knowledge/qa.tsv".equals(qa.getString("file")))
                throw new IllegalArgumentException("QA catalog schema");
            JSONObject entry = null;
            for (int i = 0; i < files.length(); i++) {
                JSONObject candidate = files.getJSONObject(i);
                if ("knowledge/qa.tsv".equals(candidate.getString("file"))) {
                    if (entry != null) throw new IllegalArgumentException("Duplicate QA asset");
                    entry = candidate;
                }
            }
            if (entry == null || entry.getLong("bytes") < 1 || entry.getLong("bytes") > 524288)
                throw new IllegalArgumentException("QA asset limit");
            InputStream asset = context.getAssets().open("knowledge/qa.tsv");
            File file;
            try { file = store.install("knowledge/qa.tsv", asset, entry.getLong("bytes"), entry.getString("sha256")); }
            finally { asset.close(); }
            QaKnowledge index = QaKnowledge.load(new FileInputStream(file));
            if (index.size() != qa.getInt("rows") || index.aliasCount() != qa.getInt("aliases"))
                throw new IllegalArgumentException("QA count mismatch");
            router.setKnowledge(new FileQaKnowledge(new File(FileQaKnowledge.PATH), index));
            Log.i("XiaobaiCore", "QA_READY rows=" + index.size() + " aliases=" + index.aliasCount());
        } catch (Exception e) {
            router.setKnowledge(new FileQaKnowledge(new File(FileQaKnowledge.PATH), null));
            Log.i("XiaobaiCore", "QA_UNAVAILABLE"); // No corpus or request text.
        }
    }
}
