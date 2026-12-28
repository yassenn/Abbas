#pragma once

// Conversions between the text of the JVM (UTF-16) and of the native code (UTF-8).
//
// JNI's own GetStringUTFChars and NewStringUTF use "modified UTF-8": an emoji arrives as two
// three-byte halves, which is not valid UTF-8, and valid UTF-8 with an emoji going the other way
// can abort the app. Nothing here depends on JNI, so it is tested on the host.

#include <cstdint>
#include <cstdio>
#include <string>

namespace alal {

inline void append_utf8(std::string & out, uint32_t cp) {
    if (cp < 0x80) {
        out.push_back((char) cp);
    } else if (cp < 0x800) {
        out.push_back((char) (0xC0 | (cp >> 6)));
        out.push_back((char) (0x80 | (cp & 0x3F)));
    } else if (cp < 0x10000) {
        out.push_back((char) (0xE0 | (cp >> 12)));
        out.push_back((char) (0x80 | ((cp >> 6) & 0x3F)));
        out.push_back((char) (0x80 | (cp & 0x3F)));
    } else {
        out.push_back((char) (0xF0 | (cp >> 18)));
        out.push_back((char) (0x80 | ((cp >> 12) & 0x3F)));
        out.push_back((char) (0x80 | ((cp >> 6) & 0x3F)));
        out.push_back((char) (0x80 | (cp & 0x3F)));
    }
}

// Half of a surrogate pair on its own becomes U+FFFD.
inline std::string utf16_to_utf8(const std::u16string & in) {
    std::string out;
    out.reserve(in.size() + in.size() / 2);
    for (size_t i = 0; i < in.size(); i++) {
        uint32_t cp = in[i];
        if (cp >= 0xD800 && cp < 0xDC00 && i + 1 < in.size() && in[i + 1] >= 0xDC00 && in[i + 1] < 0xE000) {
            cp = 0x10000 + ((cp - 0xD800) << 10) + (in[i + 1] - 0xDC00);
            i++;
        } else if (cp >= 0xD800 && cp < 0xE000) {
            cp = 0xFFFD;
        }
        append_utf8(out, cp);
    }
    return out;
}

// Never fails: text out of a model file is not checked by anyone, so each byte that does not
// belong to a valid character becomes U+FFFD.
inline std::u16string utf8_to_utf16(const std::string & in) {
    std::u16string out;
    out.reserve(in.size());
    size_t i = 0;
    while (i < in.size()) {
        const uint8_t b = (uint8_t) in[i];
        const size_t len = b < 0x80 ? 1 : (b >= 0xC2 && b < 0xE0) ? 2 : (b >= 0xE0 && b < 0xF0) ? 3 : (b >= 0xF0 && b < 0xF5) ? 4 : 0;
        uint32_t cp = len == 1 ? b : len == 2 ? (b & 0x1Fu) : len == 3 ? (b & 0x0Fu) : (b & 0x07u);
        bool ok = len > 0 && i + len <= in.size();
        for (size_t j = 1; ok && j < len; j++) {
            const uint8_t c = (uint8_t) in[i + j];
            ok = (c & 0xC0) == 0x80;
            cp = (cp << 6) | (c & 0x3Fu);
        }
        // Too long a form, half a surrogate pair, or past the last code point.
        if (ok && ((len == 3 && cp < 0x800) || (len == 4 && cp < 0x10000) || (cp >= 0xD800 && cp < 0xE000) || cp > 0x10FFFF)) ok = false;
        if (!ok) {
            out.push_back(0xFFFD);
            i++;
            continue;
        }
        if (cp >= 0x10000) {
            out.push_back((char16_t) (0xD800 + ((cp - 0x10000) >> 10)));
            out.push_back((char16_t) (0xDC00 + ((cp - 0x10000) & 0x3FF)));
        } else {
            out.push_back((char16_t) cp);
        }
        i += len;
    }
    return out;
}

// The inside of a JSON string literal.
inline std::string json_escape(const std::string & s) {
    std::string out;
    out.reserve(s.size() + 8);
    for (const char c : s) {
        if (c == '"' || c == '\\') {
            out.push_back('\\');
            out.push_back(c);
        } else if ((uint8_t) c < 0x20) {
            char buf[8];
            std::snprintf(buf, sizeof(buf), "\\u%04x", (unsigned) (uint8_t) c);
            out += buf;
        } else {
            out.push_back(c);
        }
    }
    return out;
}

}  // namespace alal
