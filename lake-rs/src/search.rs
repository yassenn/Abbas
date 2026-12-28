//! Hybrid search: keyword and vector results fused, under time, person and source filters.

use crate::item::Source;
use crate::store::{Lake, DAY_MS};
use std::collections::HashMap;

#[derive(Clone, Debug)]
pub struct Query {
    /// Empty text means "newest first under the filters".
    pub text: String,
    pub since_ms: i64,
    pub until_ms: i64,
    pub persons: Vec<u32>,
    pub sources: Vec<Source>,
    pub k: usize,
    /// Reference time for the recency boost.
    pub now_ms: i64,
}

impl Query {
    pub fn new(text: &str, now_ms: i64) -> Self {
        Query { text: text.to_string(), since_ms: i64::MIN, until_ms: i64::MAX, persons: Vec::new(), sources: Vec::new(), k: 10, now_ms }
    }
    pub fn between(mut self, since_ms: i64, until_ms: i64) -> Self { self.since_ms = since_ms; self.until_ms = until_ms; self }
    pub fn person(mut self, id: u32) -> Self { self.persons.push(id); self }
    pub fn source(mut self, s: Source) -> Self { self.sources.push(s); self }
    pub fn top(mut self, k: usize) -> Self { self.k = k; self }
}

#[derive(Clone, Debug, PartialEq)]
pub struct Hit {
    pub item: u32,
    pub score: f32,
    /// 1-based rank in each list, when the item was in it.
    pub keyword_rank: Option<u32>,
    pub vector_rank: Option<u32>,
}

/// Reciprocal-rank-fusion constant: the usual 60 flattens the top of each list so that
/// neither list dominates.
const RRF_K: f32 = 60.0;
const POOL: usize = 100;
/// Vector hits below this similarity are dropped: with a hashing embedder they are noise.
const MIN_SIM: f32 = 0.22;
/// A hit found by vectors alone needs more: short texts collide in a small hashed space.
const VECTOR_ONLY_MIN_SIM: f32 = 0.35;
const RECENCY_WEIGHT: f32 = 0.25;
const HALF_LIFE_DAYS: f32 = 30.0;

