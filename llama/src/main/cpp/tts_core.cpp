#include "tts_core.h"

#include <atomic>
#include <chrono>
#include <cstdlib>
#include <cstring>

#include "common.h"
#include "llama.h"

namespace alal_tts {

static llama_model *     g_model = nullptr;
static llama_context *   g_ctx   = nullptr;
static std::atomic<bool> g_stop{false};
static llama_token       g_speech_first = -1; // token id of <|speech_0|>
static llama_token       g_speech_end   = -1; // <|SPEECH_GENERATION_END|>
static int               g_threads      = 4;
static Stats             g_stats;

// The model was trained on sequences of at most 896 tokens; 2048 leaves room for a long
// reference voice plus a long sentence.
static const int N_CTX      = 2048;
static const int N_BATCH    = 512;
static const int CODE_COUNT = 65536;

void unload() {
    if (g_ctx)   { llama_free(g_ctx); g_ctx = nullptr; }
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
    g_speech_first = g_speech_end = -1;
}

bool loaded() { return g_ctx != nullptr; }

void stop() { g_stop.store(true); }

Stats last_stats() { return g_stats; }

static llama_token single_token(const llama_vocab * vocab, const char * text) {
    llama_token out[4];
    const int n = llama_tokenize(vocab, text, (int32_t) strlen(text), out, 4, false, true);
    return n == 1 ? out[0] : -1;
}

int load(const char * model_path, int n_threads) {
    unload();
    g_stop.store(false);
    g_threads = n_threads > 0 ? n_threads : 4;

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0;
    g_model = llama_model_load_from_file(model_path, mparams);
    if (g_model == nullptr) return 1;

    const llama_vocab * vocab = llama_model_get_vocab(g_model);
    g_speech_first = single_token(vocab, "<|speech_0|>");
    g_speech_end   = single_token(vocab, "<|SPEECH_GENERATION_END|>");
    // The codes must be one run of token ids, so a token id maps straight to a code.
    if (g_speech_first < 0 || g_speech_end < 0 ||
        single_token(vocab, "<|speech_65535|>") != g_speech_first + CODE_COUNT - 1) {
        unload();
        return 3;
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx               = N_CTX;
    cparams.n_batch             = N_BATCH;
    cparams.n_ubatch            = N_BATCH;
    cparams.n_threads           = g_threads;
    cparams.n_threads_batch     = g_threads;
    cparams.abort_callback      = [](void *) -> bool { return g_stop.load(); };
    cparams.abort_callback_data = nullptr;
    g_ctx = llama_init_from_model(g_model, cparams);
    if (g_ctx == nullptr) { unload(); return 2; }
    return 0;
}

std::string build_prompt(const std::string & ref_phonemes, const std::vector<int> & ref_codes, const std::string & phonemes) {
    std::string p = "user: Convert the text to speech:<|TEXT_PROMPT_START|>";
    p += ref_phonemes;
    p += " ";
    p += phonemes;
    p += "<|TEXT_PROMPT_END|>\nassistant:<|SPEECH_GENERATION_START|>";
    for (int c : ref_codes) {
        p += "<|speech_";
        p += std::to_string(c);
        p += "|>";
    }
    return p;
}

static double now_ms() {
    using namespace std::chrono;
    return duration<double, std::milli>(steady_clock::now().time_since_epoch()).count();
}

int generate(const std::string & prompt, int max_codes, unsigned seed, std::vector<int> & codes,
             void (*on_code)(int, void *), void * user) {
    codes.clear();
    g_stats = Stats();
    if (!loaded()) return 1;
    g_stop.store(false);

    const llama_vocab * vocab = llama_model_get_vocab(g_model);
    std::vector<llama_token> tokens(prompt.size() + 16);
    int n = llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(), tokens.data(), (int32_t) tokens.size(), true, true);
    if (n < 0) return 2;
    tokens.resize(n);
    if (n + 60 > N_CTX) return 2;
    if (max_codes > N_CTX - n - 1) max_codes = N_CTX - n - 1;

    llama_memory_clear(llama_get_memory(g_ctx), true);

    // NeuTTS sampling: temperature 1.0 over the 50 most likely tokens.
    llama_sampler * sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(sampler, llama_sampler_init_top_k(50));
    llama_sampler_chain_add(sampler, llama_sampler_init_temp(1.0f));
    llama_sampler_chain_add(sampler, llama_sampler_init_dist(seed));

    const double t0 = now_ms();
    int rc = 0;
    llama_batch batch = llama_batch_init(N_BATCH, 0, 1);
    for (int at = 0; at < n && rc == 0; at += N_BATCH) {
        common_batch_clear(batch);
        const int end = at + N_BATCH < n ? at + N_BATCH : n;
        for (int i = at; i < end; i++) common_batch_add(batch, tokens[i], i, {0}, i == n - 1);
        if (llama_decode(g_ctx, batch) != 0) rc = g_stop.load() ? 4 : 3;
    }
    const double t1 = now_ms();
    g_stats.prompt_tokens = n;
    g_stats.prompt_ms     = t1 - t0;

    llama_pos pos = n;
    while (rc == 0 && (int) codes.size() < max_codes) {
        if (g_stop.load()) { rc = 4; break; }
        const llama_token token = llama_sampler_sample(sampler, g_ctx, -1);
        if (token == g_speech_end || llama_vocab_is_eog(vocab, token)) break;
        // Anything that is not a speech token is skipped: it carries no sound.
        if (token >= g_speech_first && token < g_speech_first + CODE_COUNT) {
            const int code = (int) (token - g_speech_first);
            codes.push_back(code);
            if (on_code != nullptr) on_code(code, user);
        }
        common_batch_clear(batch);
        common_batch_add(batch, token, pos++, {0}, true);
        if (llama_decode(g_ctx, batch) != 0) { rc = g_stop.load() ? 4 : 3; break; }
    }
    llama_batch_free(batch);
    llama_sampler_free(sampler);
    g_stats.codes  = (int) codes.size();
    g_stats.gen_ms = now_ms() - t1;
    return rc;
}

} // namespace alal_tts
