//! Document chunking and Okapi BM25 ranking (port of `repository/Retrieval.kt`).

use crate::util::{collapse_ws, java_ws, kt_trim, u16len};
use std::collections::HashMap;
use std::sync::OnceLock;

fn is_sentence_end(c: char) -> bool {
    matches!(c, '.' | '!' | '?' | '…')
}

/// Splits on `(?<=[.!?…])\s+|\n\s*\n` (same leftmost-first semantics as the Kotlin regex).
fn split_sentences(text: &str) -> Vec<&str> {
    let chars: Vec<(usize, char)> = text.char_indices().collect();
    let n = chars.len();
    let byte_at = |i: usize| if i < n { chars[i].0 } else { text.len() };
    let mut out = Vec::new();
    let mut start = 0usize; // byte offset of the current piece
    let mut i = 0usize;
    while i < n {
        let c = chars[i].1;
        if !java_ws(c) {
            i += 1;
            continue;
        }
        let mut end = i;
        while end < n && java_ws(chars[end].1) {
            end += 1;
        }
        // Alternative 1: whitespace run right after sentence punctuation.
        if i > 0 && is_sentence_end(chars[i - 1].1) {
            out.push(&text[start..byte_at(i)]);
            start = byte_at(end);
            i = end;
            continue;
        }
        // Alternative 2: a newline, optional whitespace, then a newline (greedy).
        if c == '\n' {
            let mut last_nl = None;
            let mut j = end;
            while j > i + 1 {
                j -= 1;
                if chars[j].1 == '\n' {
                    last_nl = Some(j);
                    break;
                }
            }
            if let Some(j) = last_nl {
                out.push(&text[start..byte_at(i)]);
                start = byte_at(j + 1);
                i = j + 1;
                continue;
            }
        }
        i += 1;
    }
    out.push(&text[start..]);
    out
}

fn word_count(s: &str) -> usize {
    s.bytes().filter(|b| *b == b' ').count() + 1
}

/// Splits text into ~`target_words`-word chunks on sentence boundaries, with about
/// `overlap_words` words shared between consecutive chunks.
pub fn chunk(text: &str, target_words: usize, overlap_words: usize) -> Vec<String> {
    let target = target_words.max(1);
    let mut sentences: Vec<String> = Vec::new();
    for piece in split_sentences(text) {
        let collapsed = collapse_ws(piece);
        let s = kt_trim(&collapsed);
        if s.is_empty() {
            continue;
        }
        let words: Vec<&str> = s.split(' ').collect();
        if words.len() <= target {
            sentences.push(s.to_string());
        } else {
            for group in words.chunks(target) {
                sentences.push(group.join(" "));
            }
        }
    }
    let mut chunks = Vec::new();
    let mut current: Vec<String> = Vec::new();
    let mut count = 0usize;
    for sentence in sentences {
        let n = word_count(&sentence);
        if count + n > target && !current.is_empty() {
            chunks.push(current.join(" "));
            let mut carried = 0usize;
            let mut keep_from = current.len();
            for (idx, s) in current.iter().enumerate().rev() {
                let w = word_count(s);
                if carried + w > overlap_words {
                    break;
                }
                carried += w;
                keep_from = idx;
            }
            current.drain(..keep_from);
            count = carried;
        }
        current.push(sentence);
        count += n;
    }
    if !current.is_empty() {
        chunks.push(current.join(" "));
    }
    chunks
}

const K1: f64 = 1.2;
const B: f64 = 0.75;

fn is_stop_word(w: &str) -> bool {
    // A `match` compiles to a length switch plus a few comparisons; this runs once per token.
    w.len() <= 6
        && matches!(
            w,
            "the" | "a" | "an" | "and" | "or" | "of" | "to" | "in" | "on" | "for" | "is" | "are" | "was" | "were" | "be" | "it" | "this" | "that" | "with" | "as" | "at" | "by" | "from" | "what" | "which" | "who" | "how" | "when" | "where" | "why" | "do" | "does" | "did" | "i" | "you" | "me" | "my" | "your" | "we" | "our" | "they" | "their" | "about" | "can" | "could" | "please" | "tell" | "give" | "say" | "says" | "there" | "any" | "some" | "into" | "than" | "then" | "so" | "if" | "el" | "la" | "los" | "las" | "de" | "del" | "y" | "en" | "un" | "una" | "que" | "es" | "por" | "para" | "con" | "se"
        )
}

