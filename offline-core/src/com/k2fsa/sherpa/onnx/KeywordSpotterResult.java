// Minimal JNI facade for sherpa-onnx keyword spotting.
// Field names and types are read by reflection from libsherpa-onnx-jni; do not rename.
package com.k2fsa.sherpa.onnx;

public final class KeywordSpotterResult {
    public final String keyword;
    public final String[] tokens;
    public final float[] timestamps;
    public KeywordSpotterResult(String keyword, String[] tokens, float[] timestamps) {
        this.keyword = keyword; this.tokens = tokens; this.timestamps = timestamps;
    }
}
