//! Entity layer: one person across SMS, calls, email, notifications and contacts.
//!
//! Phone numbers and email addresses are strong keys: two records sharing one are the
//! same person. A name is a weak key: a name on its own joins an existing person only
//! when exactly one person carries it, and never merges two people.

use crate::normalize::{fold, skeleton, strip_article, words};
use std::collections::HashMap;

/// Last nine digits, so `0612345678`, `+212612345678` and `00212 6 12 34 56 78` agree.
/// Short codes (under seven digits) keep all their digits.
pub fn phone_key(raw: &str) -> Option<String> {
    let digits: String = fold(raw).chars().filter(|c| c.is_ascii_digit()).collect();
    if digits.is_empty() || raw.chars().any(|c| c.is_alphabetic()) {
        return None;
    }
    if digits.len() < 7 {
        return Some(format!("short:{digits}"));
    }
    Some(digits[digits.len().saturating_sub(9)..].to_string())
}

pub fn email_key(raw: &str) -> Option<String> {
    let e = raw.trim().to_lowercase();
    let (local, domain) = e.split_once('@')?;
    (!local.is_empty() && domain.contains('.') && !e.contains(' ')).then_some(e)
}

/// Folded name words without articles ("Dr. Youssef El Alami" and "يوسف العلمي" stay
/// different here; [`skeleton`] bridges the scripts).
pub fn name_words(name: &str) -> Vec<String> {
    words(name).into_iter().map(|w| strip_article(&w).to_string())
        .filter(|w| w.chars().count() > 1 && !TITLES.contains(&w.as_str())).collect()
}

const TITLES: &[&str] = &["dr", "mr", "mme", "mrs", "ms", "prof", "si", "sidi", "lalla", "haj", "hajja",
    "el", "al", "ben", "bent", "سي", "حاج", "حاجه", "دكتور", "استاذ", "بن"];

fn name_key(name: &str) -> Option<String> {
    let mut w = name_words(name);
    if w.is_empty() {
        return None;
    }
    w.sort();
    Some(w.join(" "))
}

/// The name as sorted consonant skeletons, for linking a name across scripts. Only for
/// names with enough consonants to be distinctive.
fn name_skeleton_key(name: &str) -> Option<String> {
    let mut w: Vec<String> = name_words(name).iter().map(|w| skeleton(w)).filter(|s| !s.is_empty()).collect();
    w.sort();
    let key = w.join(" ");
    (key.chars().filter(|c| *c != ' ').count() >= 4).then(|| format!("~{key}"))
}

#[derive(Clone, Debug, Default)]
pub struct Person {
    pub names: Vec<String>,
    pub phones: Vec<String>,
    pub emails: Vec<String>,
}

#[derive(Default)]
pub struct PersonResolver {
    parent: Vec<u32>,
    people: Vec<Person>,
    strong: HashMap<String, u32>,
    by_name: HashMap<String, Vec<u32>>,
    /// Folded name word or skeleton -> people carrying it.
    by_word: HashMap<String, Vec<u32>>,
}

impl PersonResolver {
    pub fn new() -> Self { Self::default() }

    pub fn len(&self) -> usize {
        (0..self.parent.len() as u32).filter(|i| self.parent[*i as usize] == *i).count()
    }
    pub fn is_empty(&self) -> bool { self.parent.is_empty() }

    /// The current id of a person, following merges.
    pub fn find(&self, mut id: u32) -> u32 {
        while self.parent[id as usize] != id {
            id = self.parent[id as usize];
        }
        id
    }

    pub fn person(&self, id: u32) -> &Person { &self.people[self.find(id) as usize] }

    fn create(&mut self) -> u32 {
        let id = self.parent.len() as u32;
        self.parent.push(id);
        self.people.push(Person::default());
        id
    }

