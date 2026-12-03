package com.xiaobai.weather;

import java.io.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Small private persistent cache; an interrupted write preserves the previous entry. */
public final class WeatherCache implements WeatherEngine.Cache {
    private final File directory;
    public WeatherCache(File directory) throws IOException {
        this.directory = directory;
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("cache_directory");
        directory.setReadable(false, false); directory.setReadable(true, true);
        directory.setWritable(false, false); directory.setWritable(true, true);
        directory.setExecutable(false, false); directory.setExecutable(true, true);
    }
    private static final class JsonFiles implements FilenameFilter {
        public boolean accept(File dir, String name) { return name.endsWith(".json"); }
    }
    private File file(String key) throws IOException {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getBytes("UTF-8"));
            StringBuilder name = new StringBuilder();
            for (byte b : digest) name.append(String.format(java.util.Locale.US, "%02x", b & 255));
            return new File(directory, name.toString() + ".json");
        } catch (NoSuchAlgorithmException e) { throw new IOException(e); }
    }
    public synchronized String get(String key) throws IOException {
        File f = file(key);
        if (!f.isFile() || f.length() > WeatherEngine.MAX_BODY) return null;
        FileInputStream input = new FileInputStream(f);
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream(); byte[] buffer = new byte[4096]; int count;
            while ((count = input.read(buffer)) != -1) {
                if (output.size() + count > WeatherEngine.MAX_BODY) throw new IOException("cache_size");
                output.write(buffer, 0, count);
            }
            return new String(output.toByteArray(), "UTF-8");
        } finally { input.close(); }
    }
    public synchronized void put(String key, String data) throws IOException {
        byte[] bytes = data.getBytes("UTF-8");
        if (bytes.length > WeatherEngine.MAX_BODY) throw new IOException("cache_size");
        File target = file(key), temporary = File.createTempFile("weather-", ".tmp", directory);
        try {
            temporary.setReadable(false, false); temporary.setReadable(true, true);
            temporary.setWritable(false, false); temporary.setWritable(true, true);
            FileOutputStream output = new FileOutputStream(temporary);
            try { output.write(bytes); output.getFD().sync(); } finally { output.close(); }
            if (!temporary.renameTo(target)) throw new IOException("cache_commit");
        } finally { if (temporary.exists()) temporary.delete(); }
        File[] files = directory.listFiles(new JsonFiles());
        if (files != null && files.length > 32) {
            for (int n = files.length; n > 32; n--) {
                int oldest = -1;
                for (int i = 0; i < files.length; i++)
                    if (files[i] != null && (oldest < 0 || files[i].lastModified() < files[oldest].lastModified())) oldest = i;
                if (oldest >= 0) { files[oldest].delete(); files[oldest] = null; }
            }
        }
    }
}
