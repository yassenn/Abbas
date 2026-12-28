//! Cutting a reply into pieces a Darija voice can say in one breath.
//!
//! Cuts fall, in this order of preference, at the end of a sentence, at a comma, and
//! before a linking word ("ولكن", "باش", "حيت"). A piece is never cut inside a word, and
//! a very short piece is joined to its neighbour instead of being read alone, because a
//! voice gives every piece its own falling tone.

const SENTENCE_END: &[char] = &['.', '!', '?', '؟', '؛', '\n', '…'];
const CLAUSE_END: &[char] = &['،', ',', ';', ':'];
const LINKERS: &[&str] = &["ولكن", "باش", "حيت", "حيث", "ملي", "ومن", "داكشي", "وبقيت", "ولا", "أو", "و"];

pub const DEFAULT_MAX_CHARS: usize = 120;
const MIN_CHARS: usize = 12;

fn len(s: &str) -> usize { s.chars().count() }

fn split_after(text: &str, marks: &[char]) -> Vec<String> {
    let mut out = Vec::new();
    let mut cur = String::new();
    let cs: Vec<char> = text.chars().collect();
    for (i, c) in cs.iter().enumerate() {
        cur.push(*c);
        // A dot between digits ("49.90") or a colon in a time is not a cut.
        let inside_number = i > 0 && cs[i - 1].is_ascii_digit() && cs.get(i + 1).map_or(false, |n| n.is_ascii_digit());
        if marks.contains(c) && !inside_number && !cs.get(i + 1).map_or(false, |n| marks.contains(n)) {
            out.push(std::mem::take(&mut cur));
        }
    }
    if !cur.trim().is_empty() {
        out.push(cur);
    }
    out
}

fn split_at_linkers(text: &str, max: usize) -> Vec<String> {
    let mut out = Vec::new();
    let mut cur = String::new();
    for word in text.split_whitespace() {
        let over = len(&cur) + 1 + len(word) > max;
        let linker = LINKERS.contains(&word) || (word.starts_with('و') && len(word) > 3);
        if !cur.is_empty() && (over || (linker && len(&cur) * 2 >= max)) {
            out.push(std::mem::take(&mut cur));
        }
        if !cur.is_empty() {
            cur.push(' ');
        }
        cur.push_str(word);
    }
    if !cur.is_empty() {
        out.push(cur);
    }
    out
}

/// Pieces of at most `max_chars` characters (a single longer word is kept whole).
pub fn chunk(text: &str, max_chars: usize) -> Vec<String> {
    let max = max_chars.max(MIN_CHARS * 2);
    let mut pieces: Vec<String> = Vec::new();
    for sentence in split_after(text, SENTENCE_END) {
        let sentence = sentence.trim();
        if sentence.is_empty() {
            continue;
        }
        if len(sentence) <= max {
            pieces.push(sentence.to_string());
            continue;
        }
        // Too long: fill up to the limit clause by clause, then word by word.
        let mut cur = String::new();
        for clause in split_after(sentence, CLAUSE_END) {
            let clause = clause.trim();
            if len(&cur) + 1 + len(clause) <= max {
                if !cur.is_empty() {
                    cur.push(' ');
                }
                cur.push_str(clause);
                continue;
            }
            if !cur.is_empty() {
                pieces.push(std::mem::take(&mut cur));
            }
            if len(clause) <= max {
                cur = clause.to_string();
            } else {
                let mut parts = split_at_linkers(clause, max);
                cur = parts.pop().unwrap_or_default();
                pieces.extend(parts);
            }
        }
        if !cur.is_empty() {
            pieces.push(cur);
        }
    }
    // Join a very short piece to a neighbour when the pair still fits.
    let mut out: Vec<String> = Vec::new();
    for p in pieces {
        match out.last_mut() {
            Some(prev) if (len(&p) < MIN_CHARS || len(prev) < MIN_CHARS) && len(prev) + 1 + len(&p) <= max => {
                prev.push(' ');
                prev.push_str(&p);
            }
            _ => out.push(p),
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sentences_stay_whole_and_short_ones_join() {
        // A very short sentence joins its neighbour instead of being read alone.
        assert_eq!(chunk("السلام عليكم، كيف داير؟ لاباس عليك؟", 120), vec!["السلام عليكم، كيف داير؟ لاباس عليك؟"]);
        assert_eq!(chunk("دابا غادي نمشي للسوق. ماشي بعيد بزاف من هنا.", 120), vec!["دابا غادي نمشي للسوق.", "ماشي بعيد بزاف من هنا."]);
        assert_eq!(chunk("خاصني: خبز، حليب، وزيت. صافي!", 120), vec!["خاصني: خبز، حليب، وزيت. صافي!"]);
        assert_eq!(chunk("الثمن 49.90 درهم. مزيان بزاف هاد الثمن.", 120).len(), 2);
        assert!(chunk("", 120).is_empty());
    }

    #[test]
    fn long_sentence_is_cut_at_commas_then_linkers() {
        let long = "ملي وصلت للدار لقيت الباب مسدود، وما عنديش الساروت، داكشي علاش عيطت لخويا باش يجيب ليا النسخة التانية، وبقيت كنتسنى فيه تقريبا ساعة ونص حتى جا.";
        let parts = chunk(long, 80);
        assert!(parts.len() >= 2, "{parts:?}");
        assert!(parts.iter().all(|p| len(p) <= 80 && len(p) >= MIN_CHARS), "{parts:?}");
        // Nothing is lost or reordered.
        assert_eq!(parts.join(" ").split_whitespace().collect::<Vec<_>>(), long.split_whitespace().collect::<Vec<_>>());
        // Every cut is after a comma or before a linking word.
        for w in parts.windows(2) {
            let first = w[1].split_whitespace().next().unwrap();
            assert!(w[0].ends_with('،') || LINKERS.contains(&first) || first.starts_with('و'), "{parts:?}");
        }
        let no_commas = "مشيت للسوق وشريت الخضرة والفواكه ولكن نسيت الخبز باش نرجع ليه من بعد حيت الحانوت كان مسدود فهاد الوقت";
        let parts = chunk(no_commas, 60);
        assert!(parts.len() >= 2 && parts.iter().all(|p| len(p) <= 60), "{parts:?}");
        assert_eq!(parts.join(" "), no_commas);
    }
}
