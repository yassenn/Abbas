// Desktop only: lets the app start the graphics backend when the person switches it on,
// and choose how much of a model goes to the graphics card. The Android sources stay as
// they are: chat_core.cpp is compiled with llama_model_default_params renamed to the
// function below (see CMakeLists.txt), which is the only place the layer count goes in.
#include <jni.h>
#include <atomic>
#include <string>
#include "llama.h"
#include "ggml-backend.h"
#include "gguf.h"

static std::atomic<int> g_gpu_layers{-1};

// One card only: a separate graphics card with the most memory, or failing that the
// processor's built-in graphics. A laptop lists both, and a model spread over the two is
// slower than either and runs the small one out of memory.
static ggml_backend_dev_t first_gpu_device() {
    ggml_backend_dev_t best = nullptr;
    bool best_separate = false;
    size_t best_total = 0;
    for (size_t i = 0; i < ggml_backend_dev_count(); i++) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        enum ggml_backend_dev_type type = ggml_backend_dev_type(dev);
        if (type != GGML_BACKEND_DEVICE_TYPE_GPU && type != GGML_BACKEND_DEVICE_TYPE_IGPU) continue;
        bool separate = type == GGML_BACKEND_DEVICE_TYPE_GPU;
        size_t free_bytes = 0, total_bytes = 0;
        ggml_backend_dev_memory(dev, &free_bytes, &total_bytes);
        if (!best || (separate && !best_separate) || (separate == best_separate && total_bytes > best_total)) {
            best = dev;
            best_separate = separate;
            best_total = total_bytes;
        }
    }
    return best;
}

extern "C" struct llama_model_params alal_desktop_model_params(void) {
    static ggml_backend_dev_t chosen[2] = {nullptr, nullptr};
    struct llama_model_params params = llama_model_default_params();
    int layers = g_gpu_layers.load();
    if (layers >= 0) {
        params.n_gpu_layers = layers;
        chosen[0] = first_gpu_device();
        if (chosen[0]) params.devices = chosen;
    }
    return params;
}

extern "C" {

JNIEXPORT jboolean JNICALL
Java_ai_alal_desktop_nativelib_GpuJni_loadBackend(JNIEnv *env, jobject, jstring jpath) {
    const char *path = env->GetStringUTFChars(jpath, nullptr);
    bool ok = false;
    try {
        ok = ggml_backend_load(path) != nullptr;
    } catch (...) {
        ok = false;
    }
    env->ReleaseStringUTFChars(jpath, path);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_ai_alal_desktop_nativelib_GpuJni_setLayers(JNIEnv *, jobject, jint layers) {
    g_gpu_layers.store(layers);
}

// What the chosen card calls itself, or "" without one.
JNIEXPORT jstring JNICALL
Java_ai_alal_desktop_nativelib_GpuJni_deviceName(JNIEnv *env, jobject) {
    ggml_backend_dev_t dev = first_gpu_device();
    return env->NewStringUTF(dev ? ggml_backend_dev_description(dev) : "");
}

// The chosen card's number in the driver's list (the digits its engine name ends in), or -1.
JNIEXPORT jint JNICALL
Java_ai_alal_desktop_nativelib_GpuJni_deviceIndex(JNIEnv *, jobject) {
    ggml_backend_dev_t dev = first_gpu_device();
    if (!dev) return -1;
    std::string name = ggml_backend_dev_name(dev);
    size_t end = name.size();
    size_t start = end;
    while (start > 0 && name[start - 1] >= '0' && name[start - 1] <= '9') start--;
    if (start == end) return -1;
    return (jint) std::stoi(name.substr(start));
}

// {free bytes, total bytes} of the graphics card the engine would use, or {0, 0}.
JNIEXPORT jlongArray JNICALL
Java_ai_alal_desktop_nativelib_GpuJni_memory(JNIEnv *env, jobject) {
    size_t free_bytes = 0, total_bytes = 0;
    ggml_backend_dev_t dev = first_gpu_device();
    if (dev) ggml_backend_dev_memory(dev, &free_bytes, &total_bytes);
    jlong values[2] = {(jlong) free_bytes, (jlong) total_bytes};
    jlongArray out = env->NewLongArray(2);
    env->SetLongArrayRegion(out, 0, 2, values);
    return out;
}

// Number of transformer blocks the model file says it has, or 0 when it cannot be read.
JNIEXPORT jint JNICALL
Java_ai_alal_desktop_nativelib_GpuJni_blockCount(JNIEnv *env, jobject, jstring jpath) {
    const char *path = env->GetStringUTFChars(jpath, nullptr);
    struct gguf_init_params params = {true, nullptr};
    struct gguf_context *ctx = gguf_init_from_file(path, params);
    env->ReleaseStringUTFChars(jpath, path);
    if (!ctx) return 0;
    jint blocks = 0;
    int64_t arch = gguf_find_key(ctx, "general.architecture");
    if (arch >= 0 && gguf_get_kv_type(ctx, arch) == GGUF_TYPE_STRING) {
        std::string key = std::string(gguf_get_val_str(ctx, arch)) + ".block_count";
        int64_t id = gguf_find_key(ctx, key.c_str());
        if (id >= 0 && gguf_get_kv_type(ctx, id) == GGUF_TYPE_UINT32) blocks = (jint) gguf_get_val_u32(ctx, id);
    }
    gguf_free(ctx);
    return blocks;
}

}
