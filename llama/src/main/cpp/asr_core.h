#pragma once

// Speech recognition with an audio language model (a GGUF model plus its audio projector)
// on llama.cpp's multimodal stack. Separate from the chat model: it has its own model and
// context, so a chat reply can be loaded and generating while this transcribes.
//
// Audio and text stay in memory and are never logged. One thread drives load/transcribe/
// unload; only stop() may be called from another thread.

#include <cstddef>
#include <string>

namespace alal_asr {

// 0 = ok, 1 = model failed to load, 2 = context failed, 3 = audio projector failed or
// has no audio support.
int load(const char * model_path, const char * mmproj_path, int n_threads);

bool loaded();

// Transcribes mono float PCM at sample_rate() Hz. [out] receives the model's raw answer.
// 0 = ok, 1 = nothing loaded, 2 = audio could not be prepared, 3 = evaluation failed,
// 4 = stopped.
int transcribe(const float * pcm, size_t n_samples, int max_tokens, std::string & out);

// Sample rate the model expects, or 0 when nothing is loaded.
int sample_rate();

void stop();

void unload();

} // namespace alal_asr
