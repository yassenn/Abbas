//! The whole pass: one text in, the same text with everything a Darija voice cannot read
//! rewritten as Arabic-script words.

use crate::arabizi::{fold_latin, has_digit_letters, transliterate};
use crate::lexicon::{lookup, ARABIC_ABBREVIATIONS, ARABIZI_WORDS, ARTICLES, CURRENCIES, LOAN_WORDS, UNITS};
use crate::numbers::{cardinal, clock, date, digits, phone};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Script {
    /// Mostly Arabic letters: read by the Darija voice after [`prepare`].
    Arabic,
    /// Darija in Latin letters: [`prepare`] turns it into Arabic letters for the Darija voice.
    Arabizi,
    /// French or English prose: leave it to a voice of that language, do not prepare it.
    Latin,
    Empty,
}

const ARABIZI_MARKERS: &[&str] = &["wach", "bzaf", "bzzaf", "daba", "kifach", "ghadi", "machi", "dyal", "dyali", "chno",
    "chnou", "fin", "labas", "salam", "wakha", "safi", "mzyan", "kayn", "bghit", "chkoun", "lia", "liya", "nta", "nti",
    "hna", "khoya", "sahbi", "inchallah", "hamdollah", "kif", "dayr", "dayra", "mashi", "walo", "chwiya", "bach", "hit"];

fn is_arabic(c: char) -> bool {
    ('\u{0600}'..='\u{06FF}').contains(&c) || ('\u{0750}'..='\u{077F}').contains(&c)
}

fn is_latin(c: char) -> bool {
    c.is_ascii_alphabetic() || ('\u{00C0}'..='\u{024F}').contains(&c)
}

/// Which voice family should read this text.
pub fn classify(text: &str) -> Script {
    let arabic = text.chars().filter(|c| is_arabic(*c)).count();
    let latin = text.chars().filter(|c| is_latin(*c)).count();
    if arabic == 0 && latin == 0 {
        return Script::Empty;
    }
    // Any real share of Arabic letters makes it a Darija-voice text with loan words in it.
    if arabic * 4 >= latin {
        return Script::Arabic;
    }
    let words: Vec<String> = text.split(|c: char| !(c.is_alphanumeric() || c == '\'')).filter(|w| !w.is_empty()).map(fold_latin).collect();
    let marked = words.iter().filter(|w| has_digit_letters(w) || ARABIZI_MARKERS.contains(&w.as_str())).count();
    if marked >= 1 && marked * 5 >= words.len() {
        Script::Arabizi
    } else {
        Script::Latin
    }
}

struct Cursor<'a> {
    cs: &'a [char],
    i: usize,
}

impl Cursor<'_> {
    fn peek(&self, n: usize) -> Option<char> { self.cs.get(self.i + n).copied() }

    fn digits_at(&self, mut j: usize) -> (String, usize) {
        let mut s = String::new();
        while let Some(c) = self.cs.get(j).filter(|c| c.is_ascii_digit()) {
            s.push(*c);
            j += 1;
        }
        (s, j)
    }

    /// Case-insensitive match of `word` at `j`, not followed by another letter.
    fn word_at(&self, j: usize, word: &str) -> Option<usize> {
        let w: Vec<char> = word.chars().collect();
        let end = j + w.len();
        if end > self.cs.len() {
            return None;
        }
        let same = self.cs[j..end].iter().zip(&w).all(|(a, b)| a.to_lowercase().eq(b.to_lowercase()));
        let last_is_letter = w.last().map_or(false, |c| c.is_alphabetic());
        let glued = last_is_letter && self.cs.get(end).map_or(false, |c| c.is_alphabetic());
        (same && !glued).then_some(end)
    }

    fn skip_spaces(&self, mut j: usize) -> usize {
        while self.cs.get(j) == Some(&' ') || self.cs.get(j) == Some(&'\u{00A0}') {
            j += 1;
        }
        j
    }
}

fn say_fraction(frac: &str) -> String {
    let trimmed = frac.trim_start_matches('0');
    if trimmed.is_empty() {
        return "صفر".to_string();
    }
    let zeros = "صفر ".repeat(frac.len() - trimmed.len());
    format!("{zeros}{}", cardinal(trimmed.parse().unwrap_or(0)))
}

