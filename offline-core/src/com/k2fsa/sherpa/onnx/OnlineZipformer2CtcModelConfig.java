// Minimal JNI facade for sherpa-onnx keyword spotting.
// Field names and types are read by reflection from libsherpa-onnx-jni; do not rename.
package com.k2fsa.sherpa.onnx;

public final class OnlineZipformer2CtcModelConfig {
    public final String model;
    public OnlineZipformer2CtcModelConfig(String model) { this.model = model; }
}
