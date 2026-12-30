// Bind the same NeMo transducer used by Sherpa's offline recognizer directly.
// No model selection, other engines, or on-disk weight extraction.
#include <jni.h>
#include <android/asset_manager_jni.h>
#include "sherpa-onnx/jni/common.h"
#include "sherpa-onnx/csrc/offline-recognizer-transducer-impl.h"
#include "sherpa-onnx/csrc/offline-recognizer-transducer-nemo-impl.h"

using Recognizer = sherpa_onnx::OfflineRecognizerTransducerNeMoImpl;

// Accessed exclusively from the shared speech worker.
static std::unique_ptr<Recognizer> recognizer;

extern "C" JNIEXPORT void JNICALL
Java_pl_dan_lite_Parakeet_release(JNIEnv*, jobject) {
    recognizer.reset();
}

extern "C" JNIEXPORT jobject JNICALL
Java_pl_dan_lite_Parakeet_decode(JNIEnv* env, jobject, jobject assets, jfloatArray audio, jint threads) {
    try {
        if (!recognizer) {
            auto* manager = AAssetManager_fromJava(env, assets);
            if (!manager) throw std::runtime_error("Voice assets unavailable");
            sherpa_onnx::OfflineRecognizerConfig config;
            auto& model = config.model_config;
            model.num_threads = threads;
            model.model_type = "nemo_transducer";
            model.tokens = "models/tokens.txt";
            model.transducer.encoder_filename = "models/encoder.ort";
            model.transducer.decoder_filename = "models/decoder.ort";
            model.transducer.joiner_filename = "models/joiner.ort";
            recognizer = std::make_unique<Recognizer>(manager, config);
        }

        auto stream = recognizer->CreateStream();
        std::vector<float> input(env->GetArrayLength(audio));
        env->GetFloatArrayRegion(audio, 0, input.size(), input.data());
        if (env->ExceptionCheck()) return nullptr;
        stream->AcceptWaveform(16000, input.data(), input.size());
        auto* raw = stream.get();
        recognizer->DecodeStreams(&raw, 1);
        const auto& result = stream->GetResult();
        auto strings = env->FindClass("java/lang/String");
        auto tokens = env->NewObjectArray(result.tokens.size(), strings, nullptr);
        auto times = env->NewFloatArray(result.timestamps.size());
        if (!tokens || !times) return nullptr;
        for (size_t i = 0; i < result.tokens.size(); ++i) {
            auto token = SafeNewStringUTF(env, result.tokens[i]);
            if (!token) return nullptr;
            env->SetObjectArrayElement(tokens, i, token);
            env->DeleteLocalRef(token);
        }
        if (!result.timestamps.empty())
            env->SetFloatArrayRegion(times, 0, result.timestamps.size(), result.timestamps.data());
        auto type = env->FindClass("pl/dan/lite/Parakeet$Result");
        auto make = env->GetMethodID(type, "<init>", "([Ljava/lang/String;[F)V");
        return env->NewObject(type, make, tokens, times);
    } catch (const std::exception& e) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), e.what());
        return nullptr;
    }
}
