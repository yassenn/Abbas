// Host harness for asr_core: reads raw f32le 16 kHz mono files and prints the model's answer.
#include <chrono>
#include <cstdio>
#include <fstream>
#include <string>
#include <vector>
#include "asr_core.h"
#include "llama.h"
int main(int argc, char ** argv) {
    if (argc < 4) return 2;
    llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
    llama_backend_init();
    int rc = alal_asr::load(argv[1], argv[2], 4);
    if (rc != 0) { fprintf(stderr, "load failed %d\n", rc); return 1; }
    for (int i = 3; i < argc; i++) {
        std::ifstream f(argv[i], std::ios::binary);
        std::vector<char> raw((std::istreambuf_iterator<char>(f)), std::istreambuf_iterator<char>());
        std::string out;
        auto t0 = std::chrono::steady_clock::now();
        rc = alal_asr::transcribe((const float *) raw.data(), raw.size() / 4, 256, out);
        double s = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
        printf("%s\t%d\t%.2f\t%.2f\t%s\n", argv[i], rc, raw.size() / 4 / 16000.0, s, out.c_str());
        fflush(stdout);
    }
    alal_asr::unload();
    return 0;
}
