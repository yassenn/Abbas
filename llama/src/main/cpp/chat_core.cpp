#include "chat_core.h"

#include <algorithm>
#include <atomic>
#include <exception>

#include "chat.h"
#include "common.h"
#include "llama.h"
#include "logging.h"
#include "sampling.h"

namespace alal {

// ── State ────────────────────────────────────────────────────────────────

static constexpr int DEFAULT_CONTEXT_SIZE = 4096;
static constexpr int OVERFLOW_HEADROOM    = 4;
static constexpr int DEFAULT_BATCH        = 512;

static llama_model *             g_model   = nullptr;
static llama_context *           g_context = nullptr;
static llama_batch               g_batch;
static common_chat_templates_ptr g_chat_templates;
static common_sampler *          g_sampler = nullptr;

// Written by the UI thread (stop), read by the inference thread.
static std::atomic<bool> g_stop_generation{false};
static std::atomic<bool> g_generating{false};
static bool              g_batch_ready = false;
static int               g_n_batch     = DEFAULT_BATCH;
static llama_pos         g_stop_pos    = 0;

// Exactly the tokens evaluated into the KV cache (sequence 0), in order: the last prompt
// plus everything generated after it. The next submit() keeps the longest prefix it
// shares with the new prompt and evaluates only the rest, so a follow-up question does
// not re-read the whole conversation.
static llama_tokens g_kv_tokens;
static bool         g_prefix_reuse = true;

static SubmitStats g_stats;

// Reasoning delimiters declared by the loaded model's chat template.
static bool                     g_supports_thinking = false;
static std::string              g_think_start;
static std::vector<std::string> g_think_ends;
// Whether the next generation may emit a reasoning trace. When false the template's
// opened reasoning block is closed immediately so the model answers directly.
static bool g_enable_thinking = true;

// ── Helpers ──────────────────────────────────────────────────────────────

static double ms_since(int64_t t0_us) { return (double) (llama_time_us() - t0_us) / 1000.0; }

static void kv_clear() {
    if (g_context) llama_memory_clear(llama_get_memory(g_context), false);
    g_kv_tokens.clear();
}

// Drop everything in the KV cache from position [n_keep] on. Falls back to a full clear
// for memory types that cannot remove a partial range.
static void kv_truncate(size_t n_keep) {
    if (n_keep >= g_kv_tokens.size()) return;
    if (n_keep == 0 || !llama_memory_seq_rm(llama_get_memory(g_context), 0, (llama_pos) n_keep, -1)) {
        kv_clear();
        return;
    }
    g_kv_tokens.resize(n_keep);
}

// Evaluate tokens[from..] at the positions that follow the KV cache, in batches. The
// last token asks for logits so sampling can start. Returns 0 on success.
static int decode_from(const llama_tokens & tokens, size_t from) {
    for (size_t i = from; i < tokens.size(); i += (size_t) g_n_batch) {
        const size_t cur = std::min(tokens.size() - i, (size_t) g_n_batch);
        common_batch_clear(g_batch);
        for (size_t j = 0; j < cur; j++) {
            const bool want_logit = (i + j == tokens.size() - 1);
            common_batch_add(g_batch, tokens[i + j], (llama_pos) (i + j), {0}, want_logit);
        }
        if (llama_decode(g_context, g_batch) != 0) {
            // The failed (or aborted) batch may be partly in the cache: drop it so the
            // cache again holds exactly g_kv_tokens.
            const size_t good = g_kv_tokens.size();
            if (good == 0 || !llama_memory_seq_rm(llama_get_memory(g_context), 0, (llama_pos) good, -1)) {
                kv_clear();
            }
            return 1;
        }
        g_kv_tokens.insert(g_kv_tokens.end(), tokens.begin() + (long) i, tokens.begin() + (long) (i + cur));
    }
    return 0;
}

// Marker that closes the reasoning block, derived from the template's opening tag.
// The template's thinking_end_tags can carry an empty first entry (Qwen3.5 reports
// ends=["", "<tool_call>"]), so blindly appending front() is a no-op and the model
// keeps reasoning. Derive the real close from the open tag ("<x>" -> "</x>") and
// only fall back to the first non-empty end tag.
static std::string thinking_close_tag() {
    const std::string & s = g_think_start;
    if (s.size() >= 3 && s.front() == '<' && s.back() == '>') {
        std::string inner = s.substr(1, s.size() - 2);
        if (!inner.empty() && inner.front() != '/') {
            return "</" + inner + ">";
        }
    }
    for (const auto & t : g_think_ends) {
        if (!t.empty()) return t;
    }
    return "";
}

// Format `content` for `role` and append it to [history].
// `add_ass` (the assistant generation prompt) must be true ONLY for the final
// user turn — the turn we generate from. Passing it for every user turn makes
// each mid-history user message open a spurious assistant turn, so the model
// sees a malformed conversation and answers poorly.
static std::string chat_format_and_add(std::vector<common_chat_msg> & history, const std::string & role,
                                       const std::string & content, bool add_ass) {
    common_chat_msg msg;
    msg.role    = role;
    msg.content = content;
    std::string formatted = common_chat_format_single(g_chat_templates.get(), history, msg, add_ass, false);
    // Thinking disabled: the template already opened a reasoning block in the
    // generation prompt, so close it straight away (empty trace) and the model
    // answers directly — the "search engine" behaviour.
    if (add_ass && !g_enable_thinking && g_supports_thinking) {
        const std::string close = thinking_close_tag();
        if (!close.empty()) formatted += close;
    }
    history.push_back(msg);
    return formatted;
}

static void free_all() {
    g_stop_generation = false;
    g_generating      = false;
    g_stop_pos        = 0;
    g_kv_tokens.clear();
    if (g_sampler) { common_sampler_free(g_sampler); g_sampler = nullptr; }
    g_chat_templates.reset();
    g_supports_thinking = false;
    g_think_start.clear();
    g_think_ends.clear();
    g_enable_thinking = true;
    if (g_batch_ready) { llama_batch_free(g_batch); g_batch_ready = false; }
    if (g_context) { llama_free(g_context); g_context = nullptr; }
    if (g_model)   { llama_model_free(g_model); g_model = nullptr; }
}

// ── API ──────────────────────────────────────────────────────────────────

void backend_init(const char * backend_dir) {
    if (backend_dir != nullptr) ggml_backend_load_all_from_path(backend_dir);
    llama_backend_init();
}

void backend_free() {
    free_all();
    llama_backend_free();
}

int load_model(const char * path) {
    free_all();
    llama_model_params mparams = llama_model_default_params();
    g_model = llama_model_load_from_file(path, mparams);
    if (!g_model) {
        LOGe("Failed to load model");
        return 1;
    }
    LOGi("Model loaded successfully");
    return 0;
}

int create_context(int n_ctx_req, int n_threads_req, int n_threads_batch_req, int n_batch_req) {
    if (!g_model) { LOGe("No model loaded"); return 1; }

    int n_ctx           = n_ctx_req > 0 ? n_ctx_req : DEFAULT_CONTEXT_SIZE;
    int n_threads       = n_threads_req > 0 ? n_threads_req : 4;
    int n_threads_batch = n_threads_batch_req > 0 ? n_threads_batch_req : n_threads;
    int n_batch         = n_batch_req > 0 ? n_batch_req : DEFAULT_BATCH;

    int trained_ctx = llama_model_n_ctx_train(g_model);
    if (n_ctx > trained_ctx) {
        LOGw("Requested context %d > trained %d; enforcing trained limit", n_ctx, trained_ctx);
        n_ctx = trained_ctx;
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx           = n_ctx;
    cparams.n_batch         = n_batch;
    cparams.n_ubatch        = n_batch;
    cparams.n_threads       = n_threads;
    cparams.n_threads_batch = n_threads_batch;
    // Lets a Stop request interrupt prompt evaluation, which can take tens of
    // seconds on a slow phone, instead of only being seen between tokens.
    cparams.abort_callback      = [](void *) -> bool { return g_stop_generation.load(); };
    cparams.abort_callback_data = nullptr;

    if (g_batch_ready) { llama_batch_free(g_batch); g_batch_ready = false; }
    if (g_context) { llama_free(g_context); g_context = nullptr; }
    g_kv_tokens.clear();

    g_context = llama_init_from_model(g_model, cparams);
    if (!g_context) {
        LOGe("Failed to create context");
        return 2;
    }

    g_batch       = llama_batch_init(n_batch, 0, 1);
    g_batch_ready = true;
    g_n_batch     = n_batch;
    try {
        g_chat_templates = common_chat_templates_init(g_model, "");

        // Ask the model's own chat template how it frames reasoning, so the app knows
        // the exact opening/closing markers instead of guessing a tag family.
        common_chat_templates_inputs tinputs;
        common_chat_msg              probe;
        probe.role    = "user";
        probe.content = "hi";
        tinputs.messages.push_back(probe);
        tinputs.add_generation_prompt = true;
        common_chat_params tp = common_chat_templates_apply(g_chat_templates.get(), tinputs);

        g_supports_thinking = tp.supports_thinking;
        g_think_start       = tp.thinking_start_tag;
        g_think_ends        = tp.thinking_end_tags;

        LOGi("Chat template reasoning: supports_thinking=%d start='%s' ends=%zu",
             (int) g_supports_thinking, g_think_start.c_str(), g_think_ends.size());
    } catch (const std::exception & e) {
        // A strict or broken chat template (custom GGUFs) must not abort the process.
        LOGe("Chat template setup failed: %s", e.what());
        return 3;
    }

    set_sampler(0.7f, 0.9f, -1);

    LOGi("Context created: n_ctx=%d, threads=%d, threads_batch=%d, batch=%d", n_ctx, n_threads, n_threads_batch, n_batch);
    return 0;
}

void set_sampler(float temp, float top_p, int seed) {
    if (!g_model) return;
    if (g_sampler) { common_sampler_free(g_sampler); g_sampler = nullptr; }
    common_params_sampling sparams;
    sparams.temp  = temp;
    sparams.top_p = top_p;
    // Without a repetition penalty small models degenerate into loops, especially
    // after a duplicated prompt turn.
    sparams.penalty_last_n = 64;
    sparams.penalty_repeat = 1.1f;
    if (seed >= 0) sparams.seed = (uint32_t) seed;
    g_sampler = common_sampler_init(g_model, sparams);
}

void reset_chat() {
    g_stop_generation = false;
    g_generating      = false;
    g_stop_pos        = 0;
    kv_clear();
}

void set_prefix_reuse(bool enabled) { g_prefix_reuse = enabled; }

int submit(std::vector<std::pair<std::string, std::string>> msgs, int max_tokens_req, bool enable_thinking) {
    g_stats = SubmitStats();
    if (!g_context) { LOGe("No context"); return 1; }

    g_enable_thinking = enable_thinking;
    g_generating      = false;
    g_stop_pos        = 0;
    // A Stop only ends the generation it was pressed for.
    g_stop_generation = false;

    msgs.erase(std::remove_if(msgs.begin(), msgs.end(),
                              [](const std::pair<std::string, std::string> & m) {
                                  return m.first.empty() || m.second.empty();
                              }),
               msgs.end());
    if (msgs.empty()) { LOGe("No usable messages"); return 2; }

    const int max_tokens = max_tokens_req > 0 ? max_tokens_req : 512;
    const int n_ctx      = (int) llama_n_ctx(g_context);
    // Room kept free for the answer. Without it a prompt that just fits leaves
    // nothing to generate into.
    const int  reserve     = std::min(max_tokens, std::max(64, n_ctx / 8));
    const int  budget      = n_ctx - OVERFLOW_HEADROOM - reserve;
    const bool add_special = g_chat_templates && common_chat_templates_was_explicit(g_chat_templates.get());

    // Render and tokenize the kept turns: an optional leading system turn plus
    // msgs[start..]. Formatting depends on the turns before it, so the whole kept
    // set is re-rendered whenever it changes.
    const int64_t t_render = llama_time_us();
    const size_t  first    = (msgs.size() > 1 && msgs[0].first == "system") ? 1 : 0;
    size_t        start    = first;
    llama_tokens  prompt;
    try {
        std::vector<common_chat_msg> history;
        for (int attempt = 0; attempt < 64; attempt++) {
            history.clear();
            prompt.clear();
            for (size_t mi = 0; mi < msgs.size(); mi++) {
                if (mi >= first && mi < start) continue;
                const bool is_last = (mi == msgs.size() - 1);
                // Only the final user turn opens an assistant turn to generate from.
                const bool  generate_from_here = is_last && msgs[mi].first == "user";
                std::string formatted = chat_format_and_add(history, msgs[mi].first, msgs[mi].second, generate_from_here);
                // parse_special MUST be true: the rendered prompt contains the model's own
                // control tokens (e.g. <|im_start|>/<|im_end|>).
                llama_tokens piece = common_tokenize(g_context, formatted, add_special, /*parse_special=*/true);
                prompt.insert(prompt.end(), piece.begin(), piece.end());
            }
            if ((int) prompt.size() <= budget) break;

            // Too long: forget the OLDEST turns first (never the turn being answered),
            // resuming at a user turn so roles keep alternating.
            if (start + 1 < msgs.size()) {
                start++;
                while (start + 1 < msgs.size() && msgs[start].first != "user") start++;
                continue;
            }
            // Only the system turn and the final turn are left: shorten the larger one.
            std::string & victim =
                (first == 1 && msgs[0].second.size() > msgs.back().second.size()) ? msgs[0].second : msgs.back().second;
            size_t keep = (size_t) ((double) victim.size() * budget / (double) prompt.size() * 0.9);
            if (keep >= victim.size()) keep = victim.size() > 16 ? victim.size() - 16 : 0;
            // Do not cut inside a UTF-8 sequence.
            while (keep > 0 && ((unsigned char) victim[keep] & 0xC0) == 0x80) keep--;
            if (keep == 0) break;
            victim.resize(keep);
        }
    } catch (const std::exception & e) {
        // Strict templates raise on role sequences they do not support.
        LOGe("Chat template failed: %s", e.what());
        return 4;
    }
    g_stats.render_ms     = ms_since(t_render);
    g_stats.n_prompt      = (int) prompt.size();
    g_stats.dropped_turns = (int) (start - first);
    if ((int) prompt.size() > budget || prompt.empty()) {
        LOGe("Prompt does not fit the context (%zu tokens, budget %d)", prompt.size(), budget);
        return 3;
    }
    if (start > first) LOGw("Context full: dropped %zu oldest turns", start - first);

    // Keep the part of the KV cache this prompt shares with the previous one. At least
    // the final token is always evaluated again: sampling needs its logits.
    size_t n_keep = 0;
    if (g_prefix_reuse) {
        const size_t limit = std::min(g_kv_tokens.size(), prompt.size() - 1);
        while (n_keep < limit && g_kv_tokens[n_keep] == prompt[n_keep]) n_keep++;
    }
    if (n_keep == 0) kv_clear(); else kv_truncate(n_keep);
    n_keep           = g_kv_tokens.size(); // 0 when the memory could not drop a partial range
    g_stats.n_reused = (int) n_keep;

    const int64_t t_prefill = llama_time_us();
    const int     rc        = decode_from(prompt, n_keep);
    g_stats.prefill_ms      = ms_since(t_prefill);
    g_stats.n_decoded       = (int) (g_kv_tokens.size() - n_keep);
    if (rc != 0) {
        // A Stop during prompt evaluation is a normal, empty generation. What was
        // evaluated stays cached, so re-sending the same question resumes from there.
        return g_stop_generation.load() ? 0 : 5;
    }

    // Never run past the context: decoding at pos >= n_ctx fails mid-sentence.
    g_stop_pos = std::min((llama_pos) g_kv_tokens.size() + max_tokens, (llama_pos) n_ctx);
    // The stop flag is NOT cleared here: a Stop pressed while the prompt was being
    // evaluated must still end this generation.
    g_generating = !g_stop_generation.load();
    LOGi("Prompt ready: %d tokens, %d reused, %d evaluated in %.0f ms (render %.0f ms)",
         g_stats.n_prompt, g_stats.n_reused, g_stats.n_decoded, g_stats.prefill_ms, g_stats.render_ms);
    return 0;
}

bool next_token(std::string & piece) {
    piece.clear();
    if (!g_context || !g_generating) return false;
    if (g_stop_generation || (llama_pos) g_kv_tokens.size() >= g_stop_pos || !g_sampler) {
        g_generating = false;
        return false;
    }

    llama_token id = common_sampler_sample(g_sampler, g_context, -1);
    common_sampler_accept(g_sampler, id, true);

    if (llama_vocab_is_eog(llama_model_get_vocab(g_model), id)) {
        g_generating = false;
        return false;
    }

    // special=false keeps ordinary template/control tokens out of the visible
    // answer. Reasoning delimiters (e.g. </think>) are special tokens that render
    // to nothing this way, so re-render them — the app needs to see the marker to
    // split the reasoning trace from the final answer. Normal text is identical
    // under either flag, so only special tokens are affected.
    piece = common_token_to_piece(g_context, id, /*special=*/false);
    if (piece.empty()) {
        piece = common_token_to_piece(g_context, id, /*special=*/true);
    }

    common_batch_clear(g_batch);
    common_batch_add(g_batch, id, (llama_pos) g_kv_tokens.size(), {0}, true);
    if (llama_decode(g_context, g_batch) != 0) {
        if (!g_stop_generation.load()) LOGe("llama_decode failed during generation");
        g_generating = false;
        piece.clear();
        return false;
    }
    g_kv_tokens.push_back(id);
    return true;
}

void stop() {
    g_stop_generation = true;
    g_generating      = false;
}

const SubmitStats & last_stats() { return g_stats; }

ThinkingInfo thinking_info() {
    ThinkingInfo info;
    info.supported = g_supports_thinking;
    info.start     = g_think_start;
    info.ends      = g_think_ends;
    return info;
}

int context_size() { return g_context ? (int) llama_n_ctx(g_context) : 0; }

void unload() { free_all(); }

} // namespace alal
