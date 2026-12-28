//! Text folding shared by search, entity linking and tool routing.
//!
//! One folding for four languages: lower case, French accents removed, Arabic marks and
//! letter variants unified, Arabic-Indic digits turned into ASCII digits.

/// Appends the folded form of `c` (nothing for marks that carry no letter).
pub fn fold_char(c: char, out: &mut String) {
    match c {
        // Arabic short vowels, shadda, sukun, dagger alef, tatweel.
        '\u{064B}'..='\u{065F}' | '\u{0670}' | '\u{0640}' => {}
        'أ' | 'إ' | 'آ' | 'ٱ' => out.push('ا'),
        'ى' | 'ئ' => out.push('ي'),
        'ة' => out.push('ه'),
        'ؤ' => out.push('و'),
        'گ' | 'ڭ' | 'ݣ' => out.push('ك'),
        'ڤ' => out.push('ف'),
        'پ' => out.push('ب'),
        '\u{0660}'..='\u{0669}' => out.push((b'0' + (c as u32 - 0x0660) as u8) as char),
        '\u{06F0}'..='\u{06F9}' => out.push((b'0' + (c as u32 - 0x06F0) as u8) as char),
        '\'' | '’' | '‘' | 'ʼ' => out.push(' '),
        _ => {
            for l in c.to_lowercase() {
                match l {
                    'à' | 'â' | 'ä' | 'á' | 'ã' => out.push('a'),
                    'ç' => out.push('c'),
                    'é' | 'è' | 'ê' | 'ë' => out.push('e'),
                    'î' | 'ï' | 'í' | 'ì' => out.push('i'),
                    'ô' | 'ö' | 'ó' | 'ò' => out.push('o'),
                    'ù' | 'û' | 'ü' | 'ú' => out.push('u'),
                    'ÿ' => out.push('y'),
                    'ñ' => out.push('n'),
                    'œ' => out.push_str("oe"),
                    'æ' => out.push_str("ae"),
                    _ => out.push(l),
                }
            }
        }
    }
}

pub fn fold(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    for c in text.chars() {
        fold_char(c, &mut out);
    }
    out
}

/// Folded words in order, split at anything that is not a letter or a digit.
pub fn words(text: &str) -> Vec<String> {
    fold(text)
        .split(|c: char| !c.is_alphanumeric())
        .filter(|w| !w.is_empty())
        .map(str::to_string)
        .collect()
}

pub fn is_arabic(c: char) -> bool {
    ('\u{0600}'..='\u{06FF}').contains(&c) || ('\u{0750}'..='\u{077F}').contains(&c)
}

/// Removes the Arabic definite article (and a joined one-letter particle before it)
/// from a folded word, when enough of the word is left.
pub fn strip_article(word: &str) -> &str {
    let n = word.chars().count();
    for (prefix, min) in [("وال", 6), ("بال", 6), ("فال", 6), ("كال", 6), ("لل", 5), ("ال", 5)] {
        if n >= min {
            if let Some(rest) = word.strip_prefix(prefix) {
                return rest;
            }
        }
    }
    word
}

const STOP: &[&str] = &[
    // English
    "the", "a", "an", "of", "to", "in", "on", "at", "for", "and", "or", "is", "are", "was",
    "were", "be", "do", "did", "does", "have", "has", "had", "i", "me", "my", "you", "it",
    "that", "this", "with", "from", "about", "what", "any", "there",
    // French
    "le", "la", "les", "un", "une", "des", "du", "de", "et", "ou", "est", "sont", "que",
    "qui", "quoi", "ce", "cette", "ces", "mon", "ma", "mes", "je", "tu", "il", "elle", "en",
    "dans", "sur", "pour", "avec", "au", "aux", "ai", "as", "moi", "propos",
    // Arabic and Darija (folded, article stripped)
    "في", "من", "عن", "علي", "الي", "هل", "ما", "ماذا", "هذا", "هذه", "لي", "ليا", "واش",
    "شنو", "شي", "ديال", "ديالي", "هاد", "لا", "او", "ان", "هو", "هي", "التي", "الذي", "حول",
    // Darija in Latin letters
    "wach", "chno", "chi", "dyal", "dyali", "lia", "liya", "li", "f", "l", "had", "3la", "homa",
];

