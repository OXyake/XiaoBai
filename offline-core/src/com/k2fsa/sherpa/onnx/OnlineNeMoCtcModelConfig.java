// Minimal JNI facade for sherpa-onnx keyword spotting.
// Field names and types are read by reflection from libsherpa-onnx-jni; do not rename.
package com.k2fsa.sherpa.onnx;

public final class OnlineNeMoCtcModelConfig {
    public final String model;
    public OnlineNeMoCtcModelConfig(String model) { this.model = model; }
}
