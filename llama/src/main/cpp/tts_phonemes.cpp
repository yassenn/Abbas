#include "tts_phonemes.h"

#include <mutex>
#include <vector>

#ifdef ALAL_TTS_ESPEAK
#include <espeak-ng/speak_lib.h>
#endif

namespace alal_tts {

// ── UTF-8 helpers ──────────────────────────────────────────────────────────

static std::u32string decode(const std::string & s) {
    std::u32string out;
    size_t i = 0;
    while (i < s.size()) {
        const unsigned char c = (unsigned char) s[i];
        char32_t cp = 0xFFFD;
        size_t n = 1;
        if (c < 0x80) { cp = c; }
        else if ((c >> 5) == 0x6 && i + 1 < s.size()) { cp = ((c & 0x1F) << 6) | (s[i + 1] & 0x3F); n = 2; }
        else if ((c >> 4) == 0xE && i + 2 < s.size()) { cp = ((c & 0x0F) << 12) | ((s[i + 1] & 0x3F) << 6) | (s[i + 2] & 0x3F); n = 3; }
        else if ((c >> 3) == 0x1E && i + 3 < s.size()) { cp = ((c & 0x07) << 18) | ((s[i + 1] & 0x3F) << 12) | ((s[i + 2] & 0x3F) << 6) | (s[i + 3] & 0x3F); n = 4; }
        out.push_back(cp);
        i += n;
    }
    return out;
}

static void append(std::string & out, char32_t cp) {
    if (cp < 0x80) out.push_back((char) cp);
    else if (cp < 0x800) { out.push_back((char) (0xC0 | (cp >> 6))); out.push_back((char) (0x80 | (cp & 0x3F))); }
    else if (cp < 0x10000) {
        out.push_back((char) (0xE0 | (cp >> 12))); out.push_back((char) (0x80 | ((cp >> 6) & 0x3F))); out.push_back((char) (0x80 | (cp & 0x3F)));
    } else {
        out.push_back((char) (0xF0 | (cp >> 18))); out.push_back((char) (0x80 | ((cp >> 12) & 0x3F)));
        out.push_back((char) (0x80 | ((cp >> 6) & 0x3F))); out.push_back((char) (0x80 | (cp & 0x3F)));
    }
}

static std::string encode(const std::u32string & s) {
    std::string out;
    for (char32_t c : s) append(out, c);
    return out;
}

// What Python's \s matches, as far as text can carry it here.
static bool is_space(char32_t c) {
    return c == ' ' || (c >= 0x09 && c <= 0x0D) || (c >= 0x1C && c <= 0x1F) || c == 0x85 || c == 0xA0 || c == 0x1680 ||
           (c >= 0x2000 && c <= 0x200A) || c == 0x2028 || c == 0x2029 || c == 0x202F || c == 0x205F || c == 0x3000;
}

// The phonemizer package's default punctuation marks.
static bool is_mark(char32_t c) {
    static const std::u32string marks = U";:,.!?\u00A1\u00BF\u2014\u2026\"\u00AB\u00BB\u201C\u201D(){}[]";
    return marks.find(c) != std::u32string::npos;
}

static std::string squeeze(const std::string & s) {
    // " ".join(s.split())
    const std::u32string in = decode(s);
    std::u32string out;
    bool pending = false;
    for (char32_t c : in) {
        if (is_space(c)) { pending = !out.empty(); continue; }
        if (pending) { out.push_back(' '); pending = false; }
        out.push_back(c);
    }
    return encode(out);
}

// ── Darija text preparation ────────────────────────────────────────────────

std::string prepare_text(const std::string & utf8) {
    std::u32string out;
    for (char32_t c : decode(utf8)) {
        if ((c >= 0x064B && c <= 0x0652) || c == 0x0670) continue; // short-vowel marks
        if (c == 0x061F) c = '?';       // ؟
        else if (c == 0x060C) c = ',';  // ،
        else if (c == 0x061B) c = ';';  // ؛
        out.push_back(c);
    }
    return encode(out);
}

// ── What the phonemizer package does to one espeak result ──────────────────

static void replace_all(std::string & s, const std::string & from, const std::string & to) {
    size_t at = 0;
    while ((at = s.find(from, at)) != std::string::npos) { s.replace(at, from.size(), to); at += to.size(); }
}

static std::string trim(const std::string & s) {
    const std::u32string in = decode(s);
    size_t a = 0, b = in.size();
    while (a < b && is_space(in[a])) a++;
    while (b > a && is_space(in[b - 1])) b--;
    return encode(in.substr(a, b - a));
}

std::string clean_espeak_line(const std::string & raw) {
    std::string line = trim(raw);
    replace_all(line, "\n", " ");
    replace_all(line, "  ", " ");
    // Runs of "_" become one, and a "_" before a space goes.
    std::string merged;
    for (char c : line) {
        if (c == '_' && !merged.empty() && merged.back() == '_') continue;
        merged.push_back(c);
    }
    line.swap(merged);
    replace_all(line, "_ ", " ");
    // Language-switch flags such as "(en)": shortest "(...)" spans are removed.
    std::string out;
    size_t i = 0;
    while (i < line.size()) {
        if (line[i] == '(') {
            const size_t close = line.find(')', i + 2);
            if (close != std::string::npos) { i = close + 1; continue; }
        }
        out.push_back(line[i++]);
    }
    if (out.empty()) return out;
    // Words are split on single spaces, trimmed, and lose the phoneme separator.
    std::string result;
    size_t start = 0;
    bool first = true;
    while (true) {
        const size_t end = out.find(' ', start);
        std::string word = trim(out.substr(start, end == std::string::npos ? std::string::npos : end - start));
        replace_all(word, "_", "");
        if (!first) result.push_back(' ');
        result += word;
        first = false;
        if (end == std::string::npos) break;
        start = end + 1;
    }
    return result;
}

// ── espeak ─────────────────────────────────────────────────────────────────

static std::mutex g_lock;
static bool       g_ready = false;

bool phonemes_ready() { return g_ready; }

#ifdef ALAL_TTS_ESPEAK
int phonemes_init(const char * data_dir) {
    std::lock_guard<std::mutex> guard(g_lock);
    if (g_ready) return 0;
    // 0x02 = AUDIO_OUTPUT_SYNCHRONOUS: nothing is played, only text is processed.
    if (espeak_Initialize(AUDIO_OUTPUT_SYNCHRONOUS, 0, data_dir, espeakINITIALIZE_DONT_EXIT) <= 0) return 1;
    if (espeak_SetVoiceByName("ar") != EE_OK) return 2;
    g_ready = true;
    return 0;
}

static std::string espeak_chunk(const std::string & text) {
    const int mode = ('_' << 8) | 0x02; // IPA, "_" between phonemes
    const void * ptr = text.c_str();
    std::string joined;
    bool first = true;
    while (ptr != nullptr) {
        const char * part = espeak_TextToPhonemes(&ptr, espeakCHARS_UTF8, mode);
        if (part != nullptr && part[0] != '\0') {
            if (!first) joined.push_back(' ');
            joined += part;
            first = false;
        }
    }
    return clean_espeak_line(joined);
}
#else
int phonemes_init(const char *) { return 3; }
static std::string espeak_chunk(const std::string &) { return ""; }
#endif

std::string phonemize(const std::string & utf8) {
    std::lock_guard<std::mutex> guard(g_lock);
    if (!g_ready) return "";
    const std::u32string text = decode(prepare_text(utf8));
    // Cut at runs of punctuation (with the spaces around them); each piece between is spoken
    // to espeak on its own and the punctuation is put back between the results.
    std::string out;
    size_t i = 0, chunk_start = 0;
    auto flush_chunk = [&](size_t end) {
        if (end > chunk_start) out += espeak_chunk(encode(text.substr(chunk_start, end - chunk_start)));
    };
    while (i < text.size()) {
        // A mark run: optional spaces, one or more marks, optional spaces, repeated.
        size_t j = i;
        size_t run_end = i;
        while (true) {
            size_t k = j;
            while (k < text.size() && is_space(text[k])) k++;
            size_t m = k;
            while (m < text.size() && is_mark(text[m])) m++;
            if (m == k) break;
            while (m < text.size() && is_space(text[m])) m++;
            j = m;
            run_end = m;
        }
        if (run_end > i) {
            flush_chunk(i);
            for (size_t p = i; p < run_end; p++) { if (is_space(text[p])) out.push_back(' '); else append(out, text[p]); }
            i = run_end;
            chunk_start = i;
        } else {
            i++;
        }
    }
    flush_chunk(text.size());
    return squeeze(out);
}

} // namespace alal_tts