/// A number starting at the cursor: phone, clock time, date, amount with unit or
/// currency, percentage, decimal or plain. Returns the words and the new position.
fn number(c: &Cursor) -> Option<(String, usize)> {
    let start = c.i;
    // Phone: +212 / 00212 / 0 then 9 digits, with optional spaces, dots or dashes.
    let mut j = start;
    let mut raw = String::new();
    if c.cs.get(j) == Some(&'+') {
        j += 1;
        raw.push('+');
    }
    let mut k = j;
    while let Some(ch) = c.cs.get(k) {
        if ch.is_ascii_digit() {
            raw.push(*ch);
        } else if !(matches!(ch, ' ' | '.' | '-') && c.cs.get(k + 1).map_or(false, |n| n.is_ascii_digit()) && raw.len() >= 2) {
            break;
        }
        k += 1;
    }
    let national = raw.strip_prefix("+212").or_else(|| raw.strip_prefix("00212")).map(|r| format!("0{r}")).unwrap_or_else(|| raw.clone());
    if national.len() == 10 && national.starts_with('0') && matches!(national.as_bytes()[1], b'5' | b'6' | b'7' | b'8') {
        return Some((phone(&national), k));
    }
    if c.cs.get(start) == Some(&'+') {
        return None;
    }
    let (int, after_int) = c.digits_at(start);
    if int.is_empty() {
        return None;
    }
    let n: u64 = int.parse().ok()?;
    let next = c.cs.get(after_int).copied();
    // Clock: 9:30, 18h45, 18h.
    if int.len() <= 2 && matches!(next, Some(':') | Some('h') | Some('H')) {
        let (min, after_min) = c.digits_at(after_int + 1);
        let glued = c.cs.get(after_min).map_or(false, |x| x.is_alphanumeric());
        if min.len() == 2 && !glued {
            if let Some(t) = clock(n as u32, min.parse().ok()?) {
                return Some((t, after_min));
            }
        } else if min.is_empty() && next != Some(':') && !glued {
            if let Some(t) = clock(n as u32, 0) {
                return Some((t, after_int + 1));
            }
        }
    }
    // Date: 14/03/2026 or 14/03.
    if int.len() <= 2 && next == Some('/') {
        let (month, after_month) = c.digits_at(after_int + 1);
        if (1..=2).contains(&month.len()) {
            let (year, after_year) = if c.cs.get(after_month) == Some(&'/') { c.digits_at(after_month + 1) } else { (String::new(), after_month) };
            let y = (year.len() == 2 || year.len() == 4).then(|| year.parse().ok()).flatten();
            let end = if y.is_some() { after_year } else { after_month };
            if let Some(d) = date(n as u32, month.parse().ok()?, y) {
                return Some((d, end));
            }
        }
    }
    // Decimal part.
    let (frac, after_num) = match next {
        Some('.') | Some(',') => {
            let (f, e) = c.digits_at(after_int + 1);
            if f.is_empty() || f.len() > 3 { (String::new(), after_int) } else { (f, e) }
        }
        _ => (String::new(), after_int),
    };
    // A long digit string is an identifier, not a quantity.
    let whole = if int.len() > 9 || (int.len() > 1 && int.starts_with('0')) { digits(&int) } else { cardinal(n) };
    let unit_at = c.skip_spaces(after_num);
    for (written, spoken, hundredth) in CURRENCIES {
        if let Some(end) = c.word_at(unit_at, written) {
            let mut s = format!("{whole} {spoken}");
            if !frac.is_empty() && frac.chars().any(|d| d != '0') {
                let cents: u64 = format!("{frac:0<2}")[..2].parse().unwrap_or(0);
                s.push_str(&format!(" و{} {hundredth}", cardinal(cents)));
            }
            return Some((s, end));
        }
    }
    let spoken_number = if frac.is_empty() { whole } else { format!("{whole} فاصلة {}", say_fraction(&frac)) };
    if c.cs.get(unit_at) == Some(&'%') || c.cs.get(unit_at) == Some(&'٪') {
        return Some((format!("{spoken_number} فالمية"), unit_at + 1));
    }
    for (written, spoken) in UNITS {
        if let Some(end) = c.word_at(unit_at, written) {
            return Some((format!("{spoken_number} {spoken}"), end));
        }
    }
    // A digit glued to Latin letters is an arabizi letter, not a number ("3lach").
    if c.cs.get(after_num).map_or(false, |x| is_latin(*x)) {
        return None;
    }
    Some((spoken_number, after_num))
}

