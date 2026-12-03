// Minimal JNI facade for sherpa-onnx keyword spotting.
// Field names and types are read by reflection from libsherpa-onnx-jni; do not rename.
package com.k2fsa.sherpa.onnx;

public final class KeywordSpotterConfig {
    public final FeatureConfig featConfig;
    public final OnlineModelConfig modelConfig;
    public final int maxActivePaths;
    public final String keywordsFile;
    public final float keywordsScore;
    public final float keywordsThreshold;
    public final int numTrailingBlanks;
    public KeywordSpotterConfig(FeatureConfig featConfig, OnlineModelConfig modelConfig,
                                int maxActivePaths, String keywordsFile, float keywordsScore,
                                float keywordsThreshold, int numTrailingBlanks) {
        this.featConfig = featConfig; this.modelConfig = modelConfig;
        this.maxActivePaths = maxActivePaths; this.keywordsFile = keywordsFile;
        this.keywordsScore = keywordsScore; this.keywordsThreshold = keywordsThreshold;
        this.numTrailingBlanks = numTrailingBlanks;
    }
}
