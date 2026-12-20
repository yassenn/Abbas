// Android JNI shim over asr_core. Audio and transcripts are never logged.

#include <jni.h>
#include <string>

#include "asr_core.h"
#include "chat_core.h"
#include "logging.h"

extern "C"
JNIEXPORT void JNICALL
Java_ai_alal_llama_AsrJni_init(JNIEnv *env, jobject, jstring jNativeLibDir) {
    const char *path = env->GetStringUTFChars(jNativeLibDir, nullptr);
    alal::backend_init(path);
    env->ReleaseStringUTFChars(jNativeLibDir, path);
}

extern "C"
JNIEXPORT jint JNICALL
Java_ai_alal_llama_AsrJni_load(JNIEnv *env, jobject, jstring jModel, jstring jMmproj, jint jThreads) {
    const char *model = env->GetStringUTFChars(jModel, nullptr);
    const char *mmproj = env->GetStringUTFChars(jMmproj, nullptr);
    const int rc = alal_asr::load(model, mmproj, (int) jThreads);
    env->ReleaseStringUTFChars(jModel, model);
    env->ReleaseStringUTFChars(jMmproj, mmproj);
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
    const jsize len = env->GetArrayLength(jPcm);
    const jsize n = jCount < len ? jCount : len;
    if (n <= 0) return nullptr;
    jfloat *pcm = env->GetFloatArrayElements(jPcm, nullptr);
    std::string out;
    const int rc = alal_asr::transcribe(pcm, (size_t) n, (int) jMaxTokens, out);
    env->ReleaseFloatArrayElements(jPcm, pcm, JNI_ABORT);
    if (rc != 0) {
        LOGi("Speech recognition ended with code %d", rc);
        return nullptr;
    }
    jbyteArray bytes = env->NewByteArray((jsize) out.size());
    if (bytes != nullptr && !out.empty()) {
        env->SetByteArrayRegion(bytes, 0, (jsize) out.size(), reinterpret_cast<const jbyte *>(out.data()));
    }
    return bytes;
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