/// A run of Latin letters (with arabizi digits, apostrophes and inner hyphens).
fn latin_run(c: &Cursor) -> Option<(String, usize)> {
    let mut j = c.i;
    while let Some(ch) = c.cs.get(j) {
        let inner = matches!(ch, '\'' | '’' | '-') && j > c.i && c.cs.get(j + 1).map_or(false, |n| is_latin(*n));
        if is_latin(*ch) || (ch.is_ascii_digit() && (j > c.i || c.cs.get(j + 1).map_or(false, |n| is_latin(*n)))) || inner || *ch == '°' && j > c.i {
            j += 1;
        } else {
            break;
        }
    }
    (j > c.i && c.cs[c.i..j].iter().any(|ch| is_latin(*ch))).then(|| (c.cs[c.i..j].iter().collect(), j))
}

fn say_latin(word: &str) -> String {
    let key = fold_latin(word);
    if let Some(w) = lookup(ARABIZI_WORDS, &key).filter(|_| key.len() > 2 || has_digit_letters(&key)).or_else(|| lookup(LOAN_WORDS, &key)) {
        return w.to_string();
    }
    // "l'école", "d'accord": try the part after the apostrophe with the elided article.
    if let Some((head, tail)) = key.split_once('\'') {
        if let Some(w) = lookup(LOAN_WORDS, tail) {
            return if head == "l" { format!("ل{w}") } else { w.to_string() };
        }
    }
    key.split('-').map(transliterate).collect::<Vec<_>>().join(" ")
}

