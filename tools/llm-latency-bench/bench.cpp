// Multi-turn chat latency benchmark for the chat core (chat_core.cpp).
//
// Replays a synthetic conversation and reports, per turn: prompt size, tokens reused from
// the KV cache, tokens evaluated, template+tokenize time, prompt-evaluation time, time to
// first token and generation speed. Run once with prefix reuse off (every turn re-reads
// the whole conversation) and once with it on.
//
// The conversation text is synthetic filler: nothing personal is read or printed.

#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

#include "chat_core.h"
#include "llama.h"

using Clock = std::chrono::steady_clock;

static double ms(Clock::time_point a, Clock::time_point b) {
    return std::chrono::duration<double, std::milli>(b - a).count();
}

static const char * FILLER[] = {
    "the harbour was quiet that morning and the boats were still tied to the pier",
    "she counted the invoices twice before sending the report to the finance team",
    "a small change in the recipe makes the bread rise faster and taste sweeter",
    "the train to the coast leaves at seven and returns shortly after sunset",
    "he repaired the old radio with parts taken from a broken record player",
    "our meeting moved to thursday because the room was booked for training",
};

static std::string filler(int words, int seed) {
    std::string out;
    int n = 0;
    for (int i = seed; n < words; i++) {
        const char * s = FILLER[i % 6];
        for (const char * p = s; *p && n < words; p++) {
            out.push_back(*p);
            if (*p == ' ') n++;
        }
        out.push_back(' ');
        n++;
    }
    return out;
}

struct Options {
    std::string model;
    int  turns = 6, user_words = 40, system_words = 120, gen_tokens = 48;
    int  n_ctx = 4096, threads = 4, threads_batch = 0, batch = 512;
    bool thinking = false, warm = false;
};

struct TurnResult {
    alal::SubmitStats stats;
    double ttft_ms = 0, gen_ms = 0;
    int    gen_tokens = 0;
    std::string answer; // synthetic conversation only; compared between passes, never printed
};

static std::vector<TurnResult> run(const Options & o, bool reuse) {
    std::vector<TurnResult> results;
    alal::set_prefix_reuse(reuse);
    alal::reset_chat();
    alal::set_sampler(0.0f, 1.0f, 1); // greedy: both passes see the same conversation
    std::vector<std::pair<std::string, std::string>> msgs;
    msgs.emplace_back("system", "You are a concise assistant. Background notes: " + filler(o.system_words, 0));
    if (o.warm && reuse) {
        // What the app does right after loading a model: read the system prompt ahead of
        // the first question. Not timed: it happens before the user has typed anything.
        auto warm = msgs;
        warm.emplace_back("user", "Hi");
        if (alal::submit(warm, 1, o.thinking) != 0) { fprintf(stderr, "warm-up failed\n"); exit(2); }
    }
    for (int t = 0; t < o.turns; t++) {
        msgs.emplace_back("user", "Question " + std::to_string(t + 1) + ": " + filler(o.user_words, t + 1) +
                                      "Reply in two short sentences.");
        TurnResult r;
        const auto t0 = Clock::now();
        const int  rc = alal::submit(msgs, o.gen_tokens, o.thinking);
        if (rc != 0) {
            fprintf(stderr, "submit failed (code %d) at turn %d\n", rc, t + 1);
            exit(2);
        }
        r.stats = alal::last_stats();
        std::string answer, piece;
        bool        first = true;
        const auto  g0    = Clock::now();
        while (alal::next_token(piece)) {
            if (first) { r.ttft_ms = ms(t0, Clock::now()); first = false; }
            answer += piece;
            r.gen_tokens++;
        }
        r.gen_ms = ms(g0, Clock::now());
        if (first) r.ttft_ms = ms(t0, Clock::now());
        r.answer = answer;
        results.push_back(r);
        if (answer.empty()) answer = "Understood.";
        msgs.emplace_back("assistant", answer);
    }
    return results;
}

static void print_table(const char * title, const std::vector<TurnResult> & rs) {
    printf("\n### %s\n\n", title);
    printf("| turn | prompt tok | reused | evaluated | render ms | prefill ms | first token ms | gen tok/s |\n");
    printf("|---:|---:|---:|---:|---:|---:|---:|---:|\n");
    double total_ttft = 0;
    int    i = 1;
    for (const auto & r : rs) {
        const double tps = r.gen_ms > 0 ? r.gen_tokens * 1000.0 / r.gen_ms : 0;
        printf("| %d | %d | %d | %d | %.1f | %.0f | %.0f | %.1f |\n", i++, r.stats.n_prompt, r.stats.n_reused,
               r.stats.n_decoded, r.stats.render_ms, r.stats.prefill_ms, r.ttft_ms, tps);
        total_ttft += r.ttft_ms;
    }
    printf("\nSum of time-to-first-token over %zu turns: %.0f ms\n", rs.size(), total_ttft);
}

