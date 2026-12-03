package com.xiaobai.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.regex.Pattern;

/** Only bundled, hash-verified data under an app-private directory. */
public final class AssetStore {
    private static final Pattern PATH = Pattern.compile("(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)+");
    private final File root;

    public AssetStore(File directory) throws IOException {
        root = directory.getCanonicalFile();
        if (!root.isDirectory() && !root.mkdirs()) throw new IOException("Private storage missing");
    }

    public File resolve(String relative) throws IOException {
        if (relative == null || relative.length() > 160 || !PATH.matcher(relative).matches())
            throw new IllegalArgumentException("Invalid relative bundled path");
        File file = new File(root, relative);
        File canonical = file.getCanonicalFile();
        if (!canonical.getPath().startsWith(root.getPath() + File.separator)
                || !file.getAbsolutePath().equals(canonical.getAbsolutePath()))
            throw new IOException("Private asset path changed");
        return canonical;
    }

    public synchronized File install(String relative, InputStream input, long bytes, String sha) throws IOException {
        File target = resolve(relative);
        if (bytes < 1 || bytes > 24000000 || sha == null || !sha.matches("[a-f0-9]{64}"))
            throw new IOException("Invalid bundled asset metadata");
        File parent = target.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Asset directory missing");
        resolve(relative);
        if (target.isFile() && target.length() == bytes && sha.equals(digest(target))) {
            try {
                if (!target.setReadable(false, false) || !target.setWritable(false, false)
                        || !target.setExecutable(false, false)
                        || !target.setReadable(true, true) || !target.setWritable(true, true))
                    throw new IOException("Cached asset private permissions failed");
                return target;
            } finally { input.close(); }
        }
        File temporary = File.createTempFile("asset-", ".part", parent);
        try {
            if (!temporary.setReadable(false, false) || !temporary.setWritable(false, false)
                    || !temporary.setReadable(true, true) || !temporary.setWritable(true, true))
                throw new IOException("Asset private permissions failed");
            MessageDigest hash = hash();
            long written = 0;
            FileOutputStream out = new FileOutputStream(temporary);
            try {
                byte[] buffer = new byte[16384];
                int n;
                while ((n = input.read(buffer)) != -1) {
                    written += n;
                    if (written > bytes) throw new IOException("Bundled asset length exceeded");
                    out.write(buffer, 0, n);
                    hash.update(buffer, 0, n);
                }
                out.getFD().sync();
            } finally { out.close(); }
            if (written != bytes || !sha.equals(hex(hash.digest()))) throw new IOException("Bundled asset integrity failed");
            resolve(relative);
            if (!temporary.renameTo(target)) throw new IOException("Atomic asset activation failed");
            return target;
        } finally { input.close(); if (temporary.exists()) temporary.delete(); }
    }

    public static String digest(File file) throws IOException {
        MessageDigest hash = hash();
        FileInputStream input = new FileInputStream(file);
        try {
            byte[] buffer = new byte[16384]; int n;
            while ((n = input.read(buffer)) != -1) hash.update(buffer, 0, n);
        } finally { input.close(); }
        return hex(hash.digest());
    }
    private static MessageDigest hash() throws IOException {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IOException("SHA-256 missing", e); }
    }
    private static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder();
        for (byte b : bytes) { int value = b & 255; if (value < 16) text.append('0'); text.append(Integer.toHexString(value)); }
        return text.toString();
    }
}
