//! The unified item: one shape for everything the phone collects.

use crate::normalize::{fnv1a, is_arabic, words};

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub enum Source {
    Sms, Call, Notification, File, Usage, Calendar, Health, Location, Screen, Email, Import,
    Contact, Chat,
}

impl Source {
    pub const ALL: [Source; 13] = [
        Source::Sms, Source::Call, Source::Notification, Source::File, Source::Usage,
        Source::Calendar, Source::Health, Source::Location, Source::Screen, Source::Email,
        Source::Import, Source::Contact, Source::Chat,
    ];

    /// The name the Android app stores today (`PersonalSource`), so rows map one to one.
    pub fn name(self) -> &'static str {
        match self {
            Source::Sms => "SMS", Source::Call => "CALL", Source::Notification => "NOTIFICATION",
            Source::File => "FILE", Source::Usage => "USAGE", Source::Calendar => "CALENDAR",
            Source::Health => "HEALTH", Source::Location => "LOCATION", Source::Screen => "SCREEN",
            Source::Email => "EMAIL", Source::Import => "IMPORT", Source::Contact => "CONTACT",
            Source::Chat => "CHAT",
        }
    }

    pub fn parse(name: &str) -> Option<Source> {
        Source::ALL.into_iter().find(|s| s.name().eq_ignore_ascii_case(name.trim()))
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Direction { Incoming, Outgoing, Unknown }

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Lang { English, French, Arabic, Darija, Other }

/// What a collector hands over. Kept verbatim in the raw layer.
#[derive(Clone, Debug, PartialEq)]
pub struct RawRecord {
    pub source: Source,
    /// Stable id from the origin (SMS row id, notification key + post time, ...).
    pub source_key: String,
    pub ts_ms: i64,
    pub direction: Direction,
    /// Display name of the other party, when the origin gives one.
    pub sender: Option<String>,
    /// Phone number or email address of the other party.
    pub address: Option<String>,
    pub title: Option<String>,
    pub body: String,
    pub app: Option<String>,
    pub thread: Option<String>,
}

impl RawRecord {
    pub fn new(source: Source, source_key: &str, ts_ms: i64, body: &str) -> Self {
        RawRecord {
            source, source_key: source_key.to_string(), ts_ms, direction: Direction::Unknown,
            sender: None, address: None, title: None, body: body.to_string(), app: None, thread: None,
        }
    }
    pub fn from(mut self, sender: &str, address: &str) -> Self {
        if !sender.is_empty() { self.sender = Some(sender.to_string()); }
        if !address.is_empty() { self.address = Some(address.to_string()); }
        self
    }
    pub fn titled(mut self, title: &str) -> Self { self.title = Some(title.to_string()); self }
    pub fn dir(mut self, d: Direction) -> Self { self.direction = d; self }

    /// Content hash: a re-collected record with the same hash is a duplicate.
    pub fn content_hash(&self) -> u64 {
        let mut buf = String::new();
        for part in [self.source.name(), &self.source_key, self.sender.as_deref().unwrap_or(""),
                     self.address.as_deref().unwrap_or(""), self.title.as_deref().unwrap_or(""),
                     &self.body, self.app.as_deref().unwrap_or(""), self.thread.as_deref().unwrap_or("")] {
            buf.push_str(part);
            buf.push('\u{1f}');
        }
        fnv1a(buf.as_bytes()) ^ (self.ts_ms as u64).rotate_left(17)
    }
}

/// The cleaned item every reader works with.
#[derive(Clone, Debug, PartialEq)]
pub struct Item {
    pub id: u32,
    pub source: Source,
    pub source_key: String,
    pub ts_ms: i64,
    pub direction: Direction,
    /// Person id from the entity layer (pass through `PersonResolver::find`).
    pub person: Option<u32>,
    pub sender: Option<String>,
    pub title: Option<String>,
    pub body: String,
    pub app: Option<String>,
    pub thread: Option<String>,
    pub lang: Lang,
    pub hash: u64,
}

impl Item {
    /// The text that is indexed for search.
    pub fn search_text(&self) -> String {
        let mut t = String::new();
        for part in [self.sender.as_deref(), self.title.as_deref(), Some(self.body.as_str()), self.app.as_deref()].into_iter().flatten() {
            t.push_str(part);
            t.push('\n');
        }
        t
    }
}

const DARIJA_AR: &[&str] = &["واش", "بزاف", "دابا", "كيفاش", "غادي", "ماشي", "ديال", "ديالي", "شنو",
    "فين", "علاش", "هاد", "مزيان", "كاين", "بغيت", "شكون", "ليا", "شحال", "دير", "ندير", "عافاك"];
const DARIJA_LAT: &[&str] = &["wach", "bzaf", "bzzaf", "daba", "kifach", "ghadi", "machi", "dyal",
    "dyali", "chno", "chnou", "fin", "3lach", "had", "mzyan", "kayn", "bghit", "chkoun", "lia",
    "ch7al", "salam", "labas", "3ndi", "3afak", "lyoum", "lbare7", "wakha", "safi"];
const FRENCH: &[&str] = &["le", "la", "les", "des", "est", "que", "pour", "dans", "avec", "je", "mon",
    "une", "un", "et", "ce", "qui", "moi", "mes", "sur", "du", "ai", "pas", "vous", "bonjour"];
const ENGLISH: &[&str] = &["the", "is", "and", "what", "my", "to", "of", "in", "me", "did", "you",
    "for", "with", "have", "any", "this", "that", "from", "how", "hello"];

/// Cheap language guess from script and marker words. Good enough to route text to a
/// voice or a normaliser; not a classifier.
pub fn detect_lang(text: &str) -> Lang {
    let ws = words(text);
    if ws.is_empty() {
        return Lang::Other;
    }
    let arabic = text.chars().filter(|c| is_arabic(*c)).count();
    let latin = text.chars().filter(|c| c.is_ascii_alphabetic()).count();
    let count = |set: &[&str]| ws.iter().filter(|w| set.contains(&w.as_str())).count();
    if arabic > latin {
        return if count(DARIJA_AR) > 0 { Lang::Darija } else { Lang::Arabic };
    }
    if latin == 0 {
        return Lang::Other;
    }
    let digit_letters = ws.iter().filter(|w| {
        w.chars().any(|c| matches!(c, '3' | '7' | '9' | '5' | '2')) && w.chars().any(|c| c.is_ascii_alphabetic())
    }).count();
    let (dj, fr, en) = (count(DARIJA_LAT) + digit_letters, count(FRENCH), count(ENGLISH));
    if dj > 0 && dj >= fr && dj >= en {
        Lang::Darija
    } else if fr > en {
        Lang::French
    } else if en > 0 || fr == 0 {
        Lang::English
    } else {
        Lang::French
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn detects_languages() {
        assert_eq!(detect_lang("What did my brother say about the rent?"), Lang::English);
        assert_eq!(detect_lang("Est-ce que j'ai des messages pour moi ?"), Lang::French);
        assert_eq!(detect_lang("هل وصلتني رسائل من البنك اليوم؟"), Lang::Arabic);
        assert_eq!(detect_lang("واش جاوني شي ميساجات من البنك اليوم؟"), Lang::Darija);
        assert_eq!(detect_lang("wach Youssef sift lia chi message lbare7?"), Lang::Darija);
        assert_eq!(detect_lang("12345 !!"), Lang::Other);
    }

    #[test]
    fn hash_changes_with_content_only() {
        let a = RawRecord::new(Source::Sms, "sms:1", 10, "hello");
        assert_eq!(a.content_hash(), a.clone().content_hash());
        assert_ne!(a.content_hash(), RawRecord::new(Source::Sms, "sms:1", 10, "hello!").content_hash());
        assert_eq!(Source::parse("sms"), Some(Source::Sms));
        assert_eq!(Source::parse("nope"), None);
    }
}
