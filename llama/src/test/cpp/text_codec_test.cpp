// g++ -std=c++17 -I llama/src/main/cpp llama/src/test/cpp/text_codec_test.cpp -o /tmp/text_codec_test && /tmp/text_codec_test

#include "text_codec.h"

#include <cstdio>

static int failures = 0;

static void check(const char * name, bool ok) {
    std::printf("%s %s\n", ok ? "PASS" : "FAIL", name);
    if (!ok) failures++;
}

int main() {
    using namespace alal;
    const std::string mixed = "a \xC3\xA9 \xD8\xB3 \xE2\x82\xAC \xF0\x9F\x98\x80";
    const std::u16string wide = u"a \u00E9 \u0633 \u20AC \U0001F600";
    check("to UTF-8", utf16_to_utf8(wide) == mixed);
    check("to UTF-16", utf8_to_utf16(mixed) == wide);
    check("empty", utf16_to_utf8(u"").empty() && utf8_to_utf16("").empty());
    check("a zero character survives", utf16_to_utf8(std::u16string(1, u'\0')) == std::string(1, '\0'));

    check("half a pair, first", utf16_to_utf8(std::u16string{0xD83D, u'x'}) == "\xEF\xBF\xBDx");
    check("half a pair, second", utf16_to_utf8(std::u16string{0xDE00}) == "\xEF\xBF\xBD");
    check("half a pair at the end", utf16_to_utf8(std::u16string{u'x', 0xD83D}) == "x\xEF\xBF\xBD");

    check("a stray byte", utf8_to_utf16("a\xFF" "b") == u"a\uFFFDb");
    check("a cut character", utf8_to_utf16("a\xE2\x82") == u"a\uFFFD\uFFFD");
    check("a cut character keeps what follows", utf8_to_utf16("\xE2\x82z") == u"\uFFFD\uFFFDz");
    check("too long a form", utf8_to_utf16("\xC0\xAF\xE0\x80\xAF") == u"\uFFFD\uFFFD\uFFFD\uFFFD\uFFFD");
    check("half a pair as bytes", utf8_to_utf16("\xED\xA0\xBD") == u"\uFFFD\uFFFD\uFFFD");
    check("past the last code point", utf8_to_utf16("\xF4\x90\x80\x80") == u"\uFFFD\uFFFD\uFFFD\uFFFD");
    check("the last code point", utf8_to_utf16("\xF4\x8F\xBF\xBF") == std::u16string{0xDBFF, 0xDFFF});

    check("json", json_escape("a\"b\\c\n\t\x01") == "a\\\"b\\\\c\\u000a\\u0009\\u0001");
    check("json leaves text alone", json_escape(mixed) == mixed);
    return failures == 0 ? 0 : 1;
}
