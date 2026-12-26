// Android JNI shim over tts_core and tts_phonemes. Text and audio codes are never logged.

#include <jni.h>
#include <string>
#include <vector>

#include "chat_core.h"
#include "logging.h"
#include "tts_core.h"
#include "tts_phonemes.h"

static std::string utf8(JNIEnv *env, jbyteArray bytes) {
    if (bytes == nullptr) return "";
    const jsize n = env->GetArrayLength(bytes);
    std::string out((size_t) n, '\0');
    if (n > 0) env->GetByteArrayRegion(bytes, 0, n, reinterpret_cast<jbyte *>(&out[0]));
    return out;
}

static jbyteArray bytes_of(JNIEnv *env, const std::string &s) {
    jbyteArray out = env->NewByteArray((jsize) s.size());
    if (out != nullptr && !s.empty()) env->SetByteArrayRegion(out, 0, (jsize) s.size(), reinterpret_cast<const jbyte *>(s.data()));
    return out;
}

extern "C"
JNIEXPORT void JNICALL
Java_ai_alal_llama_TtsJni_init(JNIEnv *env, jobject, jstring jNativeLibDir) {
    const char *path = env->GetStringUTFChars(jNativeLibDir, nullptr);
    alal::backend_init(path);
    env->ReleaseStringUTFChars(jNativeLibDir, path);
}

// True when this build has the phoneme engine (espeak-ng) in it.
extern "C"
JNIEXPORT jboolean JNICALL
Java_ai_alal_llama_TtsJni_available(JNIEnv *, jobject) {
#ifdef ALAL_TTS_ESPEAK
    return JNI_TRUE;
#else
    return JNI_FALSE;
#endif
}

extern "C"
JNIEXPORT jint JNICALL
Java_ai_alal_llama_TtsJni_load(JNIEnv *env, jobject, jstring jModel, jstring jEspeakData, jint jThreads) {
    const char *model = env->GetStringUTFChars(jModel, nullptr);
    const char *data = env->GetStringUTFChars(jEspeakData, nullptr);
    int rc = alal_tts::phonemes_init(data);
    if (rc != 0) rc += 10;
    else rc = alal_tts::load(model, (int) jThreads);
    env->ReleaseStringUTFChars(jModel, model);
    env->ReleaseStringUTFChars(jEspeakData, data);
    LOGi("NeuTTS load: %d", rc);
    return rc;
}

extern "C"
JNIEXPORT jint JNICALL
Java_ai_alal_llama_TtsJni_loadPhonemes(JNIEnv *env, jobject, jstring jEspeakData) {
    const char *data = env->GetStringUTFChars(jEspeakData, nullptr);
    const int rc = alal_tts::phonemes_init(data);
    env->ReleaseStringUTFChars(jEspeakData, data);
    return rc;
}

// UTF-8 text in, UTF-8 phonemes out.
extern "C"
JNIEXPORT jbyteArray JNICALL
Java_ai_alal_llama_TtsJni_phonemize(JNIEnv *env, jobject, jbyteArray jText) {
    return bytes_of(env, alal_tts::phonemize(utf8(env, jText)));
}

// The codec tokens for one sentence in the given voice, or null when it failed or was stopped.
extern "C"
JNIEXPORT jintArray JNICALL
Java_ai_alal_llama_TtsJni_speak(JNIEnv *env, jobject, jbyteArray jRefPhonemes, jintArray jRefCodes,
                                jbyteArray jPhonemes, jint jMaxCodes, jint jSeed) {
    std::vector<int> ref;
    if (jRefCodes != nullptr) {
        const jsize n = env->GetArrayLength(jRefCodes);
        ref.resize((size_t) n);
        if (n > 0) env->GetIntArrayRegion(jRefCodes, 0, n, reinterpret_cast<jint *>(ref.data()));
    }
    std::vector<int> codes;
    const int rc = alal_tts::generate(
            alal_tts::build_prompt(utf8(env, jRefPhonemes), ref, utf8(env, jPhonemes)),
            (int) jMaxCodes, (unsigned) jSeed, codes);
    if (rc != 0) {
        LOGi("NeuTTS ended with code %d", rc);
        return nullptr;
    }
    jintArray out = env->NewIntArray((jsize) codes.size());
    if (out != nullptr && !codes.empty()) env->SetIntArrayRegion(out, 0, (jsize) codes.size(), reinterpret_cast<const jint *>(codes.data()));
    return out;
}

// prompt tokens, prompt ms, codes, generation ms of the last speak().
extern "C"
JNIEXPORT jintArray JNICALL
Java_ai_alal_llama_TtsJni_lastStats(JNIEnv *env, jobject) {
    const alal_tts::Stats s = alal_tts::last_stats();
    const jint v[4] = {s.prompt_tokens, (jint) s.prompt_ms, s.codes, (jint) s.gen_ms};
    jintArray out = env->NewIntArray(4);
    if (out != nullptr) env->SetIntArrayRegion(out, 0, 4, v);
    return out;
}

extern "C"
JNIEXPORT void JNICALL
Java_ai_alal_llama_TtsJni_stop(JNIEnv *, jobject) {
    alal_tts::stop();
}

extern "C"
JNIEXPORT void JNICALL
Java_ai_alal_llama_TtsJni_unload(JNIEnv *, jobject) {
    alal_tts::unload();
}