/// Sorted, non-overlapping ranges of `[\p{L}\p{N}]` above ASCII.
fn term_ranges() -> &'static [(char, char)] {
    static RANGES: OnceLock<Vec<(char, char)>> = OnceLock::new();
    RANGES.get_or_init(|| {
        use regex_syntax::hir::{Class, HirKind};
        let hir = regex_syntax::Parser::new().parse(r"[\p{L}\p{N}]").expect("class");
        match hir.kind() {
            HirKind::Class(Class::Unicode(cls)) => cls.ranges().iter().map(|r| (r.start(), r.end())).collect(),
            _ => Vec::new(),
        }
    })
}

/// `[\p{L}\p{N}]`.
pub fn is_term_char(c: char) -> bool {
    if c.is_ascii() {
        return c.is_ascii_alphanumeric();
    }
    let r = term_ranges();
    r.binary_search_by(|&(lo, hi)| {
        if c < lo {
            std::cmp::Ordering::Greater
        } else if c > hi {
            std::cmp::Ordering::Less
        } else {
            std::cmp::Ordering::Equal
        }
    })
    .is_ok()
}

/// Light English stemmer; `w` is lower-case. Lengths are UTF-16 units, as in Kotlin.
fn stem_into(w: &str, out: &mut String) {
    out.clear();
    let len = u16len(w);
    if len > 5 && w.ends_with("ing") {
        out.push_str(&w[..w.len() - 3]);
    } else if len > 4 && w.ends_with("ies") {
        out.push_str(&w[..w.len() - 3]);
        out.push('y');
    } else if len > 4 && w.ends_with("ed") {
        out.push_str(&w[..w.len() - 2]);
    } else if len > 4 && w.ends_with("es") {
        out.push_str(&w[..w.len() - 2]);
    } else if len > 3 && w.ends_with('s') && !w.ends_with("ss") {
        out.push_str(&w[..w.len() - 1]);
    } else {
        out.push_str(w);
    }
}

fn lower_into(text: &str, buf: &mut String) {
    buf.clear();
    if text.is_ascii() {
        buf.push_str(text);
        buf.make_ascii_lowercase();
    } else {
        // Whole-string lowering keeps the context-sensitive final-sigma rule Java applies.
        buf.push_str(&text.to_lowercase());
    }
}

/// Calls `f` with each lower-cased, stop-word-free, stemmed term of `lower`.
fn for_each_term(lower: &str, stem_buf: &mut String, mut f: impl FnMut(&str)) {
    let mut start: Option<usize> = None;
    let emit = |w: &str, stem_buf: &mut String, f: &mut dyn FnMut(&str)| {
        let long_enough = w.len() > 3 || u16len(w) > 1;
        if long_enough && !is_stop_word(w) {
            stem_into(w, stem_buf);
            f(stem_buf);
        }
    };
    for (i, c) in lower.char_indices() {
        if is_term_char(c) {
            if start.is_none() {
                start = Some(i);
            }
        } else if let Some(s) = start.take() {
            emit(&lower[s..i], stem_buf, &mut f);
        }
    }
    if let Some(s) = start {
        emit(&lower[s..], stem_buf, &mut f);
    }
}

/// Lower-cased, stop-word-free, lightly stemmed terms.
pub fn terms(text: &str) -> Vec<String> {
    let mut lower = String::new();
    lower_into(text, &mut lower);
    let mut out = Vec::new();
    let mut buf = String::new();
    for_each_term(&lower, &mut buf, |t| out.push(t.to_string()));
    out
}

