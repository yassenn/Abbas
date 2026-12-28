#include "chat_core.h"

#include <algorithm>
#include <atomic>
#include <cctype>
#include <exception>
#include <stdexcept>

#include "chat.h"
#include "common.h"
#include "control_text.h"
#include "ggml-backend.h"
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

// Models with a recurrent state (hybrid architectures such as Qwen3.5 and LFM2.5) cannot
// drop the tail of their memory: the state for earlier positions is gone. For them a
// snapshot of the recurrent state is kept at the end of the last user turn, the point the
// next prompt still shares, and restored instead of re-reading the whole conversation.
static bool g_needs_checkpoint = false;

struct Checkpoint {
    size_t               pos = 0; // tokens evaluated when it was taken; 0 = none
    std::vector<uint8_t> data;
    void drop() { pos = 0; data.clear(); }
};
// Two snapshots: after the system turn (shared by every prompt until the system text
// changes, so a new chat or a regenerated answer starts from it) and after the last user
// turn (shared by the next follow-up).
static Checkpoint g_cp_base;
static Checkpoint g_cp_tail;

static SubmitStats g_stats;

static std::string g_gpu_name; // "" = the model runs on the CPU

static ggml_backend_dev_t first_gpu() {
    for (size_t i = 0; i < ggml_backend_dev_count(); i++) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        const auto type = ggml_backend_dev_type(dev);
        if (type == GGML_BACKEND_DEVICE_TYPE_GPU || type == GGML_BACKEND_DEVICE_TYPE_IGPU) return dev;
    }
    return nullptr;
}

// Reasoning delimiters declared by the loaded model's chat template.
static bool                     g_supports_thinking = false;
static std::string              g_think_start;
static std::vector<std::string> g_think_ends;
// Appended to the generation prompt when thinking is off, for templates that ignore the
// enable_thinking flag: it closes the reasoning block so the model answers directly.
// Empty when the template honours the flag itself (or has no reasoning block).
static std::string g_thinking_off_suffix;

// Text of the model's control tokens. Message text must not turn into them (see submit).
static alal::ControlText g_control_text;

static void load_control_text() {
    const llama_vocab * vocab = llama_model_get_vocab(g_model);
    std::vector<std::string> texts;
    for (llama_token t = 0; t < llama_vocab_n_tokens(vocab); t++) {
        if (!(llama_vocab_get_attr(vocab, t) & (LLAMA_TOKEN_ATTR_CONTROL | LLAMA_TOKEN_ATTR_UNKNOWN))) continue;
        const char * text = llama_vocab_get_text(vocab, t);
        if (text) texts.emplace_back(text);
    }
    g_control_text = alal::ControlText(std::move(texts));
}

// ── Helpers ──────────────────────────────────────────────────────────────

static double ms_since(int64_t t0_us) { return (double) (llama_time_us() - t0_us) / 1000.0; }

static void kv_clear() {
    if (g_context) llama_memory_clear(llama_get_memory(g_context), false);
    g_kv_tokens.clear();
    g_cp_base.drop();
    g_cp_tail.drop();
}

// Remember the recurrent state as it is now (after g_kv_tokens.size() tokens).
static void checkpoint_take(Checkpoint & cp) {
    cp.drop();
    const llama_state_seq_flags flags = LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY;
    const size_t                size  = llama_state_seq_get_size_ext(g_context, 0, flags);
    if (size == 0 || g_kv_tokens.empty()) return;
    cp.data.resize(size);
    if (llama_state_seq_get_data_ext(g_context, cp.data.data(), size, 0, flags) != size) {
        cp.drop();
        return;
    }
    cp.pos = g_kv_tokens.size();
}

// Go back to a snapshot: restore the recurrent state, then drop what came after it.
static bool checkpoint_restore(const Checkpoint & cp) {
    if (cp.pos == 0 || cp.pos > g_kv_tokens.size()) return false;
    const llama_state_seq_flags flags = LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY;
    if (llama_state_seq_set_data_ext(g_context, cp.data.data(), cp.data.size(), 0, flags) == 0) return false;
    if (cp.pos < g_kv_tokens.size() && !llama_memory_seq_rm(llama_get_memory(g_context), 0, (llama_pos) cp.pos, -1)) {
        return false;
    }
    g_kv_tokens.resize(cp.pos);
    return true;
}

// Keep at most the first [n_keep] tokens of the KV cache. Memory that cannot drop a
// partial range goes back to the latest snapshot inside the kept part, and is cleared
// when there is none.
static void kv_truncate(size_t n_keep) {
    if (n_keep >= g_kv_tokens.size()) return;
    if (g_cp_tail.pos > n_keep) g_cp_tail.drop();
    if (g_cp_base.pos > n_keep) g_cp_base.drop();
    if (n_keep > 0 && llama_memory_seq_rm(llama_get_memory(g_context), 0, (llama_pos) n_keep, -1)) {
        g_kv_tokens.resize(n_keep);
        return;
    }
    if (n_keep > 0 && checkpoint_restore(g_cp_tail)) return;
    g_cp_tail.drop();
    if (n_keep > 0 && checkpoint_restore(g_cp_base)) return;
    kv_clear();
}

