package com.iflytek.alsa.jni;
/** Exact factory JNI descriptors; no factory application classes. */
public final class AlsaJni {
    public static native int pcm_open(int card, int rate, Object target);
    public static native int pcm_buffer_size(int handle);
    public static native int pcm_start_record(int bytes, int queueBytes);
    public static native int pcm_read(byte[] data, int length);
    public static native int pcm_close(int handle);
    public static native void showJniLog(boolean enabled);
}
