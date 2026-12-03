package com.iflytek.cae.jni;
/** Exact factory JNI descriptors; loading is explicit in the executable. */
public final class CAEJni {
    public static native int CAENew(String resource, String wake, String audio, String extra, Object target);
    public static native int CAEAudioWrite(int handle, byte[] data, int length);
    public static native int CAEDestroy(int handle);
    public static native void DebugLog(boolean enabled);
}
