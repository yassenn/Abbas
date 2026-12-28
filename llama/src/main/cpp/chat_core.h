#pragma once

// Platform-neutral chat engine on top of llama.cpp. The Android JNI shim (llama_jni.cpp)
// and the host latency benchmark (tools/llm-latency-bench) both drive this file, so the
// benchmark measures the code that ships.
//
// Not thread safe: one thread drives load/submit/next_token. Only stop() and reset_stop()
// may be called from another thread.

#include <string>
#include <utility>
#include <vector>

namespace alal {

// Timings and counts of the last submit(). Numbers only, never prompt content.
struct SubmitStats {
    int    n_prompt      = 0; // tokens in the rendered prompt
    int    n_reused      = 0; // tokens already in the KV cache (not re-evaluated)
    int    n_decoded     = 0; // tokens evaluated by this submit
    int    dropped_turns = 0; // oldest turns dropped to fit the context
    double render_ms     = 0; // chat template rendering + tokenization
    double prefill_ms    = 0; // prompt evaluation (llama_decode over the new tokens)
    size_t snapshot_bytes = 0; // recurrent-state snapshots held (models that cannot truncate)
};

struct ThinkingInfo {
    bool                     supported = false;
    std::string              start;
    std::vector<std::string> ends;
};

void backend_init(const char * backend_dir /* may be null */);
void backend_free();

// 0 = ok, 1 = failed.
int load_model(const char * path, bool use_gpu = true);

// Name of the graphics chip the loaded model runs on, or "" when it runs on the CPU.
std::string gpu_in_use();

// True when this build has a GPU backend and the phone offers a GPU to it.
bool gpu_available();

// 0 = ok, 1 = no model, 2 = context failed, 3 = chat template failed.
// n_threads_batch <= 0 uses n_threads.
int create_context(int n_ctx, int n_threads, int n_threads_batch, int n_batch);

void set_sampler(float temp, float top_p, int seed, float frequency_penalty = 0.0f, float presence_penalty = 0.0f);

// Forget the conversation and empty the KV cache.
void reset_chat();

// When false every submit() re-evaluates the whole prompt (the pre-1.6.60 behaviour).
// Used by the benchmark to measure what prefix reuse saves.
void set_prefix_reuse(bool enabled);

// Render [msgs] (role, content) with the model's own chat template and evaluate it, reusing
// the longest token prefix still in the KV cache from the previous turn. Calling it and
// never calling next_token() only warms the cache (used to pre-read the system prompt).
// A stop() that is still set ends it at once: call reset_stop() first (see below).
// 0 = ok (also when stopped during evaluation), 1 = no context, 2 = no messages,
// 3 = does not fit the context, 4 = template rejected the conversation, 5 = decode failed.
int submit(std::vector<std::pair<std::string, std::string>> msgs, int max_tokens, bool enable_thinking);

// Next piece of generated text. Returns false when generation is finished or stopped.
// [piece] may be empty (a token with no visible output).
bool next_token(std::string & piece);

void stop();

// Forgets an earlier stop(). Call it before each submit(): a stop() stays set until then, so
// one that arrives just before submit() is not lost.
void reset_stop();

const SubmitStats & last_stats();
ThinkingInfo        thinking_info();
int                 context_size();

void unload();

} // namespace alal
