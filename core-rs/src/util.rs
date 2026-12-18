//! Helpers that reproduce the exact semantics of the Kotlin/JVM string functions the
//! original implementation relied on (UTF-16 lengths, Kotlin `trim`, `lines`, Java `\s`).

use regex::{Regex, RegexBuilder};

/// Kotlin `Char.isWhitespace()` on the JVM.
pub fn kt_ws(c: char) -> bool {
    (c.is_whitespace() && c != '\u{85}') || ('\u{1c}'..='\u{1f}').contains(&c)
}

/// Kotlin `String.trim()`.
pub fn kt_trim(s: &str) -> &str {
    s.trim_matches(kt_ws)
}

pub fn kt_trim_end(s: &str) -> &str {
    s.trim_end_matches(kt_ws)
}

pub fn kt_trim_start(s: &str) -> &str {
    s.trim_start_matches(kt_ws)
}

/// Kotlin `String.isBlank()`.
pub fn kt_blank(s: &str) -> bool {
    s.chars().all(kt_ws)
}

/// Java regex `\s` (without UNICODE_CHARACTER_CLASS): `[ \t\n\x0B\f\r]`.
pub fn java_ws(c: char) -> bool {
    matches!(c, ' ' | '\t' | '\n' | '\x0B' | '\x0C' | '\r')
}

/// The same class, for use inside a regex character class.
pub const JWS: &str = r" \t\n\x0B\f\r";

/// `s.replace(Regex("\\s+"), " ")`.
pub fn collapse_ws(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut in_ws = false;
    for c in s.chars() {
        if java_ws(c) {
            if !in_ws {
                out.push(' ');
                in_ws = true;
            }
        } else {
            out.push(c);
            in_ws = false;
        }
    }
    out
}

/// `String.length` (UTF-16 code units).
pub fn u16len(s: &str) -> usize {
    if s.is_ascii() {
        s.len()
    } else {
        s.chars().map(char::len_utf16).sum()
    }
}

/// `String.take(n)` in UTF-16 units. A surrogate pair is never split: where Kotlin would
/// keep a lone high surrogate, the whole character is dropped.
pub fn take_u16(s: &str, n: usize) -> &str {
    if s.len() <= n {
        return s; // every char is at least one byte per UTF-16 unit
    }
    let mut units = 0;
    for (i, c) in s.char_indices() {
        units += c.len_utf16();
        if units > n {
            return &s[..i];
        }
    }
    s
}

/// Kotlin `String.lines()`: splits on `\r\n`, `\n` and `\r`.
pub fn kt_lines(s: &str) -> Vec<&str> {
    let b = s.as_bytes();
    let mut out = Vec::new();
    let mut start = 0;
    let mut i = 0;
    while i < b.len() {
        match b[i] {
            b'\n' => {
                out.push(&s[start..i]);
                i += 1;
                start = i;
            }
            b'\r' => {
                out.push(&s[start..i]);
                i += if b.get(i + 1) == Some(&b'\n') { 2 } else { 1 };
                start = i;
            }
            _ => i += 1,
        }
    }
    out.push(&s[start..]);
    out
}

/// Compiles a regex with a small lazy-DFA cache: inputs are short chat messages, and
/// low-RAM phones should not carry megabytes of regex cache per pattern.
pub fn rx(pattern: &str) -> Regex {
    RegexBuilder::new(pattern)
        .dfa_size_limit(256 * 1024)
        .size_limit(4 * 1024 * 1024)
        .build()
        .expect("static regex")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lines_match_kotlin() {
        assert_eq!(kt_lines("a\r\nb\nc\rd"), vec!["a", "b", "c", "d"]);
        assert_eq!(kt_lines(""), vec![""]);
        assert_eq!(kt_lines("a\n"), vec!["a", ""]);
    }

    #[test]
    fn utf16_helpers() {
        assert_eq!(u16len("a😀"), 3);
        assert_eq!(take_u16("a😀b", 2), "a");
        assert_eq!(take_u16("a😀b", 3), "a😀");
        assert_eq!(take_u16("abc", 10), "abc");
        assert_eq!(kt_trim("\u{a0} x \u{1f}"), "x");
        assert_eq!(collapse_ws("a \t\n b"), "a b");
    }
}