// Evaluate tokens[from..to) at the positions that follow the KV cache, in batches. The
// last token of the prompt asks for logits so sampling can start. Returns 0 on success.
static int decode_range(const llama_tokens & tokens, size_t from, size_t to) {
    for (size_t i = from; i < to; i += (size_t) g_n_batch) {
        const size_t cur = std::min(to - i, (size_t) g_n_batch);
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
                if (!checkpoint_restore(g_cp_tail) && !checkpoint_restore(g_cp_base)) kv_clear();
            }
            return 1;
        }
        g_kv_tokens.insert(g_kv_tokens.end(), tokens.begin() + (long) i, tokens.begin() + (long) (i + cur));
    }
    return 0;
}

// Marker that closes the reasoning block. A plain XML-style opening tag ("<think>") is
// mirrored ("</think>"): the template's own end tags can carry an empty first entry or a
// tool-call tag (Qwen3.5 reports ends=["", "<tool_call>"]). Any other opening marker
// (Gemma 4 uses "<|channel>") cannot be mirrored, so the template's end tag is used.
static std::string thinking_close_tag() {
    const std::string & s = g_think_start;
    if (s.size() >= 3 && s.front() == '<' && s.back() == '>') {
        const std::string inner = s.substr(1, s.size() - 2);
        const bool plain = std::all_of(inner.begin(), inner.end(), [](unsigned char c) {
            return std::isalnum(c) || c == '_' || c == '-';
        });
        if (plain) return "</" + inner + ">";
    }
    for (const auto & t : g_think_ends) {
        if (!t.empty()) return t;
    }
    return "";
}

// Strict templates raise on conversations they do not expect (a system turn, two turns of
// the same role in a row, a leading assistant turn). This rewrites the conversation into
// the one shape every template accepts: user/assistant alternating, starting with user,
// with the system text folded into the first user turn.
static std::vector<common_chat_msg> relax_roles(const std::vector<common_chat_msg> & in) {
    std::vector<common_chat_msg> out;
    std::string                  system;
    for (const auto & m : in) {
        if (m.role == "system") {
            if (!system.empty()) system += "\n\n";
            system += m.content;
            continue;
        }
        if (out.empty() && m.role != "user") continue; // nothing to answer yet
        if (!out.empty() && out.back().role == m.role) {
            out.back().content += "\n\n" + m.content;
            continue;
        }
        out.push_back(m);
    }
    if (!system.empty()) {
        if (out.empty()) {
            common_chat_msg m;
            m.role    = "user";
            m.content = system;
            out.push_back(m);
        } else {
            out.front().content = system + "\n\n" + out.front().content;
        }
    }
    return out;
}

static std::string apply_template(const std::vector<common_chat_msg> & msgs, bool add_ass, bool enable_thinking,
                                  bool use_jinja) {
    common_chat_templates_inputs inputs;
    inputs.messages              = msgs;
    inputs.add_generation_prompt = add_ass;
    inputs.use_jinja             = use_jinja;
    inputs.enable_thinking       = enable_thinking;
    return common_chat_templates_apply(g_chat_templates.get(), inputs).prompt;
}

// Render the whole conversation in one pass with the model's own (Jinja) chat template.
// The old per-message path used llama.cpp's built-in list of known template families,
// which rejects any model outside it (Gemma 4) and re-rendered the history once per turn.
// Order: the model's template as is; the same with relaxed roles; the built-in families.
// Throws only when none of them can render the conversation.
static std::string render_prompt(const std::vector<common_chat_msg> & msgs, bool add_ass, bool enable_thinking) {
    std::string out;
    std::string first_error;
    bool        done = false;
    for (int step = 0; step < 4 && !done; step++) {
        const bool jinja   = step < 2;
        const bool relaxed = (step % 2) == 1;
        try {
            out  = apply_template(relaxed ? relax_roles(msgs) : msgs, add_ass, enable_thinking, jinja);
            done = !out.empty();
            if (done && step > 0) LOGw("Chat template fallback %d used", step);
        } catch (const std::exception & e) {
            if (first_error.empty()) first_error = e.what();
        }
    }
    if (!done) throw std::runtime_error(first_error.empty() ? "empty prompt" : first_error);
    if (add_ass && !enable_thinking) out += g_thinking_off_suffix;
    return out;
}

