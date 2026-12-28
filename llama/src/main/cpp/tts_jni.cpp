// Android JNI shim over tts_core and tts_phonemes. Text and audio codes are never logged.

#include <jni.h>
#include <string>
#include <vector>

#include "chat_core.h"
#include "jni_text.h"
#include "logging.h"
#include "tts_core.h"
#include "tts_phonemes.h"

extern "C"
JNIEXPORT void JNICALL
Java_ai_alal_llama_TtsJni_init(JNIEnv *env, jobject, jstring jNativeLibDir) {
    alal::backend_init(alal::from_jstring(env, jNativeLibDir).c_str());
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
    int rc = alal_tts::phonemes_init(alal::from_jstring(env, jEspeakData).c_str());
    if (rc != 0) rc += 10;
    else rc = alal_tts::load(alal::from_jstring(env, jModel).c_str(), (int) jThreads);
    LOGi("NeuTTS load: %d", rc);
    return rc;
}

extern "C"
JNIEXPORT jint JNICALL
Java_ai_alal_llama_TtsJni_loadPhonemes(JNIEnv *env, jobject, jstring jEspeakData) {
    return alal_tts::phonemes_init(alal::from_jstring(env, jEspeakData).c_str());
}

// UTF-8 text in, UTF-8 phonemes out.
extern "C"
JNIEXPORT jbyteArray JNICALL
Java_ai_alal_llama_TtsJni_phonemize(JNIEnv *env, jobject, jbyteArray jText) {
    return alal::to_jbytes(env, alal_tts::phonemize(alal::from_jbytes(env, jText)));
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
            alal_tts::build_prompt(alal::from_jbytes(env, jRefPhonemes), ref, alal::from_jbytes(env, jPhonemes)),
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
