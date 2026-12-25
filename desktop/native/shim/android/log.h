// Stand-in for the Android NDK's <android/log.h> on the desktop.
// It lets the Android JNI sources compile unchanged. Nothing is ever written: the desktop
// app does not log what the model engine says.
#pragma once

enum {
    ANDROID_LOG_VERBOSE = 2,
    ANDROID_LOG_DEBUG   = 3,
    ANDROID_LOG_INFO    = 4,
    ANDROID_LOG_WARN    = 5,
    ANDROID_LOG_ERROR   = 6,
};

static inline int __android_log_print(int, const char *, const char *, ...) { return 0; }