static void free_all() {
    g_stop_generation = false;
    g_generating      = false;
    g_stop_pos        = 0;
    g_kv_tokens.clear();
    g_cp_base.drop();
    g_cp_tail.drop();
    g_needs_checkpoint = false;
    if (g_sampler) { common_sampler_free(g_sampler); g_sampler = nullptr; }
    g_chat_templates.reset();
    g_supports_thinking = false;
    g_think_start.clear();
    g_think_ends.clear();
    g_thinking_off_suffix.clear();
    if (g_batch_ready) { llama_batch_free(g_batch); g_batch_ready = false; }
    if (g_context) { llama_free(g_context); g_context = nullptr; }
    if (g_model)   { llama_model_free(g_model); g_model = nullptr; }
}

// ── API ──────────────────────────────────────────────────────────────────

// Chat and speech recognition share the backends: whoever comes first sets them up.
static bool g_backend_ready = false;

void backend_init(const char * backend_dir) {
    if (g_backend_ready) return;
    if (backend_dir != nullptr) ggml_backend_load_all_from_path(backend_dir);
    llama_backend_init();
    g_backend_ready = true;
}

void backend_free() {
    free_all();
    llama_backend_free();
    g_backend_ready = false;
}

bool gpu_available() { return first_gpu() != nullptr; }

std::string gpu_in_use() { return g_gpu_name; }

int load_model(const char * path, bool use_gpu) {
    free_all();
    llama_model_params mparams = llama_model_default_params();
    ggml_backend_dev_t gpu = use_gpu ? first_gpu() : nullptr;
    // An empty device list keeps llama.cpp off the GPU completely: no driver start-up,
    // no kernel compilation, no graphics memory.
    static ggml_backend_dev_t no_devices[] = {nullptr};
    if (!gpu) mparams.devices = no_devices;
    g_gpu_name = gpu ? ggml_backend_dev_description(gpu) : "";
    LOGi("Processor: %s", gpu ? g_gpu_name.c_str() : "CPU");
    g_model = llama_model_load_from_file(path, mparams);
    if (!g_model) {
        LOGe("Failed to load model");
        g_gpu_name.clear();
        return 1;
    }
    load_control_text();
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
    g_cp_base.drop();
    g_cp_tail.drop();
    g_needs_checkpoint = llama_model_is_hybrid(g_model) || llama_model_is_recurrent(g_model);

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
    } catch (const std::exception & e) {
        LOGe("Chat template setup failed: %s", e.what());
        return 3;
    }
    g_supports_thinking = false;
    g_think_start.clear();
    g_think_ends.clear();
    g_thinking_off_suffix.clear();
    try {
        // Ask the model's own chat template how it frames reasoning, so the app knows
        // the exact opening/closing markers instead of guessing a tag family.
        common_chat_templates_inputs tinputs;
        common_chat_msg              probe;
        probe.role    = "user";
        probe.content = "hi";
        tinputs.messages.push_back(probe);
        tinputs.add_generation_prompt = true;
        tinputs.enable_thinking       = true;
        const common_chat_params on = common_chat_templates_apply(g_chat_templates.get(), tinputs);

        g_supports_thinking = on.supports_thinking;
        g_think_start       = on.thinking_start_tag;
        g_think_ends        = on.thinking_end_tags;

        if (g_supports_thinking) {
            // A template that honours enable_thinking renders a different generation
            // prompt when it is off. One that ignores it needs the block closed by hand.
            tinputs.enable_thinking      = false;
            const common_chat_params off = common_chat_templates_apply(g_chat_templates.get(), tinputs);
            if (off.prompt == on.prompt) g_thinking_off_suffix = thinking_close_tag();
        }
        LOGi("Chat template reasoning: supports_thinking=%d start='%s' ends=%zu honours_flag=%d",
             (int) g_supports_thinking, g_think_start.c_str(), g_think_ends.size(),
             (int) g_thinking_off_suffix.empty());
    } catch (const std::exception & e) {
        // Reasoning markers are optional: a template the analyser cannot read still chats.
        LOGw("Chat template reasoning probe failed: %s", e.what());
    }

    set_sampler(0.7f, 0.9f, -1);

    LOGi("Context created: n_ctx=%d, threads=%d, threads_batch=%d, batch=%d", n_ctx, n_threads, n_threads_batch, n_batch);
    return 0;
}

