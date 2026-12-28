//! Keyword index: an inverted index with BM25 scoring.

use crate::normalize::index_terms as tokens;
use std::collections::HashMap;

const K1: f32 = 1.2;
const B: f32 = 0.75;

#[derive(Default)]
pub struct KeywordIndex {
    postings: HashMap<String, Vec<(u32, u16)>>,
    doc_len: Vec<u32>,
    total_len: u64,
    live_docs: u32,
}

impl KeywordIndex {
    pub fn new() -> Self { Self::default() }

    /// Adds the next document; ids are dense and returned in order.
    pub fn add(&mut self, text: &str) -> u32 {
        let id = self.doc_len.len() as u32;
        let toks = tokens(text);
        let mut tf: HashMap<&str, u16> = HashMap::new();
        for t in &toks {
            let e = tf.entry(t.as_str()).or_insert(0);
            *e = e.saturating_add(1);
        }
        for (t, n) in tf {
            self.postings.entry(t.to_string()).or_default().push((id, n));
        }
        self.doc_len.push(toks.len() as u32);
        self.total_len += toks.len() as u64;
        self.live_docs += 1;
        id
    }

    /// Takes a document out of the statistics. Its postings stay and are skipped by the
    /// caller's filter; a rebuild reclaims the space.
    pub fn retire(&mut self, id: u32) {
        self.total_len -= self.doc_len[id as usize] as u64;
        self.doc_len[id as usize] = 0;
        self.live_docs = self.live_docs.saturating_sub(1);
    }

    pub fn len(&self) -> usize { self.doc_len.len() }
    pub fn is_empty(&self) -> bool { self.doc_len.is_empty() }

    /// Best `k` documents that pass `keep`, as `(doc, score)`, best first.
    pub fn search(&self, query: &str, k: usize, keep: impl Fn(u32) -> bool) -> Vec<(u32, f32)> {
        let mut terms = tokens(query);
        terms.sort();
        terms.dedup();
        if terms.is_empty() || self.live_docs == 0 || k == 0 {
            return Vec::new();
        }
        let avg = (self.total_len as f32 / self.live_docs as f32).max(1.0);
        let n = self.live_docs as f32;
        let mut scores: HashMap<u32, f32> = HashMap::new();
        for t in &terms {
            let Some(list) = self.postings.get(t) else { continue };
            let df = list.len() as f32;
            let idf = (1.0 + (n - df + 0.5).max(0.0) / (df + 0.5)).ln();
            for (doc, tf) in list {
                if !keep(*doc) {
                    continue;
                }
                let tf = *tf as f32;
                let len = self.doc_len[*doc as usize] as f32;
                *scores.entry(*doc).or_insert(0.0) += idf * tf * (K1 + 1.0) / (tf + K1 * (1.0 - B + B * len / avg));
            }
        }
        let mut out: Vec<(u32, f32)> = scores.into_iter().collect();
        out.sort_by(|a, b| b.1.partial_cmp(&a.1).unwrap_or(std::cmp::Ordering::Equal).then(b.0.cmp(&a.0)));
        out.truncate(k);
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ranks_rare_terms_higher_and_respects_filter() {
        let mut ix = KeywordIndex::new();
        ix.add("pay the rent before friday");
        ix.add("the rent is due, pay the rent now");
        ix.add("walk the dog");
        ix.add("الفاتورة ديال الكرا");
        let r = ix.search("rent", 10, |_| true);
        assert_eq!(r.iter().map(|x| x.0).collect::<Vec<_>>(), vec![1, 0]);
        assert_eq!(ix.search("rent", 10, |d| d != 1).len(), 1);
        assert_eq!(ix.search("فاتورة", 10, |_| true)[0].0, 3);
        assert!(ix.search("the of", 10, |_| true).is_empty());
        ix.retire(1);
        assert_eq!(ix.search("rent", 10, |d| d != 1)[0].0, 0);
    }
}
