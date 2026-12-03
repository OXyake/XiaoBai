// Minimal JNI facade for sherpa-onnx keyword spotting.
// Field names and types are read by reflection from libsherpa-onnx-jni; do not rename.
package com.k2fsa.sherpa.onnx;

public final class FeatureConfig {
    public final int sampleRate;
    public final int featureDim;
    public final float dither;
    public FeatureConfig(int sampleRate, int featureDim, float dither) {
        this.sampleRate = sampleRate; this.featureDim = featureDim; this.dither = dither;
    }
}