    fn merge(&mut self, a: u32, b: u32) -> u32 {
        let (a, b) = (self.find(a), self.find(b));
        if a == b {
            return a;
        }
        let (keep, gone) = if a < b { (a, b) } else { (b, a) };
        self.parent[gone as usize] = keep;
        let moved = std::mem::take(&mut self.people[gone as usize]);
        let p = &mut self.people[keep as usize];
        for (dst, src) in [(&mut p.names, moved.names), (&mut p.phones, moved.phones), (&mut p.emails, moved.emails)] {
            for v in src {
                if !dst.contains(&v) {
                    dst.push(v);
                }
            }
        }
        keep
    }

    /// Records that `name` and `address` were seen together and returns the person.
    /// `None` when there is nothing to identify anyone by.
    pub fn observe(&mut self, name: Option<&str>, address: Option<&str>) -> Option<u32> {
        let addr = address.unwrap_or("").trim();
        let strong = email_key(addr).map(|e| (format!("e:{e}"), true))
            .or_else(|| phone_key(addr).map(|p| (format!("p:{p}"), false)));
        // A "name" that is really a number or an address is a strong key, not a name.
        let name = name.map(str::trim).filter(|n| !n.is_empty());
        let (name, strong) = match (name, strong) {
            (Some(n), None) if email_key(n).is_some() => (None, email_key(n).map(|e| (format!("e:{e}"), true))),
            (Some(n), None) if phone_key(n).is_some() => (None, phone_key(n).map(|p| (format!("p:{p}"), false))),
            (n, s) => (n.filter(|n| phone_key(n).is_none()), s),
        };
        let nkey = name.and_then(name_key);
        let skey = name.and_then(name_skeleton_key);
        let known = |me: &Self| nkey.as_ref().and_then(|k| me.unique_by_name(k))
            .or_else(|| skey.as_ref().and_then(|k| me.unique_by_name(k)));
        let id = match (&strong, &nkey) {
            (Some((key, _)), _) => match self.strong.get(key).copied() {
                Some(id) => self.find(id),
                None => {
                    // A known name with no strong key yet adopts this one, when unambiguous.
                    let adopt = known(self)
                        .filter(|id| { let p = self.person(*id); p.phones.is_empty() && p.emails.is_empty() });
                    let id = adopt.unwrap_or_else(|| self.create());
                    self.strong.insert(key.clone(), id);
                    id
                }
            },
            (None, Some(_)) => match known(self) {
                Some(id) => id,
                None => self.create(),
            },
            (None, None) => return None,
        };
        if let Some((key, is_email)) = strong {
            let value = key[2..].to_string();
            let p = &mut self.people[id as usize];
            let list = if is_email { &mut p.emails } else { &mut p.phones };
            if !list.contains(&value) {
                list.push(value);
            }
        }
        if let (Some(n), Some(k)) = (name, nkey) {
            let p = &mut self.people[id as usize];
            if !p.names.iter().any(|x| x == n) {
                p.names.push(n.to_string());
            }
            for key in [Some(k), skey].into_iter().flatten() {
                let ids = self.by_name.entry(key).or_default();
                if !ids.contains(&id) {
                    ids.push(id);
                }
            }
            for w in name_words(n) {
                let sk = skeleton(&w);
                for key in [Some(w), (sk.len() >= 3).then(|| format!("~{sk}"))].into_iter().flatten() {
                    let ids = self.by_word.entry(key).or_default();
                    if !ids.contains(&id) {
                        ids.push(id);
                    }
                }
            }
        }
        Some(id)
    }

    /// Links two addresses known to belong to one person (a contact card with several).
    pub fn link(&mut self, a: u32, b: u32) -> u32 { self.merge(a, b) }

    fn unique_by_name(&self, key: &str) -> Option<u32> {
        let mut ids: Vec<u32> = self.by_name.get(key)?.iter().map(|i| self.find(*i)).collect();
        ids.sort_unstable();
        ids.dedup();
        (ids.len() == 1).then(|| ids[0])
    }

