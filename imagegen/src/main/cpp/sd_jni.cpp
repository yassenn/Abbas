// JNI bridge to stable-diffusion.cpp. Nothing here logs: prompts and library messages are
// dropped, and errors are returned to Kotlin as short status text.
#include <jni.h>

#include <cstdint>
#include <mutex>
#include <string>

#include "stable-diffusion.h"

namespace {

JavaVM* g_vm = nullptr;
std::mutex g_error_mutex;
std::string g_error;

void set_error(const char* fallback) {
    const char* last = sd_get_last_error();
    std::lock_guard<std::mutex> lock(g_error_mutex);
    g_error = (last != nullptr && last[0] != '\0') ? last : fallback;
}

void quiet_log(enum sd_log_level_t, const char*, void*) {}

struct Progress {
    jobject listener = nullptr;
    jmethodID method = nullptr;
};

void on_progress(const sd_generation_progress_t* p, void* data) {
    auto* progress = static_cast<Progress*>(data);
    if (p == nullptr || progress == nullptr || progress->listener == nullptr || g_vm == nullptr) return;
    JNIEnv* env = nullptr;
    bool attached = false;
    if (g_vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        if (g_vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return;
        attached = true;
    }
    jstring stage = env->NewStringUTF(p->stage != nullptr ? p->stage : "");
    if (stage != nullptr) {
        env->CallVoidMethod(progress->listener, progress->method, stage, static_cast<jlong>(p->completed), static_cast<jlong>(p->total));
        env->DeleteLocalRef(stage);
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
    if (attached) g_vm->DetachCurrentThread();
}

std::string to_string(JNIEnv* env, jstring s) {
    if (s == nullptr) return std::string();
    const char* chars = env->GetStringUTFChars(s, nullptr);
    if (chars == nullptr) return std::string();
    std::string out(chars);
    env->ReleaseStringUTFChars(s, chars);
    return out;
}

}  // namespace

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    g_vm = vm;
    sd_set_log_callback(quiet_log, nullptr, false);
    return JNI_VERSION_1_6;
}

JNIEXPORT jlong JNICALL Java_ai_alal_imagegen_SdJni_nativeCreate(JNIEnv* env, jobject, jstring model_path, jint threads, jboolean keep_loaded) {
    const std::string path = to_string(env, model_path);
    sd_ctx_opt_t* opt = sd_ctx_opt_create();
    sd_ctx_t* ctx = nullptr;
    // run_once: each part of the model is released after its last use, which keeps peak memory down.
    // keep_loaded turns it off, so the next picture from the same context skips loading.
    if (opt == nullptr || sd_opt_set_string(opt, "model_path", path.c_str()) != SD_STATUS_OK ||
        sd_opt_set_int(opt, "n_threads", threads) != SD_STATUS_OK || sd_opt_set_bool(opt, "run_once", keep_loaded == JNI_FALSE) != SD_STATUS_OK ||
        sd_ctx_create(opt, &ctx) != SD_STATUS_OK) {
        set_error("the model could not be opened");
        ctx = nullptr;
    }
    sd_opt_free(opt);
    return reinterpret_cast<jlong>(ctx);
}

// Returns RGB bytes (3 per pixel, row by row) and fills out_size with {width, height}; null on failure or cancel.
JNIEXPORT jbyteArray JNICALL Java_ai_alal_imagegen_SdJni_nativeGenerate(
    JNIEnv* env, jobject, jlong handle, jstring prompt, jstring negative, jint width, jint height, jint steps, jfloat cfg,
    jlong seed, jintArray out_size, jobject listener) {
    auto* ctx = reinterpret_cast<sd_ctx_t*>(handle);
    if (ctx == nullptr) return nullptr;
    const std::string prompt_text = to_string(env, prompt);
    const std::string negative_text = to_string(env, negative);

    Progress progress;
    if (listener != nullptr) {
        jclass cls = env->GetObjectClass(listener);
        progress.method = env->GetMethodID(cls, "onProgress", "(Ljava/lang/String;JJ)V");
        if (progress.method != nullptr) progress.listener = env->NewGlobalRef(listener);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    if (progress.listener != nullptr) sd_ctx_set_progress_callback(ctx, on_progress, &progress, nullptr);
    sd_cancel_generation(ctx, SD_CANCEL_RESET);

    jbyteArray out = nullptr;
    sd_result_t* result = nullptr;
    sd_img_gen_opt_t* opt = sd_img_gen_opt_create();
    bool ok = opt != nullptr && sd_opt_set_string(opt, "prompt", prompt_text.c_str()) == SD_STATUS_OK &&
              sd_opt_set_string(opt, "negative_prompt", negative_text.c_str()) == SD_STATUS_OK &&
              sd_opt_set_int(opt, "width", width) == SD_STATUS_OK && sd_opt_set_int(opt, "height", height) == SD_STATUS_OK &&
              sd_opt_set_int(opt, "seed", seed) == SD_STATUS_OK && sd_opt_set_int(opt, "sample.steps", steps) == SD_STATUS_OK &&
              sd_opt_set_float(opt, "sample.guidance.txt_cfg", cfg) == SD_STATUS_OK;
    sd_status_t status = SD_STATUS_INVALID_ARGUMENT;
    if (ok) status = sd_generate_image(ctx, opt, &result);
    if (!ok) {
        set_error("the image settings were not accepted");
    } else if (status == SD_STATUS_CANCELLED) {
        std::lock_guard<std::mutex> lock(g_error_mutex);
        g_error = "cancelled";
    } else if (status == SD_STATUS_OUT_OF_MEMORY) {
        std::lock_guard<std::mutex> lock(g_error_mutex);
        g_error = "out of memory";
    } else if (status != SD_STATUS_OK || result == nullptr || sd_result_get_image_count(result) == 0) {
        set_error("the image could not be generated");
    } else {
        const sd_tensor_t* image = sd_result_get_image(result, 0);
        const int64_t channels = image != nullptr ? sd_tensor_dim(image, 0) : 0;
        const int64_t w = image != nullptr ? sd_tensor_dim(image, 1) : 0;
        const int64_t h = image != nullptr ? sd_tensor_dim(image, 2) : 0;
        const auto* data = image != nullptr ? static_cast<const jbyte*>(sd_tensor_data(image)) : nullptr;
        const size_t bytes = image != nullptr ? sd_tensor_byte_size(image) : 0;
        if (data == nullptr || channels != 3 || w <= 0 || h <= 0 || bytes != static_cast<size_t>(w * h * 3)) {
            std::lock_guard<std::mutex> lock(g_error_mutex);
            g_error = "the model returned an image in an unexpected format";
        } else {
            out = env->NewByteArray(static_cast<jsize>(bytes));
            if (out != nullptr) {
                env->SetByteArrayRegion(out, 0, static_cast<jsize>(bytes), data);
                const jint size[2] = {static_cast<jint>(w), static_cast<jint>(h)};
                if (out_size != nullptr && env->GetArrayLength(out_size) >= 2) env->SetIntArrayRegion(out_size, 0, 2, size);
            }
        }
    }
    sd_result_free(result);
    sd_opt_free(opt);
    if (progress.listener != nullptr) {
        sd_ctx_set_progress_callback(ctx, nullptr, nullptr, nullptr);
        env->DeleteGlobalRef(progress.listener);
    }
    return out;
}

JNIEXPORT void JNICALL Java_ai_alal_imagegen_SdJni_nativeCancel(JNIEnv*, jobject, jlong handle) {
    auto* ctx = reinterpret_cast<sd_ctx_t*>(handle);
    if (ctx != nullptr) sd_cancel_generation(ctx, SD_CANCEL_ALL);
}

JNIEXPORT void JNICALL Java_ai_alal_imagegen_SdJni_nativeFree(JNIEnv*, jobject, jlong handle) {
    sd_ctx_free(reinterpret_cast<sd_ctx_t*>(handle));
}

JNIEXPORT jstring JNICALL Java_ai_alal_imagegen_SdJni_nativeLastError(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> lock(g_error_mutex);
    return env->NewStringUTF(g_error.c_str());
}

}  // extern "C"