impl Lake {
    pub fn search(&self, q: &Query) -> Vec<Hit> {
        let persons: Vec<u32> = q.persons.iter().map(|p| self.people.find(*p)).collect();
        let keep = |id: u32| -> bool {
            let Some(it) = self.item(id) else { return false };
            it.ts_ms >= q.since_ms && it.ts_ms <= q.until_ms
                && (q.sources.is_empty() || q.sources.contains(&it.source))
                && (persons.is_empty() || it.person.map_or(false, |p| persons.contains(&self.people.find(p))))
        };
        if q.text.trim().is_empty() {
            let mut ids: Vec<u32> = self.items().map(|i| i.id).filter(|id| keep(*id)).collect();
            ids.sort_by_key(|id| std::cmp::Reverse((self.item(*id).unwrap().ts_ms, *id)));
            ids.truncate(q.k);
            return ids.into_iter().map(|item| Hit { item, score: 0.0, keyword_rank: None, vector_rank: None }).collect();
        }
        let kw = self.keywords.search(&q.text, POOL, keep);
        let vec = self.vectors.search(&self.embedder.embed(&q.text), POOL, MIN_SIM, keep);
        let mut fused: HashMap<u32, Hit> = HashMap::new();
        for (rank, (id, _)) in kw.iter().enumerate() {
            let h = fused.entry(*id).or_insert(Hit { item: *id, score: 0.0, keyword_rank: None, vector_rank: None });
            h.keyword_rank = Some(rank as u32 + 1);
            h.score += 1.0 / (RRF_K + rank as f32 + 1.0);
        }
        for (rank, (id, sim)) in vec.iter().enumerate() {
            if *sim < VECTOR_ONLY_MIN_SIM && !fused.contains_key(id) {
                continue;
            }
            let h = fused.entry(*id).or_insert(Hit { item: *id, score: 0.0, keyword_rank: None, vector_rank: None });
            h.vector_rank = Some(rank as u32 + 1);
            h.score += 1.0 / (RRF_K + rank as f32 + 1.0);
        }
        let mut out: Vec<Hit> = fused.into_values().collect();
        for h in &mut out {
            let age_days = (q.now_ms.saturating_sub(self.item(h.item).unwrap().ts_ms)).max(0) as f32 / DAY_MS as f32;
            h.score *= 1.0 + RECENCY_WEIGHT * 0.5f32.powf(age_days / HALF_LIFE_DAYS);
        }
        out.sort_by(|a, b| b.score.partial_cmp(&a.score).unwrap_or(std::cmp::Ordering::Equal).then(b.item.cmp(&a.item)));
        out.truncate(q.k);
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::item::{Direction, RawRecord};

    const NOW: i64 = 100 * DAY_MS;

    fn lake() -> Lake {
        let mut lake = Lake::new(0);
        let r = |src, key: &str, day: i64, who: &str, addr: &str, body: &str| {
            RawRecord::new(src, key, day * DAY_MS, body).from(who, addr).dir(Direction::Incoming)
        };
        lake.ingest(vec![
            RawRecord::new(Source::Contact, "c1", 0, "").from("Youssef Alami", "0612345678"),
            RawRecord::new(Source::Contact, "c2", 0, "").from("Karim Bennani", "0661223344"),
            r(Source::Sms, "s1", 99, "", "+212612345678", "The rent is due on Friday"),
            r(Source::Sms, "s2", 60, "", "0661223344", "rent rent rent, did you pay the rent?"),
            r(Source::Email, "e1", 98, "CIH Bank", "info@cih.example.com", "Votre facture d'électricité est disponible"),
            r(Source::Notification, "n1", 99, "يوسف العلمي", "", "واش خلصتي الكرا ديال هاد الشهر؟"),
            r(Source::Sms, "s3", 99, "", "0612345678", "football tonight?"),
            r(Source::Call, "k1", 97, "", "0661223344", ""),
        ]);
        lake
    }

    fn keys(lake: &Lake, hits: &[Hit]) -> Vec<String> {
        hits.iter().map(|h| lake.item(h.item).unwrap().source_key.clone()).collect()
    }

    #[test]
    fn keyword_and_recency() {
        let lake = lake();
        let hits = lake.search(&Query::new("rent", NOW));
        assert_eq!(keys(&lake, &hits)[..2], ["s1".to_string(), "s2".to_string()][..], "recent short match first");
        assert!(hits[0].keyword_rank.is_some());
    }

    #[test]
    fn filters_by_person_time_and_source() {
        let lake = lake();
        let youssef = lake.people.mentions("Youssef")[0];
        let karim = lake.people.mentions("Karim")[0];
        assert_eq!(keys(&lake, &lake.search(&Query::new("rent", NOW).person(karim))), vec!["s2"]);
        assert_eq!(keys(&lake, &lake.search(&Query::new("rent", NOW).between(90 * DAY_MS, NOW))), vec!["s1"]);
        assert!(lake.search(&Query::new("rent", NOW).source(Source::Email)).is_empty());
        // No text: newest first under the filters; the person is linked across SMS and notification.
        let recent = lake.search(&Query::new("", NOW).person(youssef).between(1, NOW));
        assert_eq!(recent.len(), 3);
        assert!(keys(&lake, &recent).contains(&"n1".to_string()));
        assert_eq!(keys(&lake, &lake.search(&Query::new("", NOW).source(Source::Call))), vec!["k1"]);
    }

    #[test]
    fn finds_across_spellings_and_scripts() {
        let lake = lake();
        // Plural and missing accent.
        let hits = lake.search(&Query::new("factures electricite", NOW));
        assert_eq!(keys(&lake, &hits)[0], "e1");
        // Misspelled: found through the skeleton term and the character trigrams.
        let hits = lake.search(&Query::new("electrcite factur", NOW));
        assert_eq!(keys(&lake, &hits), vec!["e1"]);
        assert!(hits[0].vector_rank.is_some());
        // Arabic-script name in the item, Latin-script name in the question.
        let hits = lake.search(&Query::new("Youssef", NOW).source(Source::Notification));
        assert_eq!(keys(&lake, &hits), vec!["n1"]);
        assert!(hits[0].keyword_rank.is_some());
        assert!(lake.search(&Query::new("zzzz qqqq", NOW)).is_empty());
    }

    #[test]
    fn retired_versions_never_come_back() {
        let mut lake = lake();
        lake.ingest(vec![RawRecord::new(Source::Sms, "s3", 99 * DAY_MS, "tennis tonight?").from("", "0612345678")]);
        assert!(lake.search(&Query::new("football", NOW)).is_empty());
        assert_eq!(keys(&lake, &lake.search(&Query::new("tennis", NOW))), vec!["s3"]);
    }
}
