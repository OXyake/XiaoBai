// Minimal JNI facade for sherpa-onnx keyword spotting.
// Field names and types are read by reflection from libsherpa-onnx-jni; do not rename.
package com.k2fsa.sherpa.onnx;

public final class OnlineStream {
    private long ptr;
    OnlineStream(long ptr) { this.ptr = ptr; }
    long getPtr() { return ptr; }
    public void acceptWaveform(float[] samples, int sampleRate) {
        if (ptr != 0) acceptWaveform(ptr, samples, sampleRate);
    }
    public void release() {
        if (ptr != 0) { delete(ptr); ptr = 0; }
    }
    private native void acceptWaveform(long ptr, float[] samples, int sampleRate);
    private native void delete(long ptr);
}
