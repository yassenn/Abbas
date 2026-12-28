//! Darija typed in Latin letters ("arabizi") into Arabic letters.
//!
//! Digits stand for letters Latin lacks: 2 ء, 3 ع, 5 خ, 7 ح, 8 غ, 9 ق. Short vowels are
//! mostly not written in Arabic script, so "e" is dropped and "a", "i", "o", "u" become
//! the long letters. This is a best guess per word; the word list in [`crate::lexicon`]
//! overrides it for the commonest words.

use crate::lexicon::{lookup, ARABIZI_WORDS};

/// Lower case, French accents removed.
pub fn fold_latin(word: &str) -> String {
    let mut out = String::new();
    for c in word.chars().flat_map(char::to_lowercase) {
        match c {
            'à' | 'â' | 'ä' => out.push('a'),
            'ç' => out.push('c'),
            'é' | 'è' | 'ê' | 'ë' => out.push('e'),
            'î' | 'ï' => out.push('i'),
            'ô' | 'ö' => out.push('o'),
            'ù' | 'û' | 'ü' => out.push('u'),
            '’' => out.push('\''),
            _ => out.push(c),
        }
    }
    out
}

/// True for a word that mixes Latin letters with the digits arabizi uses as letters.
pub fn has_digit_letters(word: &str) -> bool {
    word.chars().any(|c| c.is_ascii_alphabetic()) && word.chars().any(|c| matches!(c, '2' | '3' | '5' | '7' | '8' | '9'))
}

/// One arabizi word in Arabic letters.
pub fn transliterate(word: &str) -> String {
    let w = fold_latin(word);
    if let Some(known) = lookup(ARABIZI_WORDS, &w) {
        return known.to_string();
    }
    let cs: Vec<char> = w.chars().filter(|c| c.is_ascii_alphanumeric()).collect();
    let mut out = String::new();
    let mut i = 0;
    while i < cs.len() {
        let (c, next) = (cs[i], cs.get(i + 1).copied());
        let first = i == 0;
        let last = |n: usize| i + n >= cs.len();
        // Doubled consonants are written once.
        if next == Some(c) && !matches!(c, 'a' | 'e' | 'i' | 'o' | 'u') {
            i += 1;
            continue;
        }
        let (piece, used): (&str, usize) = match (c, next) {
            ('c', Some('h')) | ('s', Some('h')) => ("ش", 2),
            ('k', Some('h')) => ("خ", 2),
            ('g', Some('h')) => ("غ", 2),
            ('p', Some('h')) => ("ف", 2),
            ('d', Some('j')) => ("ج", 2),
            ('o', Some('u')) => ("و", 2),
            ('i', Some('y')) if cs.get(i + 2) == Some(&'a') && last(3) => ("ية", 3),
            ('i', Some('a')) if last(2) => ("ية", 2),
            ('2', _) => ("ء", 1),
            ('3', _) => ("ع", 1),
            ('5', _) => ("خ", 1),
            ('7', _) => ("ح", 1),
            ('8', _) => ("غ", 1),
            ('9', _) => ("ق", 1),
            ('a', _) if first => ("أ", 1),
            ('i', _) if first => ("إي", 1),
            ('e', _) if first => ("إ", 1),
            ('o', _) | ('u', _) if first => ("أو", 1),
            ('a', _) => ("ا", 1),
            ('i', _) | ('y', _) => ("ي", 1),
            ('o', _) | ('u', _) | ('w', _) => ("و", 1),
            ('e', _) if last(1) && cs.len() > 2 => ("ة", 1),
            ('e', _) => ("", 1),
            ('b', _) => ("ب", 1),
            ('c', Some('e')) | ('c', Some('i')) => ("س", 1),
            ('c', _) | ('k', _) => ("ك", 1),
            ('d', _) => ("د", 1),
            ('f', _) => ("ف", 1),
            ('g', _) => ("گ", 1),
            ('h', _) => ("ه", 1),
            ('j', _) => ("ج", 1),
            ('l', _) => ("ل", 1),
            ('m', _) => ("م", 1),
            ('n', _) => ("ن", 1),
            ('p', _) => ("پ", 1),
            ('q', _) => ("ق", 1),
            ('r', _) => ("ر", 1),
            ('s', _) => ("س", 1),
            ('t', _) => ("ت", 1),
            ('v', _) => ("ڤ", 1),
            ('x', _) => ("كس", 1),
            ('z', _) => ("ز", 1),
            _ => ("", 1),
        };
        out.push_str(piece);
        i += used;
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn common_words() {
        for (latin, arabic) in [
            ("Salam", "سلام"), ("kif", "كيف"), ("dayr", "داير"), ("Wach", "واش"), ("bikhir", "بيخير"),
            ("3lach", "علاش"), ("jitich", "جيتيش"), ("7na", "حنا"), ("tsennak", "تسناك"), ("bzzaf", "بزاف"),
            ("9oli", "قولي"), ("lih", "ليه"), ("ghadi", "غادي"), ("nji", "نجي"), ("m3a", "مع"), ("dyal", "ديال"),
            ("l3chiya", "العشية"), ("ma", "ما"), ("nta", "نتا"), ("kayn", "كاين"), ("mchit", "مشيت"),
            ("khouya", "خويا"), ("sift", "سيفت"), ("3iyet", "عييت"), ("9elleb", "قلب"), ("werrini", "وريني"),
        ] {
            assert_eq!(transliterate(latin), arabic, "{latin}");
        }
    }

    #[test]
    fn digit_letters() {
        assert!(has_digit_letters("3lach") && has_digit_letters("m3a") && has_digit_letters("9oli"));
        assert!(!has_digit_letters("5") && !has_digit_letters("salam") && !has_digit_letters("a1"));
        assert_eq!(fold_latin("Écoleçà"), "ecoleca");
    }
}