void set_sampler(float temp, float top_p, int seed, float frequency_penalty, float presence_penalty) {
    if (!g_model) return;
    if (g_sampler) { common_sampler_free(g_sampler); g_sampler = nullptr; }
    common_params_sampling sparams;
    sparams.temp  = temp;
    sparams.top_p = top_p;
    // Without a repetition penalty small models degenerate into loops, especially
    // after a duplicated prompt turn.
    sparams.penalty_last_n = 64;
    sparams.penalty_repeat = 1.1f;
    sparams.penalty_freq    = frequency_penalty;
    sparams.penalty_present = presence_penalty;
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

    g_generating      = false;
    g_stop_pos        = 0;
    // The stop flag is NOT cleared here: the caller clears it with reset_stop() before it
    // decides to start, so a Stop that lands between that decision and this call still counts.

    msgs.erase(std::remove_if(msgs.begin(), msgs.end(),
                              [](const std::pair<std::string, std::string> & m) {
                                  return m.first.empty() || m.second.empty();
                              }),
               msgs.end());
    if (msgs.empty()) { LOGe("No usable messages"); return 2; }

    // The rendered prompt is read with control tokens on, because the template needs them. In the
    // text of a message (a web page, a document, an SMS) they would end the turn and start another
    // one, so there they are broken up. The same text always gives the same result, which keeps
    // the cached prefix valid.
    for (auto & m : msgs) g_control_text.disarm(m.second);

    const int max_tokens = max_tokens_req > 0 ? max_tokens_req : 512;
    const int n_ctx      = (int) llama_n_ctx(g_context);
    // Room kept free for the answer. Without it a prompt that just fits leaves
    // nothing to generate into.
    const int  reserve     = std::min(max_tokens, std::max(64, n_ctx / 8));
    const int  budget      = n_ctx - OVERFLOW_HEADROOM - reserve;

    // Render and tokenize the kept turns: an optional leading system turn plus
    // msgs[start..]. The whole kept set is rendered in one template pass.
    const int64_t t_render = llama_time_us();
    const size_t  first    = (msgs.size() > 1 && msgs[0].first == "system") ? 1 : 0;
    size_t        start    = first;
    llama_tokens  prompt;
    // Only a final user turn opens an assistant turn to generate from.
    const bool generate_from_last = msgs.back().first == "user";
    std::vector<common_chat_msg> kept;
    try {
        std::vector<common_chat_msg> & history = kept;
        for (int attempt = 0; attempt < 64; attempt++) {
            history.clear();
            for (size_t mi = 0; mi < msgs.size(); mi++) {
                if (mi >= first && mi < start) continue;
                common_chat_msg m;
                m.role    = msgs[mi].first;
                m.content = msgs[mi].second;
                history.push_back(std::move(m));
            }
            const std::string rendered = render_prompt(history, generate_from_last, enable_thinking);
            // parse_special MUST be true: the rendered prompt contains the model's own
            // control tokens (e.g. <|im_start|>/<|im_end|>). add_special adds the BOS the
            // vocabulary asks for; the template pass leaves it out to avoid a double BOS.
            prompt = common_tokenize(g_context, rendered, /*add_special=*/true, /*parse_special=*/true);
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
    n_keep           = g_kv_tokens.size(); // less than asked when the memory went back to its snapshot
    g_stats.n_reused = (int) n_keep;

    // Snapshot positions for memory that cannot be truncated: the end of the system turn
    // and the end of the conversation before the assistant turn is opened (where the next
    // turn's prompt stops matching this one).
    size_t base_end = 0, shared_end = 0;
    if (g_needs_checkpoint && g_prefix_reuse) {
        const auto shared_with = [&](const std::vector<common_chat_msg> & part) -> size_t {
            try {
                const llama_tokens t = common_tokenize(g_context, render_prompt(part, false, enable_thinking), true, true);
                const size_t limit = std::min(t.size(), prompt.size() - 1);
                size_t       n     = 0;
                while (n < limit && t[n] == prompt[n]) n++;
                return n;
            } catch (const std::exception &) {
                return 0;
            }
        };
        if (generate_from_last) shared_end = shared_with(kept);
        // The system turn ends where this prompt and "same system text, other question"
        // part ways. Templates refuse a conversation that is only a system turn.
        if (g_cp_base.pos == 0 && kept.size() > 1 && kept.front().role == "system") {
            common_chat_msg other;
            other.role    = "user";
            other.content = "\x1f";
            base_end      = shared_with({kept.front(), other});
        }
    }

    const int64_t t_prefill = llama_time_us();
    int           rc        = 0;
    size_t        at        = n_keep;
    // Stop at each snapshot position on the way.
    if (base_end > at) {
        rc = decode_range(prompt, at, base_end);
        if (rc == 0) { at = base_end; checkpoint_take(g_cp_base); }
    }
    if (rc == 0 && shared_end > at) {
        rc = decode_range(prompt, at, shared_end);
        if (rc == 0) { at = shared_end; checkpoint_take(g_cp_tail); }
    }
    if (rc == 0) rc = decode_range(prompt, at, prompt.size());
    g_stats.prefill_ms      = ms_since(t_prefill);
    g_stats.n_decoded       = (int) (g_kv_tokens.size() - n_keep);
    g_stats.snapshot_bytes  = g_cp_base.data.size() + g_cp_tail.data.size();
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

void reset_stop() { g_stop_generation = false; }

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
