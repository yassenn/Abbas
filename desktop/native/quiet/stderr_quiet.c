// See ai.alal.desktop.nativelib.Stderr. mute() sends file descriptor 2 to /dev/null and
// returns what it was; restore() puts it back.
#include <fcntl.h>
#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>

JNIEXPORT jint JNICALL Java_ai_alal_desktop_nativelib_Stderr_mute(JNIEnv* env, jobject self) {
    (void) env;
    (void) self;
    fflush(stderr);
    int saved = dup(2);
    if (saved < 0) return -1;
    int nowhere = open("/dev/null", O_WRONLY | O_CLOEXEC);
    if (nowhere < 0) {
        close(saved);
        return -1;
    }
    dup2(nowhere, 2);
    close(nowhere);
    return saved;
}

JNIEXPORT void JNICALL Java_ai_alal_desktop_nativelib_Stderr_restore(JNIEnv* env, jobject self, jint saved) {
    (void) env;
    (void) self;
    if (saved < 0) return;
    fflush(stderr);
    dup2(saved, 2);
    close(saved);
}

// Sets an environment variable for libraries loaded later in this process.
JNIEXPORT jboolean JNICALL Java_ai_alal_desktop_nativelib_Stderr_setEnv(JNIEnv* env, jobject self, jstring jname, jstring jvalue) {
    (void) self;
    const char* name = (*env)->GetStringUTFChars(env, jname, NULL);
    const char* value = (*env)->GetStringUTFChars(env, jvalue, NULL);
    int rc = setenv(name, value, 1);
    (*env)->ReleaseStringUTFChars(env, jname, name);
    (*env)->ReleaseStringUTFChars(env, jvalue, value);
    return rc == 0 ? JNI_TRUE : JNI_FALSE;
}
