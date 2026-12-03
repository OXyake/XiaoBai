package com.xiaobai.core;

/** One resident local model; bounded utterances get independent decoder state. */
public final class NativeAsr implements AutoCloseable {
    static { System.loadLibrary("xiaobai_asr"); }
    private long handle;

    public NativeAsr(String directory) {
        if (directory == null || directory.length() == 0) throw new IllegalArgumentException("modelDir");
        handle = create(directory);
        if (handle == 0) throw new IllegalStateException("Local ASR is unavailable");
    }

    public synchronized String decode(short[] pcm, int count) {
        if (handle == 0) throw new IllegalStateException("Local ASR closed");
        if (pcm == null || count < 1 || count > 128000 || count > pcm.length)
            throw new IllegalArgumentException("Invalid bounded PCM");
        return decodeNative(handle, pcm, count);
    }

    @Override public synchronized void close() {
        if (handle != 0) { destroy(handle); handle = 0; }
    }
    private static native long create(String directory);
    private static native String decodeNative(long handle, short[] pcm, int count);
    private static native void destroy(long handle);
}
