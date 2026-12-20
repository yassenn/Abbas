#include "asr_core.h"

#include <atomic>
#include <vector>

#include "chat.h"
#include "common.h"
#include "llama.h"
#include "mtmd.h"
#include "mtmd-helper.h"

namespace alal_asr {

static llama_model *             g_model   = nullptr;
static llama_context *           g_ctx     = nullptr;
static mtmd_context *            g_mtmd    = nullptr;
static llama_sampler *           g_sampler = nullptr;
static common_chat_templates_ptr g_templates;
static std::atomic<bool>         g_stop{false};

// Room for 30 s of audio plus the answer.
static const int N_CTX   = 2048;
static const int N_BATCH = 2048;

void unload() {
    if (g_sampler) { llama_sampler_free(g_sampler); g_sampler = nullptr; }
    g_templates.reset();
    if (g_mtmd)  { mtmd_free(g_mtmd); g_mtmd = nullptr; }
    if (g_ctx)   { llama_free(g_ctx); g_ctx = nullptr; }
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
}

bool loaded() { return g_ctx != nullptr && g_mtmd != nullptr; }

int sample_rate() { return g_mtmd ? mtmd_get_audio_sample_rate(g_mtmd) : 0; }

void stop() { g_stop.store(true); }

int load(const char * model_path, const char * mmproj_path, int n_threads) {
    unload();
    g_stop.store(false);

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0;
    g_model = llama_model_load_from_file(model_path, mparams);
    if (g_model == nullptr) return 1;

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx               = N_CTX;
    cparams.n_batch             = N_BATCH;
    cparams.n_ubatch            = 512;
    cparams.n_threads           = n_threads;
    cparams.n_threads_batch     = n_threads;
    cparams.abort_callback      = [](void *) -> bool { return g_stop.load(); };
    cparams.abort_callback_data = nullptr;
    g_ctx = llama_init_from_model(g_model, cparams);
    if (g_ctx == nullptr) { unload(); return 2; }

    // The multimodal library reports timings on stderr by default: keep it quiet.
    mtmd_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
    mtmd_helper_log_set([](ggml_log_level, const char *, void *) {}, nullptr);

    mtmd_context_params pparams = mtmd_context_params_default();
    pparams.use_gpu       = false;
    pparams.print_timings = false;
    pparams.n_threads     = n_threads;
    pparams.warmup        = false;
    g_mtmd = mtmd_init_from_file(mmproj_path, g_model, pparams);
    if (g_mtmd == nullptr || !mtmd_support_audio(g_mtmd)) { unload(); return 3; }

    try {
        g_templates = common_chat_templates_init(g_model, "");
    } catch (const std::exception &) {
        unload();
        return 2;
    }

    // The most likely token every time: a transcript, not creative writing.
    g_sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(g_sampler, llama_sampler_init_greedy());
    return 0;
}

int transcribe(const float * pcm, size_t n_samples, int max_tokens, std::string & out) {
    out.clear();
    if (!loaded()) return 1;
    if (pcm == nullptr || n_samples == 0) return 2;
    g_stop.store(false);

    llama_memory_clear(llama_get_memory(g_ctx), true);
    llama_sampler_reset(g_sampler);

    // An empty system turn and a user turn that holds only the recording.
    std::string prompt;
    try {
        common_chat_templates_inputs inputs;
        common_chat_msg system;
        system.role    = "system";
        system.content = "";
        common_chat_msg user;
        user.role    = "user";
        user.content = mtmd_default_marker();
        inputs.messages              = {system, user};
        inputs.add_generation_prompt = true;
        inputs.use_jinja             = true;
        prompt = common_chat_templates_apply(g_templates.get(), inputs).prompt;
    } catch (const std::exception &) {
        return 2;
    }

    mtmd_bitmap * audio = mtmd_bitmap_init_from_audio(n_samples, pcm);
    if (audio == nullptr) return 2;
    mtmd_input_chunks * chunks = mtmd_input_chunks_init();
    mtmd_input_text text;
    text.text          = prompt.c_str();
    text.text_len      = prompt.size();
    text.add_special   = true;
    text.parse_special = true;
    const mtmd_bitmap * bitmaps[1] = {audio};
    const int32_t tokenized = mtmd_tokenize(g_mtmd, chunks, &text, bitmaps, 1);
    if (tokenized != 0) {
        mtmd_input_chunks_free(chunks);
        mtmd_bitmap_free(audio);
        return 2;
    }

    llama_pos n_past = 0;
    const int32_t evaluated = mtmd_helper_eval_chunks(g_mtmd, g_ctx, chunks, 0, 0, N_BATCH, true, &n_past);
    mtmd_input_chunks_free(chunks);
    mtmd_bitmap_free(audio);
    if (g_stop.load()) return 4;
    if (evaluated != 0) return 3;

    const llama_vocab * vocab = llama_model_get_vocab(g_model);
    llama_batch batch = llama_batch_init(1, 0, 1);
    int rc = 0;
    for (int i = 0; i < max_tokens && n_past < N_CTX - 1; i++) {
        if (g_stop.load()) { rc = 4; break; }
        const llama_token token = llama_sampler_sample(g_sampler, g_ctx, -1);
        if (llama_vocab_is_eog(vocab, token)) break;
        out += common_token_to_piece(g_ctx, token, true);
        common_batch_clear(batch);
        common_batch_add(batch, token, n_past++, {0}, true);
        if (llama_decode(g_ctx, batch) != 0) { rc = g_stop.load() ? 4 : 3; break; }
    }
    llama_batch_free(batch);
    return rc;
}

} // namespace alal_asr