int main(int argc, char ** argv) {
    Options o;
    for (int i = 1; i < argc; i++) {
        auto next = [&]() -> const char * { return i + 1 < argc ? argv[++i] : ""; };
        if (!strcmp(argv[i], "--model")) o.model = next();
        else if (!strcmp(argv[i], "--turns")) o.turns = atoi(next());
        else if (!strcmp(argv[i], "--user-words")) o.user_words = atoi(next());
        else if (!strcmp(argv[i], "--system-words")) o.system_words = atoi(next());
        else if (!strcmp(argv[i], "--gen-tokens")) o.gen_tokens = atoi(next());
        else if (!strcmp(argv[i], "--ctx")) o.n_ctx = atoi(next());
        else if (!strcmp(argv[i], "--threads")) o.threads = atoi(next());
        else if (!strcmp(argv[i], "--threads-batch")) o.threads_batch = atoi(next());
        else if (!strcmp(argv[i], "--batch")) o.batch = atoi(next());
        else if (!strcmp(argv[i], "--thinking")) o.thinking = true;
        else if (!strcmp(argv[i], "--warm")) o.warm = true;
        else {
            fprintf(stderr,
                    "usage: %s --model file.gguf [--turns 6] [--user-words 40] [--system-words 120]\n"
                    "          [--gen-tokens 48] [--ctx 4096] [--threads 4] [--threads-batch N] [--batch 512] [--thinking] [--warm]\n",
                    argv[0]);
            return 1;
        }
    }
    if (o.model.empty()) { fprintf(stderr, "--model is required\n"); return 1; }

    llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
    alal::backend_init(nullptr);
    const auto l0 = Clock::now();
    if (alal::load_model(o.model.c_str()) != 0) { fprintf(stderr, "model load failed\n"); return 2; }
    const int crc = alal::create_context(o.n_ctx, o.threads, o.threads_batch, o.batch);
    if (crc != 0) { fprintf(stderr, "context failed (code %d)\n", crc); return 2; }
    const double load_ms = ms(l0, Clock::now());

    printf("## LLM latency benchmark\n\n");
    printf("- threads: %d (batch threads: %d), n_ctx: %d, n_batch: %d\n", o.threads,
           o.threads_batch > 0 ? o.threads_batch : o.threads, alal::context_size(), o.batch);
    printf("- conversation: %d turns, ~%d-word questions, ~%d-word system prompt, %d generated tokens per turn\n",
           o.turns, o.user_words, o.system_words, o.gen_tokens);
    printf("- model load + context: %.0f ms\n", load_ms);

    const auto cold = run(o, false);
    print_table("Prefix reuse OFF (whole conversation re-evaluated every turn)", cold);
    const auto warm = run(o, true);
    print_table(o.warm ? "Prefix reuse ON, system prompt read ahead" : "Prefix reuse ON", warm);
    if (!warm.empty() && warm.back().stats.snapshot_bytes > 0) {
        printf("State snapshots held: %.1f MB\n", warm.back().stats.snapshot_bytes / (1024.0 * 1024.0));
    }

    double a = 0, b = 0;
    for (size_t i = 1; i < cold.size(); i++) { a += cold[i].ttft_ms; b += warm[i].ttft_ms; }
    if (b > 0 && cold.size() > 1) {
        printf("\nFollow-up turns (2..%zu): time to first token %.0f ms -> %.0f ms (%.1fx faster)\n", cold.size(),
               a / (cold.size() - 1), b / (warm.size() - 1), a / b);
    }
    // Greedy sampling, so the two passes can be compared. A reused cache evaluates the
    // prompt in different batches, which changes rounding: a few turns may differ in wording.
    size_t same = 0;
    for (size_t i = 0; i < cold.size(); i++) same += cold[i].answer == warm[i].answer ? 1 : 0;
    printf("Answers identical with and without reuse: %zu of %zu turns\n", same, cold.size());
    alal::backend_free();
    return 0;
}
