// Host check for an image model: opens it with the vendored stable-diffusion.cpp using the same
// options as the app's JNI bridge, makes pictures and writes them as PPM. Prints timings only.
// Usage: sd-host-check <model> <out.ppm> [steps=1] [cfg=1] [size=512] [runs=2] [prompt]
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <string>

#include "stable-diffusion.h"

static double seconds_since(std::chrono::steady_clock::time_point t) {
    return std::chrono::duration<double>(std::chrono::steady_clock::now() - t).count();
}

int main(int argc, char** argv) {
    if (argc < 3) {
        std::fprintf(stderr, "usage: %s <model> <out.ppm> [steps] [cfg] [size] [runs] [prompt]\n", argv[0]);
        return 2;
    }
    const int steps = argc > 3 ? std::atoi(argv[3]) : 1;
    const double cfg = argc > 4 ? std::atof(argv[4]) : 1.0;
    const int size = argc > 5 ? std::atoi(argv[5]) : 512;
    const int runs = argc > 6 ? std::atoi(argv[6]) : 2;
    const std::string prompt = argc > 7 ? argv[7] : "a red fox in a snowy forest, golden hour";

    auto t = std::chrono::steady_clock::now();
    sd_ctx_opt_t* copt = sd_ctx_opt_create();
    sd_ctx_t* ctx = nullptr;
    if (copt == nullptr || sd_opt_set_string(copt, "model_path", argv[1]) != SD_STATUS_OK ||
        sd_opt_set_int(copt, "n_threads", 4) != SD_STATUS_OK || sd_opt_set_bool(copt, "run_once", false) != SD_STATUS_OK ||
        sd_ctx_create(copt, &ctx) != SD_STATUS_OK) {
        std::fprintf(stderr, "open failed: %s\n", sd_get_last_error());
        return 1;
    }
    sd_opt_free(copt);
    std::printf("open_s=%.2f\n", seconds_since(t));

    for (int run = 0; run < runs; run++) {
        t = std::chrono::steady_clock::now();
        sd_img_gen_opt_t* opt = sd_img_gen_opt_create();
        sd_result_t* result = nullptr;
        bool ok = opt != nullptr && sd_opt_set_string(opt, "prompt", prompt.c_str()) == SD_STATUS_OK &&
                  sd_opt_set_string(opt, "negative_prompt", "") == SD_STATUS_OK &&
                  sd_opt_set_int(opt, "width", size) == SD_STATUS_OK && sd_opt_set_int(opt, "height", size) == SD_STATUS_OK &&
                  sd_opt_set_int(opt, "seed", 42 + run) == SD_STATUS_OK && sd_opt_set_int(opt, "sample.steps", steps) == SD_STATUS_OK &&
                  sd_opt_set_float(opt, "sample.guidance.txt_cfg", cfg) == SD_STATUS_OK;
        if (!ok || sd_generate_image(ctx, opt, &result) != SD_STATUS_OK || result == nullptr || sd_result_get_image_count(result) == 0) {
            std::fprintf(stderr, "generate failed: %s\n", sd_get_last_error());
            return 1;
        }
        const sd_tensor_t* image = sd_result_get_image(result, 0);
        std::printf("run%d_s=%.2f dims=%lldx%lldx%lld\n", run, seconds_since(t), (long long)sd_tensor_dim(image, 0),
                    (long long)sd_tensor_dim(image, 1), (long long)sd_tensor_dim(image, 2));
        std::string out = argv[2];
        if (run > 0) out.insert(out.rfind('.') == std::string::npos ? out.size() : out.rfind('.'), "-" + std::to_string(run));
        // The data is RGB bytes, row by row (dims are channels, width, height): write it as a binary PPM, which any viewer opens.
        const long long w = sd_tensor_dim(image, 1), h = sd_tensor_dim(image, 2);
        if (FILE* f = std::fopen(out.c_str(), "wb")) {
            std::fprintf(f, "P6 %lld %lld 255\n", w, h);
            std::fwrite(sd_tensor_data(image), 1, sd_tensor_byte_size(image), f);
            std::fclose(f);
        } else {
            std::fprintf(stderr, "could not write %s\n", out.c_str());
        }
        sd_result_free(result);
        sd_opt_free(opt);
    }
    sd_ctx_free(ctx);
    return 0;
}
