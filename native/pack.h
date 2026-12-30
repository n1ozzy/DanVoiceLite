#include "ggml-backend-impl.h"
#include <cstring>
#include <sys/mman.h>
#include <unistd.h>

ggml_backend_buffer_type_t ggml_backend_cpu_repack_buffer_type();

// Keep the embeddings in native format for get_rows. Use GGML's ARM
// matrix layout for Q8 projections. Fused tensors span adjacent copies.
static bool load_projections(PipelineTTS *pt, ggml_backend_t cpu) {
    auto &w = pt->wctx;
    std::vector<ggml_tensor*> tensors;
    for (const auto &part : w.pending) {
        auto *t = part.tensor;
        if (!part.offset && t->type == GGML_TYPE_Q8_0 && ggml_n_dims(t) == 2 &&
            t->ne[1] % 4 == 0 && t != pt->lm.embed_tokens && t != pt->lm.audio_embeddings)
            tensors.push_back(t);
    }
    if (tensors.empty()) return wctx_alloc(&w, cpu);
    auto *type = ggml_backend_cpu_repack_buffer_type();
    auto *packed = ggml_backend_buft_alloc_buffer_n(type, tensors.data(), tensors.size());
    if (!packed) return false;
    ggml_backend_buffer_set_usage(packed, GGML_BACKEND_BUFFER_USAGE_WEIGHTS);
    std::vector<uint8_t> fused;
    auto keep = w.pending.begin();
    for (const auto &part : w.pending) {
        auto *t = part.tensor;
        if (!t->buffer) { *keep++ = part; continue; }
        const size_t size = ggml_nbytes(t);
        if (!t->extra || part.offset + part.nbytes > size) {
            ggml_backend_buffer_free(packed);
            return false;
        }
        if (part.nbytes == size) {
            ggml_backend_tensor_set(t, part.src, 0, size);
        } else {
            fused.resize(size);
            memcpy(fused.data() + part.offset, part.src, part.nbytes);
            if (part.offset + part.nbytes == size) ggml_backend_tensor_set(t, fused.data(), 0, size);
        }
    }
    w.pending.erase(keep, w.pending.end());
    // get_rows touches only a few of the 166 MiB of embeddings per sentence.
    // Borrow the read-only, aligned APK mapping. Keep the copy path for debug APKs.
    auto& file = pt->gguf;
    ggml_backend_buffer_t mapped = nullptr;
    const size_t alignment = ggml_backend_buft_get_alignment(ggml_backend_cpu_buffer_type());
    if (reinterpret_cast<uintptr_t>(file.mapping) % alignment == 0) {
        mapped = ggml_backend_cpu_buffer_from_ptr(file.mapping, file.file_size);
        ggml_backend_buffer_set_usage(mapped, GGML_BACKEND_BUFFER_USAGE_WEIGHTS);
        keep = w.pending.begin();
        for (const auto& part : w.pending) {
            if (part.tensor != pt->lm.embed_tokens && part.tensor != pt->lm.audio_embeddings) {
                *keep++ = part;
                continue;
            }
            if (ggml_backend_tensor_alloc(mapped, part.tensor, const_cast<void*>(part.src)) != GGML_STATUS_SUCCESS) {
                ggml_backend_buffer_free(mapped);
                ggml_backend_buffer_free(packed);
                return false;
            }
        }
        w.pending.erase(keep, w.pending.end());
    }
    if (!wctx_alloc(&w, cpu)) {
        ggml_backend_buffer_free(mapped);
        ggml_backend_buffer_free(packed);
        return false;
    }
    ggml_backend_buffer_t buffers[] = { w.buffer, packed, mapped };
    w.buffer = ggml_backend_multi_buffer_alloc_buffer(buffers, mapped ? 3 : 2);
    // Drop the file pages already copied into ARM layout. Future embedding
    // lookups fault in only the rows they need, also on 16 KiB-page devices.
    const long page = sysconf(_SC_PAGESIZE);
    if (page > 0 && !AAsset_isAllocated(file.asset)) {
        const auto base = reinterpret_cast<uintptr_t>(file.mapping);
        const auto start = (base + page - 1) / page * page;
        const auto end = (base + file.file_size) / page * page;
        if (end > start) madvise(reinterpret_cast<void*>(start), end - start, MADV_DONTNEED);
    }
    return w.buffer != nullptr;
}
