#pragma once
#include <android/asset_manager.h>
#include "gguf.h"
#include <memory>

// JNI holds a strong Java reference during ov_init. All GGUF consumers
// finish their reads in that call, including the two BPE metadata lookups.
inline thread_local AAssetManager *voice_assets = nullptr;
inline auto open_model(const char *name) {
    return std::unique_ptr<AAsset, decltype(&AAsset_close)>(
        AAssetManager_open(voice_assets, name, AASSET_MODE_BUFFER), AAsset_close);
}
inline gguf_context *model_metadata(const char *name, gguf_init_params params) {
    auto file = open_model(name);
    if (!file) return nullptr;
    auto *data = AAsset_getBuffer(file.get());
    return data ? gguf_init_from_buffer(data, AAsset_getLength64(file.get()), params) : nullptr;
}