/// Top `k` documents for `query` as `(index, score)`. Hits under `relative_floor` × the best
/// score are dropped. `titles`, when given, must be as long as `texts`.
///
/// Only the query terms are counted per document, so nothing is allocated per document
/// beyond one reused lower-casing buffer.
pub fn rank<S: AsRef<str>>(
    query: &str,
    texts: &[S],
    titles: Option<&[S]>,
    k: usize,
    relative_floor: f64,
) -> Vec<(usize, f64)> {
    let mut q: Vec<String> = Vec::new();
    for t in terms(query) {
        if !q.contains(&t) {
            q.push(t);
        }
    }
    if q.is_empty() || texts.is_empty() {
        return Vec::new();
    }
    let qn = q.len();
    // Queries hold a handful of terms: a linear scan beats hashing every document token.
    let qmap: Option<HashMap<&str, usize>> =
        if qn > 12 { Some(q.iter().enumerate().map(|(i, t)| (t.as_str(), i)).collect()) } else { None };
    let lookup = |t: &str| -> Option<usize> {
        match &qmap {
            Some(m) => m.get(t).copied(),
            None => q.iter().position(|x| x.len() == t.len() && x == t),
        }
    };
    let n_docs = texts.len();
    let mut tf = vec![0u32; n_docs * qn];
    let mut lens = vec![0u32; n_docs];
    let mut df = vec![0u32; qn];
    let mut lower = String::new();
    let mut buf = String::new();
    let mut total_len = 0u64;
    for (d, text) in texts.iter().enumerate() {
        let row = &mut tf[d * qn..(d + 1) * qn];
        let mut len = 0u32;
        let mut count = |src: &str, lower: &mut String, buf: &mut String| {
            lower_into(src, lower);
            for_each_term(lower, buf, |t| {
                len += 1;
                if let Some(j) = lookup(t) {
                    row[j] += 1;
                }
            });
        };
        count(text.as_ref(), &mut lower, &mut buf);
        if let Some(ts) = titles {
            if let Some(title) = ts.get(d) {
                count(title.as_ref(), &mut lower, &mut buf);
            }
        }
        lens[d] = len;
        total_len += len as u64;
        for j in 0..qn {
            if row[j] > 0 {
                df[j] += 1;
            }
        }
    }
    let n = n_docs as f64;
    let avg_len = (total_len as f64 / n).max(1.0);
    let idf: Vec<f64> = df
        .iter()
        .map(|&d| {
            let d = d as f64;
            (1.0 + (n - d + 0.5) / (d + 0.5)).ln()
        })
        .collect();
    let mut scored: Vec<(usize, f64)> = Vec::new();
    for d in 0..n_docs {
        let row = &tf[d * qn..(d + 1) * qn];
        let mut score = 0.0f64;
        for j in 0..qn {
            if row[j] == 0 {
                continue;
            }
            let f = row[j] as f64;
            score += idf[j] * (f * (K1 + 1.0)) / (f + K1 * (1.0 - B + B * lens[d] as f64 / avg_len));
        }
        if score > 0.0 {
            scored.push((d, score));
        }
    }
    scored.sort_by(|a, b| b.1.partial_cmp(&a.1).unwrap_or(std::cmp::Ordering::Equal));
    let best = match scored.first() {
        Some(b) => b.1,
        None => return Vec::new(),
    };
    scored.retain(|h| h.1 >= best * relative_floor);
    scored.truncate(k);
    scored
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn terms_drop_stop_words_and_stem() {
        assert_eq!(terms("The cats are running to the parties"), vec!["cat", "runn", "party"]);
        assert_eq!(terms("Boss classes passed"), vec!["boss", "class", "pass"]);
        assert_eq!(terms("a I x"), Vec::<String>::new());
        assert_eq!(terms("Ünïcode-Wörter 123"), vec!["ünïcode", "wörter", "123"]);
    }

    #[test]
    fn rank_prefers_matching_document() {
        let docs = ["The invoice is due on Friday", "Lunch with Ana at noon", "Invoice invoice paid"];
        let hits = rank("invoice due", &docs, None, 5, 0.25);
        assert_eq!(hits[0].0, 0);
        assert!(hits.iter().all(|h| h.0 != 1));
        assert!(rank("the of", &docs, None, 5, 0.25).is_empty());
        assert!(rank("zebra", &docs, None, 5, 0.25).is_empty());
    }

    #[test]
    fn rank_uses_titles_and_k() {
        let docs = ["nothing here", "nothing there"];
        let titles = ["Budget report", "Holiday"];
        let hits = rank("budget", &docs, Some(&titles), 1, 0.25);
        assert_eq!(hits.len(), 1);
        assert_eq!(hits[0].0, 0);
    }

    #[test]
    fn chunk_splits_on_sentences_with_overlap() {
        let text = "One two three. Four five six. Seven eight nine. Ten eleven twelve.";
        let c = chunk(text, 6, 3);
        assert_eq!(c[0], "One two three. Four five six.");
        assert_eq!(c[1], "Four five six. Seven eight nine.");
        assert_eq!(c.last().unwrap(), "Seven eight nine. Ten eleven twelve.");
    }

    #[test]
    fn chunk_handles_paragraphs_and_run_ons() {
        assert_eq!(chunk("a b\n\n  \nc d", 100, 0), vec!["a b c d"]);
        assert_eq!(chunk("a b c d e", 2, 0), vec!["a b", "c d", "e"]);
        assert!(chunk("  \n ", 10, 2).is_empty());
        assert_eq!(split_sentences("Hi. There\nyou"), vec!["Hi.", "There\nyou"]);
        assert_eq!(split_sentences("a\n \n\n b"), vec!["a", " b"]);
    }
}
