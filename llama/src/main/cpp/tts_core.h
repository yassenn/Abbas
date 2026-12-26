#pragma once

#include <string>
#include <vector>

// The NeuTTS speech model (a GGUF language model that writes audio codec tokens). It runs next
// to the chat model with its own weights and context.
namespace alal_tts {

// 0 on success, 1 when the model file does not load, 2 when the context cannot be made,
// 3 when the file is not a NeuTTS model (it has no speech tokens).
int  load(const char * model_path, int n_threads);
bool loaded();
void unload();
// Ends a generation in progress from another thread.
void stop();

// The prompt NeuTTS expects: reference phonemes and codes (the voice), then the new phonemes.
std::string build_prompt(const std::string & ref_phonemes, const std::vector<int> & ref_codes, const std::string & phonemes);

// Writes the codec tokens for [prompt] into [codes] (50 per second of speech).
// 0 on success, 1 not loaded, 2 prompt too long, 3 decode error, 4 stopped.
// [on_code] (optional) is called with every new code as it is made.
int generate(const std::string & prompt, int max_codes, unsigned seed, std::vector<int> & codes,
             void (*on_code)(int code, void * user) = nullptr, void * user = nullptr);

// Tokens the last generate() read and wrote, and the time each took, for speed checks.
struct Stats { int prompt_tokens = 0; int codes = 0; double prompt_ms = 0; double gen_ms = 0; };
Stats last_stats();

} // namespace alal_tts