    /// People named in `text`. A name word must match a whole word of the text (never a
    /// substring), either exactly or, across scripts, by consonant skeleton.
    pub fn mentions(&self, text: &str) -> Vec<u32> {
        let mut out: Vec<u32> = Vec::new();
        for w in words(text) {
            let w = strip_article(&w).to_string();
            let sk = skeleton(&w);
            let exact = self.by_word.get(&w);
            let fuzzy = if exact.is_none() && sk.len() >= 3 { self.by_word.get(&format!("~{sk}")) } else { None };
            for id in exact.into_iter().chain(fuzzy).flatten() {
                let id = self.find(*id);
                if !out.contains(&id) {
                    out.push(id);
                }
            }
        }
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn phone_and_email_keys() {
        assert_eq!(phone_key("0612345678"), phone_key("+212 612-345-678"));
        assert_eq!(phone_key("00212612345678").as_deref(), Some("612345678"));
        assert_eq!(phone_key("2500").as_deref(), Some("short:2500"));
        assert_eq!(phone_key("CIH BANK"), None);
        assert_eq!(email_key(" Fatima@Example.com ").as_deref(), Some("fatima@example.com"));
        assert_eq!(email_key("not an email"), None);
    }

    #[test]
    fn links_one_person_across_sources() {
        let mut r = PersonResolver::new();
        let contact = r.observe(Some("Youssef Alami"), Some("+212612345678")).unwrap();
        let sms = r.observe(None, Some("0612345678")).unwrap();
        let call = r.observe(Some("يوسف العلمي"), Some("00212612345678")).unwrap();
        let notif = r.observe(Some("Youssef Alami"), None).unwrap();
        assert!(contact == sms && sms == call && call == notif);
        assert_eq!(r.len(), 1);
        assert_eq!(r.person(contact).names.len(), 2);
    }

    #[test]
    fn a_name_alone_never_merges_two_people() {
        let mut r = PersonResolver::new();
        let a = r.observe(Some("Sara"), Some("0611111111")).unwrap();
        let b = r.observe(Some("Sara"), Some("0622222222")).unwrap();
        assert_ne!(a, b);
        let c = r.observe(Some("Sara"), None).unwrap();
        assert!(c != a && c != b, "ambiguous name must not pick one of them");
        assert_eq!(r.len(), 3);
    }

    #[test]
    fn name_first_then_number_is_adopted() {
        let mut r = PersonResolver::new();
        let n = r.observe(Some("Karim Bennani"), None).unwrap();
        let p = r.observe(Some("Karim Bennani"), Some("0661223344")).unwrap();
        assert_eq!(n, p);
        let e = r.observe(None, Some("karim@example.com")).unwrap();
        assert_ne!(e, p);
        let merged = r.link(p, e);
        assert_eq!((r.find(e), r.find(p)), (merged, merged));
        assert_eq!(r.person(e).emails, vec!["karim@example.com"]);
    }

    #[test]
    fn mentions_match_whole_words_and_across_scripts() {
        let mut r = PersonResolver::new();
        let y = r.observe(Some("Youssef Alami"), Some("0612345678")).unwrap();
        let s = r.observe(Some("Said Idrissi"), Some("0633333333")).unwrap();
        let ann = r.observe(Some("Ann"), Some("0644444444")).unwrap();
        assert_eq!(r.mentions("Did Youssef text me?"), vec![y]);
        assert_eq!(r.mentions("واش يوسف صيفط ليا شي ميساج"), vec![y]);
        assert_eq!(r.mentions("wach youssef 3iyet"), vec![y]);
        assert_eq!(r.mentions("what did Said say"), vec![s]);
        // Two consonants ("sd") are too few to match a name across scripts.
        assert!(r.mentions("ماذا قال سعيد").is_empty());
        // Substrings are not mentions: "Anniversary" and "announce" do not name Ann.
        assert!(r.mentions("Anniversary plans to announce").is_empty());
        assert_eq!(r.mentions("ask Ann"), vec![ann]);
    }
}
