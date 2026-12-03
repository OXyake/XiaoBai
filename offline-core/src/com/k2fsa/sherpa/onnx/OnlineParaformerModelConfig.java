// Minimal JNI facade for sherpa-onnx keyword spotting.
// Field names and types are read by reflection from libsherpa-onnx-jni; do not rename.
package com.k2fsa.sherpa.onnx;

public final class OnlineParaformerModelConfig {
    public final String encoder;
    public final String decoder;
    public OnlineParaformerModelConfig(String encoder, String decoder) {
        this.encoder = encoder; this.decoder = decoder;
    }
}
