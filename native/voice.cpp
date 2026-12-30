#include "omnivoice.h"
#include "rvq-file.h"
#include <jni.h>
#include <android/asset_manager_jni.h>
#include "assets.h"
#include <atomic>
#include <algorithm>
#include <cmath>
#include <memory>

// All model calls are serialized on the speech worker. Only stop crosses threads.
static std::unique_ptr<ov_context, decltype(&ov_free)> model(nullptr, ov_free);
static std::atomic<jlong> cancelled{0};

static std::atomic<jlong> current{0};
bool lite_stopped() { return cancelled.load() >= current; }

static bool stopped(void *id) { return cancelled.load() >= *static_cast<jlong*>(id); }

extern "C" JNIEXPORT void JNICALL
Java_pl_dan_lite_OmniVoice_cancel(JNIEnv*, jobject, jlong id) {
    auto previous = cancelled.load();
    while (previous < id && !cancelled.compare_exchange_weak(previous, id)) {}
}

extern "C" JNIEXPORT void JNICALL
Java_pl_dan_lite_OmniVoice_release(JNIEnv*, jobject) {
    model.reset();
}

static std::string utf8(JNIEnv *env, jbyteArray bytes) {
    std::string data(env->GetArrayLength(bytes), '\0');
    env->GetByteArrayRegion(bytes, 0, data.size(), reinterpret_cast<jbyte*>(data.data()));
    return data;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_pl_dan_lite_OmniVoice_render(JNIEnv *env, jobject, jlong id, jobject assets,
                                  jbyteArray input, jbyteArray prompt, jbyteArray rvq,
                                  jint steps, jint rate, jboolean denoise, jint guidance, jboolean postproc,
                                  jint shift, jint penalty, jint positionTemp, jint classTemp, jint seed, jint retry) {
    auto error = [&](const char *why) -> jbyteArray {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), why ? why : "OmniVoice");
        return nullptr;
    };
    if (steps < 4 || steps > 64 || rate < 50 || rate > 200 || guidance < 0 || guidance > 40 ||
        shift < 1 || shift > 100 || penalty < 0 || penalty > 100 || positionTemp < 0 ||
        positionTemp > 100 || classTemp < 0 || classTemp > 100 || seed < 0)
        return error("Invalid synthesis settings");
    if (stopped(&id)) return nullptr;
    current = id;
    if (!model) {
        voice_assets = AAssetManager_fromJava(env, assets);
        if (!voice_assets) return error("Assets unavailable");
        ov_init_params p;
        ov_init_default_params(&p);
        p.model_path = "models/omnivoice-base-Q8_0.gguf";
        p.codec_path = "models/omnivoice-tokenizer-Q8_0.gguf";
        p.device = "CPU";
        model.reset(ov_init(&p));
        voice_assets = nullptr;
        if (!model) return error(ov_last_error());
    }
    if (stopped(&id)) return nullptr;
    const auto text = utf8(env, input), ref = utf8(env, prompt), data = utf8(env, rvq);
    ov_tts_params p;
    ov_tts_default_params(&p);
    std::vector<int32_t> tokens;
    if (!rvq_read_buf(reinterpret_cast<const uint8_t*>(data.data()), data.size(),
                      ov_num_codebooks(model.get()), 11, tokens, &p.ref_T))
        return error("Invalid voice reference");
    p.ref_audio_tokens = tokens.data();
    p.ref_text = ref.c_str();
    p.preprocess_prompt = false; // Already prepared by the desktop engine.
    p.text = text.c_str();
    p.lang = "pl";
    p.mg_num_step = steps;
    p.speed = rate / 100.0f;
    p.denoise = denoise;
    p.mg_guidance_scale = guidance / 10.0f;
    p.postproc = postproc;
    p.mg_t_shift = shift / 100.0f;
    p.mg_layer_penalty_factor = penalty / 10.0f;
    p.mg_position_temperature = positionTemp / 10.0f;
    p.mg_class_temperature = classTemp / 100.0f;
    p.mg_seed = static_cast<uint64_t>(seed) + retry;
    p.cancel = stopped;
    p.cancel_user_data = &id;
    ov_audio out{};
    auto result = ov_synthesize(model.get(), &p, &out);
    std::unique_ptr<ov_audio, decltype(&ov_audio_free)> owned(&out, ov_audio_free);
    if (stopped(&id) || result == OV_STATUS_CANCELLED) return nullptr;
    if (result != OV_STATUS_OK) return error(ov_last_error());
    if (!out.samples || out.n_samples < 1 || out.channels != 1 || out.sample_rate != 24000)
        return error("Unexpected audio format");
    float peak = 0.f;
    for (int i = 0; i < out.n_samples; ++i) {
        if (!std::isfinite(out.samples[i])) return error("Invalid sample");
        peak = std::max(peak, std::abs(out.samples[i]));
    }
    const float gain = peak > 0.98f ? 0.98f / peak : 1.f;
    for (int i = 0; i < out.n_samples; ++i)
        out.samples[i] *= gain;
    const auto size = out.n_samples * sizeof(float);
    jbyteArray samples = env->NewByteArray(size);
    if (samples) env->SetByteArrayRegion(samples, 0, size, reinterpret_cast<jbyte*>(out.samples));
    return samples;
}
