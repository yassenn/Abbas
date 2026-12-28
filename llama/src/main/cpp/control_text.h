#pragma once

#include <algorithm>
#include <cstddef>
#include <string>
#include <utility>
#include <vector>

namespace alal {

// Finds the text of control tokens (for example "<|im_end|>") inside ordinary text and breaks it
// up with an invisible character, so the tokenizer reads it as plain text. No llama.cpp types,
// so it is tested on its own: llama/src/test/cpp/control_text_test.cpp.
class ControlText {
public:
    ControlText() = default;

    explicit ControlText(std::vector<std::string> tokens) {
        for (std::string & t : tokens) {
            // One or two characters are ordinary text, whatever the vocabulary calls them.
            if (t.size() >= 3 && !is_own_tag(t)) by_first_[(unsigned char) t[0]].push_back(std::move(t));
        }
    }

    void disarm(std::string & text) const {
        std::string out;
        size_t      copied = 0;
        for (size_t i = 0; i < text.size(); i++) {
            if (!starts_at(text, i)) continue;
            size_t next = i + 1; // after the whole first character
            while (next < text.size() && ((unsigned char) text[next] & 0xC0) == 0x80) next++;
            out.append(text, copied, next - copied);
            out += "\xE2\x80\x8B"; // U+200B, zero width space
            copied = next;
        }
        if (copied == 0) return;
        out.append(text, copied, std::string::npos);
        text = std::move(out);
    }

private:
    // The app writes these itself, in its instructions for tools and in earlier turns; the model
    // has to read them as they are. Some vocabularies have them as control tokens. They cannot end
    // a turn, and tool output with one in it is made harmless before it gets here (ToolText.kt).
    static bool is_own_tag(const std::string & t) {
        return t == "<tool_call>" || t == "</tool_call>" || t == "<tool_result>" || t == "</tool_result>";
    }

    bool starts_at(const std::string & text, size_t i) const {
        const std::vector<std::string> & tokens = by_first_[(unsigned char) text[i]];
        return std::any_of(tokens.begin(), tokens.end(),
                           [&](const std::string & t) { return text.compare(i, t.size(), t) == 0; });
    }

    std::vector<std::string> by_first_[256];
};

} // namespace alal
