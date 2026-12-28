// Android JNI shim over chat_core. All logic lives in chat_core.cpp so the host latency
// benchmark exercises the same code.

#include <android/log.h>
#include <jni.h>
#include <string>
#include <vector>

#include "chat_core.h"
#include "common.h"
#include "json.h"
#include "llama.h"
#include "logging.h"

static void aichat_android_log_callback(ggml_log_level level, const char *text, void *) {
    int android_log_level;
    switch (level) {
        case GGML_LOG_LEVEL_DEBUG: android_log_level = ANDROID_LOG_DEBUG; break;
        case GGML_LOG_LEVEL_INFO:  android_log_level = ANDROID_LOG_INFO;  break;
        case GGML_LOG_LEVEL_WARN:  android_log_level = ANDROID_LOG_WARN;  break;
        case GGML_LOG_LEVEL_ERROR: android_log_level = ANDROID_LOG_ERROR; break;
        default:                   android_log_level = ANDROID_LOG_VERBOSE;
    }
    __android_log_print(android_log_level, "llama", "%s", text);
}

static std::string json_escape(const std::string &s) {
    std::string out;
    out.reserve(s.size() + 8);
    for (char c : s) {
        if (c == '"' || c == '\\') out.push_back('\\');
        out.push_back(c);
    }
    return out;
}

extern "C"
JNIEXPORT void JNICALL
Java_ai_alal_llama_LlamaJni_init(JNIEnv *env, jobject, jstring jNativeLibDir) {
    llama_log_set(aichat_android_log_callback, nullptr);

    const char *path = env->GetStringUTFChars(jNativeLibDir, nullptr);
    LOGi("Loading CPU backends from %s", path);
    alal::backend_init(path);
    env->ReleaseStringUTFChars(jNativeLibDir, path);
    LOGi("Backends initialized");
}

