// Alal vendor patch: only the CLIP vocabulary is embedded. Upstream also embeds the T5,
// UMT5, Qwen, Mistral and Gemma tokenizers (about 28 MB of data), which are only used by
// model families this app does not offer (SD3, Flux, Wan, Qwen Image and similar).
// Those loaders return an empty string, so such models fail to load instead of running.
// See ../../../VENDOR.md.
#include "vocab.h"
#include "clip_merges.hpp"

std::string load_clip_merges() {
    std::string merges_utf8_str(reinterpret_cast<const char*>(clip_merges_utf8_c_str), sizeof(clip_merges_utf8_c_str));
    return merges_utf8_str;
}

std::string load_qwen2_merges() { return std::string(); }
std::string load_mistral_merges() { return std::string(); }
std::string load_mistral_vocab_json() { return std::string(); }
std::string load_t5_tokenizer_json() { return std::string(); }
std::string load_umt5_tokenizer_json() { return std::string(); }
std::string load_gemma_merges() { return std::string(); }
std::string load_gemma_vocab_json() { return std::string(); }