/// Search terms: folded words without articles, one-letter Latin leftovers and stop words.
pub fn tokens(text: &str) -> Vec<String> {
    words(text)
        .into_iter()
        .map(|w| strip_article(&w).to_string())
        .filter(|w| {
            let mut cs = w.chars();
            let first = cs.next().unwrap();
            let single = cs.next().is_none();
            !(single && !first.is_ascii_digit()) && !STOP.contains(&w.as_str())
        })
        .collect()
}

/// A script-independent consonant skeleton, used to match a name written in Arabic
/// letters with the same name in Latin letters ("محمد" and "Mohamed" both give "mhmd").
/// It is a matching key, not a transliteration: vowels and weak letters are dropped.
pub fn skeleton(word: &str) -> String {
    let mut latin = String::new();
    for c in word.chars() {
        match c {
            'ڤ' => latin.push('f'),
            _ => fold_char(c, &mut latin),
        }
    }
    let cs: Vec<char> = latin.chars().collect();
    let mut out = String::new();
    let push = |s: &str, out: &mut String| {
        for ch in s.chars() {
            if !out.ends_with(ch) {
                out.push(ch);
            }
        }
    };
    let mut i = 0;
    while i < cs.len() {
        let c = cs[i];
        let next = cs.get(i + 1).copied();
        let (piece, used): (&str, usize) = match (c, next) {
            ('c', Some('h')) | ('s', Some('h')) => ("sh", 2),
            ('k', Some('h')) => ("kh", 2),
            ('g', Some('h')) => ("gh", 2),
            ('p', Some('h')) => ("f", 2),
            ('d', Some('j')) => ("j", 2),
            ('t', Some('h')) => ("t", 2),
            ('d', Some('h')) => ("d", 2),
            ('c', Some('e')) | ('c', Some('i')) | ('c', Some('y')) => ("s", 1),
            ('c', _) | ('q', _) | ('k', _) | ('9', _) | ('ق', _) | ('ك', _) => ("k", 1),
            // A leading y or w is a consonant ("Youssef", "Walid"); elsewhere it is a vowel.
            ('y', _) | ('ي', _) if i == 0 => ("y", 1),
            ('w', _) | ('و', _) if i == 0 => ("w", 1),
            ('7', _) | ('ح', _) | ('ه', _) | ('h', _) => ("h", 1),
            ('5', _) | ('خ', _) => ("kh", 1),
            ('8', _) | ('غ', _) => ("gh", 1),
            ('p', _) | ('ب', _) | ('b', _) => ("b", 1),
            ('v', _) | ('ف', _) | ('f', _) => ("f", 1),
            ('x', _) => ("ks", 1),
            ('ت', _) | ('ث', _) | ('ط', _) | ('t', _) => ("t", 1),
            ('د', _) | ('ذ', _) | ('ض', _) | ('ظ', _) | ('d', _) => ("d", 1),
            ('س', _) | ('ص', _) | ('s', _) => ("s", 1),
            ('ش', _) => ("sh", 1),
            ('ج', _) | ('j', _) => ("j", 1),
            ('ر', _) | ('r', _) => ("r", 1),
            ('ز', _) | ('z', _) => ("z", 1),
            ('ل', _) | ('l', _) => ("l", 1),
            ('م', _) | ('m', _) => ("m", 1),
            ('ن', _) | ('n', _) => ("n", 1),
            // A hard g is written ك or گ in Arabic letters ("Agadir", "أكادير").
            ('g', _) => ("k", 1),
            // Vowels, weak letters, hamza, ayn (and its "3"), "2" for hamza.
            _ => ("", 1),
        };
        push(piece, &mut out);
        i += used;
    }
    while out.ends_with('h') && out.len() > 1 {
        out.pop();
    }
    out
}