/// Rewrites digits, times, dates, amounts, units, abbreviations, French loan words and
/// arabizi into Arabic-script Darija words. Arabic words and punctuation are kept as they
/// are. Meant for text [`classify`] calls `Arabic` or `Arabizi`.
pub fn prepare(text: &str) -> String {
    // Arabic-Indic digits first, so one number reader serves both digit sets.
    let cs: Vec<char> = text.chars().map(|c| match c {
        '\u{0660}'..='\u{0669}' => (b'0' + (c as u32 - 0x0660) as u8) as char,
        '\u{06F0}'..='\u{06F9}' => (b'0' + (c as u32 - 0x06F0) as u8) as char,
        _ => c,
    }).collect();
    let mut c = Cursor { cs: &cs, i: 0 };
    let mut out = String::with_capacity(text.len() * 2);
    while c.i < cs.len() {
        let ch = cs[c.i];
        let prev_alnum = c.i > 0 && (is_latin(cs[c.i - 1]) || cs[c.i - 1].is_ascii_digit());
        if (ch.is_ascii_digit() || ch == '+') && !prev_alnum {
            if let Some((words, end)) = number(&c) {
                out.push_str(&words);
                c.i = end;
                continue;
            }
        }
        if is_latin(ch) || ch.is_ascii_digit() {
            if let Some((run, end)) = latin_run(&c) {
                let key = fold_latin(&run);
                let after = c.skip_spaces(end);
                let next_is_latin = c.cs.get(after).map_or(false, |n| is_latin(*n));
                // A French article is glued to the loan word after it: "la gare" is "لاگار".
                if let Some(article) = lookup(ARTICLES, &key).filter(|_| next_is_latin && after > end) {
                    out.push_str(article);
                    c.i = after;
                } else {
                    out.push_str(&say_latin(&run));
                    c.i = end;
                }
                continue;
            }
        }
        if is_arabic(ch) && !(c.i > 0 && is_arabic(cs[c.i - 1])) {
            if let Some((short, long)) = ARABIC_ABBREVIATIONS.iter().find(|(s, _)| c.word_at(c.i, s).is_some()) {
                out.push_str(long);
                c.i += short.chars().count();
                continue;
            }
        }
        // Symbols on their own.
        match ch {
            '&' => out.push_str(" و "),
            '=' => out.push_str(" كيساوي "),
            '@' => out.push_str(" أروباز "),
            _ => out.push(ch),
        }
        c.i += 1;
    }
    let _ = c.peek(0);
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classifies() {
        assert_eq!(classify("دابا غادي نمشي للسوق"), Script::Arabic);
        assert_eq!(classify("غادي نمشي ل la gare باش ناخد le train"), Script::Arabic);
        assert_eq!(classify("Salam, kif dayr? Wach nta bikhir?"), Script::Arabizi);
        assert_eq!(classify("3lach ma jitich? 7na tsennak bzzaf."), Script::Arabizi);
        assert_eq!(classify("Bonjour, voici le résumé de vos messages."), Script::Latin);
        assert_eq!(classify("Here is the summary of your day."), Script::Latin);
        assert_eq!(classify("123 !"), Script::Empty);
    }

    #[test]
    fn numbers_in_sentences() {
        assert_eq!(prepare("عندي 3 ديال الكتب و 15 ديال الدفاتر."), "عندي تلاتة ديال الكتب و خمسطاش ديال الدفاتر.");
        assert_eq!(prepare("هاد العمارة فيها 27 طابق و 148 دار."), "هاد العمارة فيها سبعة وعشرين طابق و مية وتمنية وربعين دار.");
        assert_eq!(prepare("عندي ٣ ولاد و ٢ بنات."), "عندي تلاتة ولاد و جوج بنات.");
        assert_eq!(prepare("الرقم ديالي هو 0612345678."), "الرقم ديالي هو صفر ستة، طناش، ربعة وتلاتين، ستة وخمسين، تمنية وسبعين.");
        assert_eq!(prepare("عيط ل +212 6 12 34 56 78 دابا"), "عيط ل صفر ستة، طناش، ربعة وتلاتين، ستة وخمسين، تمنية وسبعين دابا");
        assert_eq!(prepare("الكود هو 004512"), "الكود هو صفر صفر ربعة خمسة واحد جوج");
    }

    #[test]
    fn times_dates_money_units() {
        assert_eq!(prepare("الموعد نهار 14 مارس 2026 مع 9:30 ديال الصباح."),
                   "الموعد نهار ربعطاش مارس ألفين وستة وعشرين مع التسعود ونص ديال الصباح.");
        assert_eq!(prepare("القطار كيخرج مع 18:45 وكيوصل مع 21:10."), "القطار كيخرج مع السبعة قل ربع وكيوصل مع التسعود وقسمين.");
        assert_eq!(prepare("نتلاقاو 18h"), "نتلاقاو الستة");
        assert_eq!(prepare("نهار 14/03/2026"), "نهار ربعطاش مارس ألفين وستة وعشرين");
        assert_eq!(prepare("الثمن هو 250 درهم، يعني 5000 ريال."), "الثمن هو ميتين وخمسين درهم، يعني خمس آلاف ريال.");
        assert_eq!(prepare("خلصت 49.90 DH فالحانوت و 1200 MAD فالكرا."),
                   "خلصت تسعود وربعين درهم وتسعين سنتيم فالحانوت و ألف وميتين درهم فالكرا.");
        assert_eq!(prepare("التخفيض واصل ل 20% هاد السيمانة."), "التخفيض واصل ل عشرين فالمية هاد السيمانة.");
        assert_eq!(prepare("الحرارة اليوم 32°C، و الريح 15 km/h."), "الحرارة اليوم تنين وتلاتين درجة، و الريح خمسطاش كيلومتر فالساعة.");
        assert_eq!(prepare("3.5 kg"), "تلاتة فاصلة خمسة كيلو");
        assert_eq!(prepare("خبز، حليب، إلخ."), "خبز، حليب، إلى آخره.");
    }

    #[test]
    fn french_words_and_arabizi() {
        assert_eq!(prepare("غادي نمشي ل la gare باش ناخد le train ديال الجوج."), "غادي نمشي ل لاگار باش ناخد لوتران ديال الجوج.");
        assert_eq!(prepare("عندي rendez-vous مع الطبيب، ومن بعد غادي ندوز ل la pharmacie."),
                   "عندي رونديڤو مع الطبيب، ومن بعد غادي ندوز ل لافارماسي.");
        assert_eq!(prepare("Salam, kif dayr? Wach nta bikhir?"), "سلام, كيف داير? واش نتا بيخير?");
        assert_eq!(prepare("3lach ma jitich? 7na tsennak bzzaf."), "علاش ما جيتيش? حنا تسناك بزاف.");
        assert_eq!(prepare("9oli lih ghadi nji m3a 5 dyal l3chiya."), "قولي ليه غادي نجي مع خمسة ديال العشية.");
        // Arabic text without anything to rewrite is returned unchanged.
        let plain = "ما بغيتش نمشي، وما عنديش الوقت.";
        assert_eq!(prepare(plain), plain);
    }
}
