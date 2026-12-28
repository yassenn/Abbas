//! Vector index: embeddings quantised to one byte per dimension, searched exactly.
//!
//! [`Embedder`] is the seam for a real multilingual embedding model. Until one ships,
//! [`HashEmbedder`] gives a model-free vector: hashed character trigrams, whole words and
//! consonant skeletons. It catches spelling variants, word forms and the same name in
//! Arabic and Latin letters; it does not understand meaning.

use crate::normalize::{fnv1a, skeleton, strip_article, words};
use std::cmp::Reverse;
use std::collections::BinaryHeap;

pub trait Embedder {
    fn dim(&self) -> usize;
    /// A unit-length vector of [`Embedder::dim`] numbers.
    fn embed(&self, text: &str) -> Vec<f32>;
}

pub struct HashEmbedder {
    pub dim: usize,
}

impl Default for HashEmbedder {
    fn default() -> Self { HashEmbedder { dim: 256 } }
}

impl HashEmbedder {
    fn add(&self, v: &mut [f32], feature: &str, weight: f32) {
        let h = fnv1a(feature.as_bytes());
        let sign = if h >> 63 == 0 { 1.0 } else { -1.0 };
        v[(h % self.dim as u64) as usize] += sign * weight;
    }
}

impl Embedder for HashEmbedder {
    fn dim(&self) -> usize { self.dim }

    fn embed(&self, text: &str) -> Vec<f32> {
        let mut v = vec![0f32; self.dim];
        for w in words(text) {
            let w = strip_article(&w);
            self.add(&mut v, &format!("w:{w}"), 1.0);
            let sk = skeleton(w);
            if sk.len() >= 3 {
                self.add(&mut v, &format!("k:{sk}"), 1.0);
            }
            let padded: Vec<char> = std::iter::once('^').chain(w.chars()).chain(std::iter::once('$')).collect();
            for tri in padded.windows(3) {
                self.add(&mut v, &tri.iter().collect::<String>(), 0.5);
            }
        }
        let norm = v.iter().map(|x| x * x).sum::<f32>().sqrt();
        if norm > 0.0 {
            v.iter_mut().for_each(|x| *x /= norm);
        }
        v
    }
}

pub fn quantize(v: &[f32]) -> Vec<i8> {
    v.iter().map(|x| (x * 127.0).round().clamp(-127.0, 127.0) as i8).collect()
}

/// Exact search over byte-quantised vectors. At phone scale (tens of thousands of items,
/// one byte per dimension) a full scan is a few milliseconds and needs no index build,
/// no tuning and no extra file; an approximate index only pays off far beyond that.
pub struct FlatIndex {
    dim: usize,
    data: Vec<i8>,
}

impl FlatIndex {
    pub fn new(dim: usize) -> Self { FlatIndex { dim, data: Vec::new() } }
    pub fn len(&self) -> usize { self.data.len() / self.dim }
    pub fn is_empty(&self) -> bool { self.data.is_empty() }
    pub fn bytes(&self) -> usize { self.data.len() }

    pub fn add(&mut self, v: &[f32]) -> u32 {
        assert_eq!(v.len(), self.dim, "vector has the wrong dimension");
        self.data.extend(quantize(v));
        (self.len() - 1) as u32
    }

    /// Best `k` documents passing `keep` with cosine similarity of at least `min_sim`.
    pub fn search(&self, query: &[f32], k: usize, min_sim: f32, keep: impl Fn(u32) -> bool) -> Vec<(u32, f32)> {
        if k == 0 || query.len() != self.dim {
            return Vec::new();
        }
        let q = quantize(query);
        let floor = (min_sim * 127.0 * 127.0) as i32;
        let mut heap: BinaryHeap<Reverse<(i32, u32)>> = BinaryHeap::with_capacity(k + 1);
        for (doc, row) in self.data.chunks_exact(self.dim).enumerate() {
            let doc = doc as u32;
            if !keep(doc) {
                continue;
            }
            let dot: i32 = row.iter().zip(&q).map(|(a, b)| *a as i32 * *b as i32).sum();
            if dot < floor {
                continue;
            }
            if heap.len() < k {
                heap.push(Reverse((dot, doc)));
            } else if dot > heap.peek().unwrap().0 .0 {
                heap.pop();
                heap.push(Reverse((dot, doc)));
            }
        }
        let mut out: Vec<(u32, f32)> = heap.into_iter().map(|Reverse((d, doc))| (doc, d as f32 / (127.0 * 127.0))).collect();
        out.sort_by(|a, b| b.1.partial_cmp(&a.1).unwrap_or(std::cmp::Ordering::Equal).then(b.0.cmp(&a.0)));
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cos(a: &[f32], b: &[f32]) -> f32 { a.iter().zip(b).map(|(x, y)| x * y).sum() }

    #[test]
    fn embeds_variants_close_and_unrelated_far() {
        let e = HashEmbedder::default();
        let base = e.embed("facture électricité");
        assert!(cos(&base, &e.embed("factures electricite")) > 0.6);
        assert!(cos(&base, &e.embed("walk the dog tomorrow")) < 0.2);
        // The same name in two scripts shares its skeleton feature.
        assert!(cos(&e.embed("يوسف"), &e.embed("Youssef")) > 0.15);
        assert!((cos(&base, &base) - 1.0).abs() < 1e-4);
        assert_eq!(e.embed("").iter().filter(|x| **x != 0.0).count(), 0);
    }

    #[test]
    fn flat_index_finds_nearest_with_filter_and_floor() {
        let e = HashEmbedder::default();
        let mut ix = FlatIndex::new(e.dim());
        for t in ["invoice for electricity", "electricity invoices of march", "football match tonight", "invoice for electricity"] {
            ix.add(&e.embed(t));
        }
        let q = e.embed("electricity invoice");
        let r = ix.search(&q, 2, 0.2, |_| true);
        assert_eq!(r.len(), 2);
        assert!(r.iter().all(|(d, _)| *d != 2));
        assert!(r[0].1 >= r[1].1);
        let r = ix.search(&q, 10, 0.2, |d| d != 0 && d != 3);
        assert_eq!(r.iter().map(|x| x.0).collect::<Vec<_>>(), vec![1]);
        assert!(ix.search(&q, 10, 0.99, |_| true).is_empty());
        assert_eq!(ix.bytes(), 4 * 256);
    }
}
