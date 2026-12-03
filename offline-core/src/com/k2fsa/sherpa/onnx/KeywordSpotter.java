// Minimal JNI facade for sherpa-onnx keyword spotting.
// Field names and types are read by reflection from libsherpa-onnx-jni; do not rename.
package com.k2fsa.sherpa.onnx;

public final class KeywordSpotter {
    private long ptr;
    public KeywordSpotter(KeywordSpotterConfig config) {
        System.loadLibrary("onnxruntime");
        System.loadLibrary("sherpa-onnx-jni");
        ptr = newFromFile(config);
        if (ptr == 0) throw new IllegalStateException("KeywordSpotter creation failed");
    }
    public OnlineStream createStream() {
        long p = createStream(ptr, "");
        if (p == 0) throw new IllegalStateException("KeywordSpotter stream creation failed");
        return new OnlineStream(p);
    }
    public void decode(OnlineStream stream) { decode(ptr, stream.getPtr()); }
    public void reset(OnlineStream stream) { reset(ptr, stream.getPtr()); }
    public boolean isReady(OnlineStream stream) { return isReady(ptr, stream.getPtr()); }
    public String result(OnlineStream stream) {
        Object[] arr = getResult(ptr, stream.getPtr());
        return (String) arr[0];
    }
    public void release() {
        if (ptr != 0) { delete(ptr); ptr = 0; }
    }
    private native long newFromFile(KeywordSpotterConfig config);
    private native void delete(long ptr);
    private native long createStream(long ptr, String keywords);
    private native void decode(long ptr, long streamPtr);
    private native void reset(long ptr, long streamPtr);
    private native boolean isReady(long ptr, long streamPtr);
    private native Object[] getResult(long ptr, long streamPtr);
}
