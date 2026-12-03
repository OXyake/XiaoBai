// Minimal JNI facade for sherpa-onnx keyword spotting.
// Field names and types are read by reflection from libsherpa-onnx-jni; do not rename.
package com.k2fsa.sherpa.onnx;

public final class OnlineModelConfig {
    public final OnlineTransducerModelConfig transducer;
    public final OnlineParaformerModelConfig paraformer;
    public final OnlineZipformer2CtcModelConfig zipformer2Ctc;
    public final OnlineNeMoCtcModelConfig neMoCtc;
    public final OnlineToneCtcModelConfig toneCtc;
    public final String tokens;
    public final int numThreads;
    public final boolean debug;
    public final String provider;
    public final String modelType;
    public final String modelingUnit;
    public final String bpeVocab;
    public OnlineModelConfig(OnlineTransducerModelConfig transducer,
                             OnlineParaformerModelConfig paraformer,
                             OnlineZipformer2CtcModelConfig zipformer2Ctc,
                             OnlineNeMoCtcModelConfig neMoCtc,
                             OnlineToneCtcModelConfig toneCtc,
                             String tokens, int numThreads, boolean debug, String provider,
                             String modelType, String modelingUnit, String bpeVocab) {
        this.transducer = transducer; this.paraformer = paraformer; this.zipformer2Ctc = zipformer2Ctc;
        this.neMoCtc = neMoCtc; this.toneCtc = toneCtc; this.tokens = tokens;
        this.numThreads = numThreads; this.debug = debug; this.provider = provider;
        this.modelType = modelType; this.modelingUnit = modelingUnit; this.bpeVocab = bpeVocab;
    }
}
