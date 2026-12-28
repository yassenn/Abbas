#pragma once

// Strings and byte arrays across JNI. See text_codec.h for why the UTF functions of JNI are not used.

#include <jni.h>

#include <string>

#include "text_codec.h"

namespace alal {

// A null string gives empty text.
inline std::string from_jstring(JNIEnv * env, jstring s) {
    if (s == nullptr) return "";
    const jsize n = env->GetStringLength(s);
    std::u16string units((size_t) n, u'\0');
    if (n > 0) env->GetStringRegion(s, 0, n, reinterpret_cast<jchar *>(&units[0]));
    return utf16_to_utf8(units);
}

inline jstring to_jstring(JNIEnv * env, const std::string & s) {
    const std::u16string units = utf8_to_utf16(s);
    return env->NewString(reinterpret_cast<const jchar *>(units.data()), (jsize) units.size());
}

inline std::string from_jbytes(JNIEnv * env, jbyteArray bytes) {
    if (bytes == nullptr) return "";
    const jsize n = env->GetArrayLength(bytes);
    std::string out((size_t) n, '\0');
    if (n > 0) env->GetByteArrayRegion(bytes, 0, n, reinterpret_cast<jbyte *>(&out[0]));
    return out;
}

// Null (with an OutOfMemoryError pending) when the array could not be made.
inline jbyteArray to_jbytes(JNIEnv * env, const std::string & s) {
    jbyteArray out = env->NewByteArray((jsize) s.size());
    if (out != nullptr && !s.empty()) env->SetByteArrayRegion(out, 0, (jsize) s.size(), reinterpret_cast<const jbyte *>(s.data()));
    return out;
}

}  // namespace alal
