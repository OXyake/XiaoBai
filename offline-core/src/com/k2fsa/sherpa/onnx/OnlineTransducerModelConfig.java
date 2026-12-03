// Minimal JNI facade for sherpa-onnx keyword spotting.
// Field names and types are read by reflection from libsherpa-onnx-jni; do not rename.
package com.k2fsa.sherpa.onnx;

public final class OnlineTransducerModelConfig {
    public final String encoder;
    public final String decoder;
    public final String joiner;
    public OnlineTransducerModelConfig(String encoder, String decoder, String joiner) {
        this.encoder = encoder; this.decoder = decoder; this.joiner = joiner;
    }
}
