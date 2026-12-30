#pragma once
#include "ggml-backend.h"
#include <stdexcept>
#include <vector>

// The two CPU graphs live for one utterance. Keep the prompt keys and
// values from the refresh pass and use their prefix in the shorter pass.
struct PromptCache {
    int length = 0;
    size_t index = 0;
    std::vector<ggml_tensor *> layers;

    ggml_tensor *apply(ggml_context *ctx, ggml_tensor *v) {
        if (index == layers.size()) {
            v = ggml_cont(ctx, v);
            ggml_set_output(v);
            layers.push_back(v);
            ++index;
            return v;
        }
        auto *saved = layers[index++];
        auto *head = ggml_new_tensor_3d(ctx, v->type, v->ne[0], v->ne[1], length);
        if (!saved->buffer || ggml_backend_tensor_alloc(saved->buffer, head, saved->data) != GGML_STATUS_SUCCESS)
            throw std::runtime_error("Missing prompt data");
        ggml_set_input(head);
        return ggml_concat(ctx, head, v, 2);
    }
};
