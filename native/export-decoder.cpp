#include "ggml.h"
#include "gguf.h"
#include <string>

// Build-time only. DAN supplies pre-encoded references, so the APK needs
// the codec decoder, the projections and the quantizer.
int main(int argc, char **argv) {
    if (argc != 3 || std::string(argv[1]) == argv[2]) return 1;
    ggml_context *data = nullptr;
    auto *src = gguf_init_from_file(argv[1], {false, &data});
    if (!src || !data) return 2;
    auto *out = gguf_init_empty();
    gguf_set_kv(out, src);
    for (auto *t = ggml_get_first_tensor(data); t; t = ggml_get_next_tensor(data, t)) {
        const std::string name = ggml_get_name(t);
        if (!name.find("acoustic_decoder.") || !name.find("quantizer.") ||
            !name.find("fc.") || !name.find("fc2.")) gguf_add_tensor(out, t);
    }
    const bool ok = gguf_get_n_tensors(out) == 154 && gguf_write_to_file(out, argv[2], false);
    gguf_free(out);
    gguf_free(src);
    ggml_free(data);
    return ok ? 0 : 3;
}
