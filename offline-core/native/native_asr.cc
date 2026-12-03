#include <jni.h>
#include <algorithm>
#include <fstream>
#include <memory>
#include <string>
#include <vector>
#include "sherpa-ncnn/csrc/recognizer.h"

namespace {
void fail(JNIEnv *env, const char *message) {
  jclass type = env->FindClass("java/lang/IllegalStateException");
  if (type) env->ThrowNew(type, message);
}
std::string utf(JNIEnv *env, jstring value) {
  const char *chars = env->GetStringUTFChars(value, nullptr);
  if (!chars) return {};
  std::string result(chars);
  env->ReleaseStringUTFChars(value, chars);
  return result;
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_xiaobai_core_NativeAsr_create(JNIEnv *env, jclass, jstring directory) {
  if (!directory) { fail(env, "Missing model directory"); return 0; }
  std::string base = utf(env, directory);
  if (env->ExceptionCheck()) return 0;
  const char *names[] = {"tokens.txt", "encoder_jit_trace-pnnx.ncnn.param",
    "encoder_jit_trace-pnnx.ncnn.bin", "decoder_jit_trace-pnnx.ncnn.param",
    "decoder_jit_trace-pnnx.ncnn.bin", "joiner_jit_trace-pnnx.ncnn.param",
    "joiner_jit_trace-pnnx.ncnn.bin"};
  for (const char *name : names) {
    std::ifstream file(base + "/" + name, std::ios::binary);
    if (!file || file.peek() == std::ifstream::traits_type::eof()) {
      fail(env, "Missing or empty verified local model asset"); return 0;
    }
  }
  try {
    sherpa_ncnn::RecognizerConfig config;
    config.feat_config.sampling_rate = 16000;
    config.feat_config.feature_dim = 80;
    config.model_config.tokens = base + "/" + names[0];
    config.model_config.encoder_param = base + "/" + names[1];
    config.model_config.encoder_bin = base + "/" + names[2];
    config.model_config.decoder_param = base + "/" + names[3];
    config.model_config.decoder_bin = base + "/" + names[4];
    config.model_config.joiner_param = base + "/" + names[5];
    config.model_config.joiner_bin = base + "/" + names[6];
    config.model_config.use_vulkan_compute = false;
    config.model_config.encoder_opt.num_threads = 1;
    config.model_config.decoder_opt.num_threads = 1;
    config.model_config.joiner_opt.num_threads = 1;
    config.decoder_config.method = "greedy_search";
    config.enable_endpoint = false;
    return reinterpret_cast<jlong>(new sherpa_ncnn::Recognizer(config));
  } catch (...) {
    fail(env, "Local model initialization failed"); return 0;
  }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_xiaobai_core_NativeAsr_decodeNative(JNIEnv *env, jclass, jlong handle,
                                          jshortArray pcm, jint count) {
  if (!handle || !pcm || count < 1 || count > 128000 || count > env->GetArrayLength(pcm)) {
    fail(env, "Invalid bounded PCM input"); return nullptr;
  }
  try {
    auto *recognizer = reinterpret_cast<sherpa_ncnn::Recognizer *>(handle);
    std::vector<jshort> raw(static_cast<size_t>(count));
    env->GetShortArrayRegion(pcm, 0, count, raw.data());
    if (env->ExceptionCheck()) return nullptr;
    std::vector<float> samples(static_cast<size_t>(count));
    std::transform(raw.begin(), raw.end(), samples.begin(),
                   [](jshort s) { return static_cast<float>(s) / 32768.0f; });
    auto stream = recognizer->CreateStream();
    stream->AcceptWaveform(16000, samples.data(), count);
    const std::vector<float> tail(4800, 0.0f);
    stream->AcceptWaveform(16000, tail.data(), tail.size());
    stream->InputFinished();
    while (recognizer->IsReady(stream.get())) recognizer->DecodeStream(stream.get());
    stream->Finalize();
    const std::string text = recognizer->GetResult(stream.get()).text;
    // The Chinese model has no supplementary-codepoint tokens. NewStringUTF
    // keeps its exact UTF8 BMP output without any host/cloud conversion.
    return env->NewStringUTF(text.c_str());
  } catch (...) {
    fail(env, "Local decode failed"); return nullptr;
  }
}

extern "C" JNIEXPORT void JNICALL
Java_com_xiaobai_core_NativeAsr_destroy(JNIEnv *, jclass, jlong handle) {
  delete reinterpret_cast<sherpa_ncnn::Recognizer *>(handle);
}