extern "C"
JNIEXPORT jint JNICALL
Java_ai_alal_llama_LlamaJni_loadModel(JNIEnv *env, jobject, jstring jModelPath, jboolean jUseGpu) {
    const char *model_path = env->GetStringUTFChars(jModelPath, nullptr);
    LOGi("Loading model from: %s", model_path);
    const int rc = alal::load_model(model_path, jUseGpu == JNI_TRUE);
    env->ReleaseStringUTFChars(jModelPath, model_path);
    return rc;
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_ai_alal_llama_LlamaJni_gpuAvailable(JNIEnv *, jobject) {
    return alal::gpu_available() ? JNI_TRUE : JNI_FALSE;
}

extern "C"
JNIEXPORT jstring JNICALL
Java_ai_alal_llama_LlamaJni_gpuInUse(JNIEnv *env, jobject) {
    return env->NewStringUTF(alal::gpu_in_use().c_str());
}

extern "C"
JNIEXPORT jint JNICALL
Java_ai_alal_llama_LlamaJni_createContext(
    JNIEnv *, jobject, jint jNCtx, jint jNThreads, jint jNThreadsBatch, jint jNBatch) {
    return alal::create_context(jNCtx, jNThreads, jNThreadsBatch, jNBatch);
}

extern "C"
JNIEXPORT void JNICALL
Java_ai_alal_llama_LlamaJni_setSamplerParams(
    JNIEnv *, jobject, jfloat jTemp, jfloat jTopP, jint jSeed,
    jfloat jFrequencyPenalty, jfloat jPresencePenalty) {
    alal::set_sampler((float) jTemp, (float) jTopP, (int) jSeed, (float) jFrequencyPenalty, (float) jPresencePenalty);
}

extern "C"
JNIEXPORT void JNICALL
Java_ai_alal_llama_LlamaJni_resetChat(JNIEnv *, jobject) {
    alal::reset_chat();
    LOGi("Chat history reset");
}

extern "C"
JNIEXPORT jint JNICALL
Java_ai_alal_llama_LlamaJni_submitMessages(
    JNIEnv *env, jobject,
    jstring jMessagesJson,
    jint jMaxTokens,
    jboolean jEnableThinking) {

    // Parse messages JSON: {"messages":[{"role":..,"content":..},...]} OR a bare array.
    const char *json_str = env->GetStringUTFChars(jMessagesJson, nullptr);
    std::string json(json_str);
    env->ReleaseStringUTFChars(jMessagesJson, json_str);

    // Parsed with the vendored JSON parser: message text routinely contains braces and
    // brackets (markdown links, citations, code), which a hand-rolled scanner mis-reads.
    std::vector<std::pair<std::string, std::string>> msgs;
    try {
        common_json root = common_json::parse(json);
        const common_json * arr = nullptr;
        if (root.is_object() && root.contains("messages")) {
            arr = &root.at("messages");
        } else if (root.is_array()) {
            arr = &root;
        }
        if (arr == nullptr || !arr->is_array()) {
            LOGe("No messages array found");
            return 2;
        }
        for (size_t i = 0; i < arr->size(); i++) {
            const common_json & m = arr->at(i);
            msgs.emplace_back(m.value("role", ""), m.value("content", ""));
        }
    } catch (const std::exception & e) {
        LOGe("Failed to parse messages JSON: %s", e.what());
        return 2;
    }

    return alal::submit(std::move(msgs), (int) jMaxTokens, jEnableThinking == JNI_TRUE);
}

extern "C"
JNIEXPORT jbyteArray JNICALL
Java_ai_alal_llama_LlamaJni_nextToken(JNIEnv *env, jobject) {
    std::string piece;
    if (!alal::next_token(piece)) return nullptr;

    // Return the raw UTF-8 bytes. A token piece can end mid-character (the
    // tokenizer splits multi-byte characters across tokens), so decoding each
    // piece on the Kotlin side produced mojibake. Kotlin reassembles the byte
    // stream and emits only complete characters. An empty (zero-length) array
    // means "token produced no output"; nullptr means generation is finished.
    jbyteArray out = env->NewByteArray((jsize) piece.size());
    if (out != nullptr && !piece.empty()) {
        env->SetByteArrayRegion(out, 0, (jsize) piece.size(),
                                reinterpret_cast<const jbyte *>(piece.data()));
    }
    return out;
}

extern "C"
JNIEXPORT void JNICALL
Java_ai_alal_llama_LlamaJni_stopGeneration(JNIEnv *, jobject) {
    alal::stop();
    LOGi("Generation stop requested");
}

extern "C"
JNIEXPORT void JNICALL
Java_ai_alal_llama_LlamaJni_resetStop(JNIEnv *, jobject) {
    alal::reset_stop();
}

extern "C"
JNIEXPORT jstring JNICALL
Java_ai_alal_llama_LlamaJni_getThinkingTags(JNIEnv *env, jobject) {
    // {"thinking":bool,"start":"...","ends":["..."]} — used by Kotlin to route the
    // reasoning trace to the thinking block.
    const alal::ThinkingInfo info = alal::thinking_info();
    std::string json = "{\"thinking\":";
    json += info.supported ? "true" : "false";
    json += ",\"start\":\"" + json_escape(info.start) + "\",\"ends\":[";
    for (size_t i = 0; i < info.ends.size(); i++) {
        if (i > 0) json += ",";
        json += "\"" + json_escape(info.ends[i]) + "\"";
    }
    json += "]}";
    return env->NewStringUTF(json.c_str());
}

extern "C"
JNIEXPORT jintArray JNICALL
Java_ai_alal_llama_LlamaJni_lastSubmitStats(JNIEnv *env, jobject) {
    // [n_prompt, n_reused, n_decoded, dropped_turns, render_ms, prefill_ms] — counts and
    // timings only, never prompt content.
    const alal::SubmitStats & s = alal::last_stats();
    const jint values[6] = {
        s.n_prompt, s.n_reused, s.n_decoded, s.dropped_turns, (jint) s.render_ms, (jint) s.prefill_ms
    };
    jintArray out = env->NewIntArray(6);
    if (out != nullptr) env->SetIntArrayRegion(out, 0, 6, values);
    return out;
}

extern "C"
JNIEXPORT void JNICALL
Java_ai_alal_llama_LlamaJni_unload(JNIEnv *, jobject) {
    alal::unload();
    LOGi("Model unloaded");
}

extern "C"
JNIEXPORT void JNICALL
Java_ai_alal_llama_LlamaJni_shutdown(JNIEnv *, jobject) {
    alal::backend_free();
    LOGi("Shutdown complete");
}

extern "C"
JNIEXPORT jstring JNICALL
Java_ai_alal_llama_LlamaJni_systemInfo(JNIEnv *env, jobject) {
    return env->NewStringUTF(llama_print_system_info());
}
