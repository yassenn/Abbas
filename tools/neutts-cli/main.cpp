// Host tool for the NeuTTS Darija voice: the same C++ the phone runs, driven from a shell.
//
//   neutts-cli phonemes <espeak-ng-data dir> < lines.txt            one line of IPA per input line
//   neutts-cli speak <model.gguf> <espeak-ng-data dir> <voice.txt> <threads> <seed> "<text>"
//                                                                    prints the codec tokens
//
//   neutts-cli transcribe <asr.gguf> <mmproj.gguf> <threads> <file.f32>...
//                                                                    what the Darija recognizer hears
//                                                                    (raw 16 kHz float samples)
//
// <voice.txt>: line 1 the reference phonemes, line 2 the reference codes separated by spaces.
#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iostream>
#include <iterator>
#include <sstream>
#include <string>
#include <vector>

#include "asr_core.h"
#include "llama.h"
#include "tts_core.h"
#include "tts_phonemes.h"

int main(int argc, char ** argv) {
    const std::string mode = argc > 1 ? argv[1] : "";
    if (mode == "phonemes" && argc == 3) {
        if (alal_tts::phonemes_init(argv[2]) != 0) { fprintf(stderr, "espeak-ng data did not load\n"); return 2; }
        std::string line;
        while (std::getline(std::cin, line)) std::cout << alal_tts::phonemize(line) << "\n";
        return 0;
    }
    if (mode == "speak" && argc == 8) {
        llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
        llama_backend_init();
        if (alal_tts::phonemes_init(argv[3]) != 0) { fprintf(stderr, "espeak-ng data did not load\n"); return 2; }
        std::ifstream voice(argv[4]);
        std::string ref_phonemes, code_line;
        std::getline(voice, ref_phonemes);
        std::getline(voice, code_line);
        std::vector<int> ref_codes;
        std::istringstream in(code_line);
        for (int c; in >> c;) ref_codes.push_back(c);
        if (ref_phonemes.empty() || ref_codes.empty()) { fprintf(stderr, "bad voice file\n"); return 2; }
        const int rc_load = alal_tts::load(argv[2], atoi(argv[5]));
        if (rc_load != 0) { fprintf(stderr, "model did not load (%d)\n", rc_load); return 2; }
        const std::string phonemes = alal_tts::phonemize(argv[7]);
        fprintf(stderr, "phonemes: %s\n", phonemes.c_str());
        // About the limit the app uses (NeuTtsSpeech.maxCodes): a take that runs on is cut there.
        const int max_codes = std::min<int>(1500, 100 + 6 * (int) phonemes.size());
        std::vector<int> codes;
        const int rc = alal_tts::generate(alal_tts::build_prompt(ref_phonemes, ref_codes, phonemes), max_codes, (unsigned) atoi(argv[6]), codes);
        const alal_tts::Stats s = alal_tts::last_stats();
        fprintf(stderr, "rc=%d prompt_tokens=%d prompt_ms=%.0f codes=%d gen_ms=%.0f codes_per_s=%.1f\n",
                rc, s.prompt_tokens, s.prompt_ms, s.codes, s.gen_ms, s.gen_ms > 0 ? s.codes * 1000.0 / s.gen_ms : 0.0);
        for (size_t i = 0; i < codes.size(); i++) printf(i ? " %d" : "%d", codes[i]);
        printf("\n");
        alal_tts::unload();
        return rc;
    }
    if (mode == "transcribe" && argc >= 6) {
        llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
        llama_backend_init();
        const int rc = alal_asr::load(argv[2], argv[3], atoi(argv[4]));
        if (rc != 0) { fprintf(stderr, "recognizer did not load (%d)\n", rc); return 2; }
        for (int i = 5; i < argc; i++) {
            std::ifstream in(argv[i], std::ios::binary);
            const std::string raw((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
            std::vector<float> pcm(raw.size() / sizeof(float));
            memcpy(pcm.data(), raw.data(), pcm.size() * sizeof(float));
            std::string text;
            alal_asr::transcribe(pcm.data(), pcm.size(), 256, text);
            for (char & c : text) if (c == '\n') c = ' ';
            std::cout << argv[i] << "\t" << text << "\n";
        }
        alal_asr::unload();
        return 0;
    }
    fprintf(stderr, "usage: neutts-cli phonemes <espeak-ng-data> | speak <model.gguf> <espeak-ng-data> <voice.txt> <threads> <seed> <text> | transcribe <asr.gguf> <mmproj.gguf> <threads> <file.f32>...\n");
    return 1;
}