/// True when `pattern` (already folded words; a trailing `*` on a word means "starts
/// with") occurs as consecutive words. An Arabic word may carry one joined particle
/// (و ب ل ف) in front of the pattern word.
pub fn has_phrase(words: &[String], pattern: &[String]) -> bool {
    if pattern.is_empty() || pattern.len() > words.len() {
        return false;
    }
    (0..=words.len() - pattern.len()).any(|i| pattern.iter().enumerate().all(|(j, p)| word_matches(&words[i + j], p)))
}

fn word_matches(word: &str, pat: &str) -> bool {
    let direct = |w: &str| match pat.strip_suffix('*') {
        Some(stem) => w.starts_with(stem),
        None => w == pat,
    };
    if direct(word) {
        return true;
    }
    let mut cs = word.chars();
    match cs.next() {
        Some('و') | Some('ب') | Some('ل') | Some('ف') => direct(cs.as_str()),
        _ => false,
    }
}

/// Prepares a phrase pattern for [`has_phrase`]: folded, split at spaces, `*` kept.
pub fn pattern(phrase: &str) -> Vec<String> {
    fold(phrase).split_whitespace().map(str::to_string).collect()
}

/// Search terms plus a `~skeleton` term for each longer word, so that a keyword index
/// matches a word across scripts and spellings ("يوسف" and "Youssef", "bank" and "banque").
pub fn index_terms(text: &str) -> Vec<String> {
    let mut out = tokens(text);
    let extra: Vec<String> = out.iter().map(|t| skeleton(t)).filter(|s| s.len() >= 3).map(|s| format!("~{s}")).collect();
    out.extend(extra);
    out
}

/// 64-bit FNV-1a. Stable across platforms, so hashes can be stored.
pub fn fnv1a(bytes: &[u8]) -> u64 {
    let mut h: u64 = 0xcbf2_9ce4_8422_2325;
    for b in bytes {
        h ^= *b as u64;
        h = h.wrapping_mul(0x0000_0100_0000_01b3);
    }
    h
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn folds_accents_arabic_marks_and_digits() {
        assert_eq!(fold("Élève À l'École"), "eleve a l ecole");
        assert_eq!(fold("مُحَمَّد"), "محمد");
        assert_eq!(fold("أحمد إلى مدرسة"), "احمد الي مدرسه");
        assert_eq!(fold("٢٠٢٦"), "2026");
        assert_eq!(fold("ڭلميم"), "كلميم");
    }

    #[test]
    fn tokens_drop_articles_and_stop_words() {
        assert_eq!(tokens("Find the email about the invoice"), vec!["find", "email", "invoice"]);
        assert_eq!(tokens("Trouve le mail à propos de la facture"), vec!["trouve", "mail", "facture"]);
        assert_eq!(tokens("ابحث عن الفاتورة في البريد"), vec!["ابحث", "فاتوره", "بريد"]);
        assert_eq!(tokens("l'appel d'hier"), vec!["appel", "hier"]);
    }

    #[test]
    fn skeleton_matches_across_scripts() {
        for (ar, lat) in [
            ("محمد", "Mohamed"), ("يوسف", "Youssef"), ("فاطمة", "Fatima"), ("خديجة", "Khadija"),
            ("حسن", "Hassan"), ("رشيد", "Rachid"), ("سعيد", "Said"), ("كريم", "Karim"),
            ("أكادير", "Agadir"), ("گلميم", "Guelmim"), ("العلمي", "Alami"), ("بناني", "Bennani"),
        ] {
            assert_eq!(skeleton(strip_article(&fold(ar))), skeleton(lat), "{ar} / {lat}");
        }
        assert_eq!(skeleton("mo7amed"), skeleton("Mohamed"));
        assert_ne!(skeleton("Karim"), skeleton("Kamal"));
    }

    #[test]
    fn phrase_matching() {
        let w = words("واش جاوني شي ميساجات بالبريد");
        assert!(has_phrase(&w, &pattern("ميساج*")));
        assert!(!has_phrase(&w, &pattern("ميساج")));
        assert!(has_phrase(&words("la semaine dernière"), &pattern("semaine derniere")));
        assert!(has_phrase(&words("ومكالماتي"), &pattern("مكالم*")));
        assert!(!has_phrase(&words("hello"), &pattern("hell")));
    }
}
