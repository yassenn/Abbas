// Android JNI shim over asr_core. Audio and transcripts are never logged.

#include <jni.h>
#include <string>

#include "asr_core.h"
#include "chat_core.h"
#include "jni_text.h"
#include "logging.h"

extern "C"
JNIEXPORT void JNICALL
Java_ai_alal_llama_AsrJni_init(JNIEnv *env, jobject, jstring jNativeLibDir) {
    alal::backend_init(alal::from_jstring(env, jNativeLibDir).c_str());
}

extern "C"
JNIEXPORT jint JNICALL
Java_ai_alal_llama_AsrJni_load(JNIEnv *env, jobject, jstring jModel, jstring jMmproj, jint jThreads) {
    const int rc = alal_asr::load(alal::from_jstring(env, jModel).c_str(), alal::from_jstring(env, jMmproj).c_str(), (int) jThreads);
    LOGi("Speech recognition load: %d", rc);
    return rc;
}

extern "C"
JNIEXPORT jint JNICALL
Java_ai_alal_llama_AsrJni_sampleRate(JNIEnv *, jobject) {
    return alal_asr::sample_rate();
}

// Returns the model's answer as UTF-8 bytes, or null when transcription failed or was stopped.
extern "C"
JNIEXPORT jbyteArray JNICALL
Java_ai_alal_llama_AsrJni_transcribe(JNIEnv *env, jobject, jfloatArray jPcm, jint jCount, jint jMaxTokens) {
    if (jPcm == nullptr) return nullptr;
    const jsize len = env->GetArrayLength(jPcm);
    const jsize n = jCount < len ? jCount : len;
    if (n <= 0) return nullptr;
    jfloat *pcm = env->GetFloatArrayElements(jPcm, nullptr);
    if (pcm == nullptr) return nullptr;
    std::string out;
    const int rc = alal_asr::transcribe(pcm, (size_t) n, (int) jMaxTokens, out);
    env->ReleaseFloatArrayElements(jPcm, pcm, JNI_ABORT);
    if (rc != 0) {
        LOGi("Speech recognition ended with code %d", rc);
        return nullptr;
    }
    return alal::to_jbytes(env, out);
}

extern "C"
JNIEXPORT void JNICALL
Java_ai_alal_llama_AsrJni_stop(JNIEnv *, jobject) {
    alal_asr::stop();
}

extern "C"
JNIEXPORT void JNICALL
Java_ai_alal_llama_AsrJni_unload(JNIEnv *, jobject) {
    alal_asr::unload();
}
