//! The layered store: raw records, cleaned items, serving rollups and both indexes.
//!
//! This is the in-memory engine. It holds no file handle; the host persists the layers
//! in the encrypted database described in [`crate::schema`] and rebuilds the engine from
//! the item layer at start (indexes are derived data and can always be rebuilt).

use crate::entity::PersonResolver;
use crate::item::{detect_lang, Direction, Item, RawRecord, Source};
use crate::keyword::KeywordIndex;
use crate::vector::{Embedder, FlatIndex, HashEmbedder};
use std::collections::{BTreeMap, HashMap};

pub const DAY_MS: i64 = 86_400_000;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct DayCount { pub total: u32, pub incoming: u32, pub outgoing: u32 }

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct IngestReport { pub raw_appended: u32, pub items_new: u32, pub items_updated: u32, pub duplicates: u32 }

pub struct Lake {
    utc_offset_ms: i64,
    /// Raw layer: every distinct version of every record, in arrival order.
    raw: Vec<RawRecord>,
    /// Item layer. An updated item leaves its old version behind as not live.
    items: Vec<Item>,
    live: Vec<bool>,
    by_key: HashMap<String, u32>,
    watermarks: HashMap<Source, i64>,
    /// Serving layer.
    by_day: BTreeMap<(i64, Source), DayCount>,
    by_person_day: BTreeMap<(i64, u32), u32>,
    pub people: PersonResolver,
    pub(crate) keywords: KeywordIndex,
    pub(crate) vectors: FlatIndex,
    pub(crate) embedder: Box<dyn Embedder>,
}

impl Lake {
    pub fn new(utc_offset_ms: i64) -> Self { Self::with_embedder(utc_offset_ms, Box::new(HashEmbedder::default())) }

    pub fn with_embedder(utc_offset_ms: i64, embedder: Box<dyn Embedder>) -> Self {
        Lake {
            utc_offset_ms, raw: Vec::new(), items: Vec::new(), live: Vec::new(), by_key: HashMap::new(),
            watermarks: HashMap::new(), by_day: BTreeMap::new(), by_person_day: BTreeMap::new(),
            people: PersonResolver::new(), keywords: KeywordIndex::new(),
            vectors: FlatIndex::new(embedder.dim()), embedder,
        }
    }

    pub fn day_of(&self, ts_ms: i64) -> i64 { (ts_ms + self.utc_offset_ms).div_euclid(DAY_MS) }
    pub fn raw_len(&self) -> usize { self.raw.len() }
    pub fn len(&self) -> usize { self.by_key.len() }
    pub fn is_empty(&self) -> bool { self.by_key.is_empty() }
    pub fn item(&self, id: u32) -> Option<&Item> { self.items.get(id as usize).filter(|_| self.live[id as usize]) }
    pub fn is_live(&self, id: u32) -> bool { self.live.get(id as usize).copied().unwrap_or(false) }
    pub fn items(&self) -> impl Iterator<Item = &Item> { self.items.iter().filter(|i| self.live[i.id as usize]) }

    /// Newest timestamp ingested for a source: a collector asks for this and reads only
    /// what is newer, which keeps every later ingestion incremental.
    pub fn watermark(&self, source: Source) -> Option<i64> { self.watermarks.get(&source).copied() }

    /// Ingests a batch. Re-sending a record changes nothing; a record whose content
    /// changed under the same origin key replaces the item and keeps both raw versions.
    pub fn ingest(&mut self, batch: impl IntoIterator<Item = RawRecord>) -> IngestReport {
        let mut rep = IngestReport::default();
        for rec in batch {
            let hash = rec.content_hash();
            let existing = self.by_key.get(&rec.source_key).copied();
            if let Some(old) = existing {
                if self.items[old as usize].hash == hash {
                    rep.duplicates += 1;
                    continue;
                }
                self.retire(old);
                rep.items_updated += 1;
            } else {
                rep.items_new += 1;
            }
            let person = self.people.observe(rec.sender.as_deref(), rec.address.as_deref());
            let id = self.items.len() as u32;
            let item = Item {
                id, source: rec.source, source_key: rec.source_key.clone(), ts_ms: rec.ts_ms,
                direction: rec.direction, person, sender: rec.sender.clone(), title: rec.title.clone(),
                body: rec.body.clone(), app: rec.app.clone(), thread: rec.thread.clone(),
                lang: detect_lang(&rec.body), hash,
            };
            let text = item.search_text();
            let kid = self.keywords.add(&text);
            let vid = self.vectors.add(&self.embedder.embed(&text));
            debug_assert!(kid == id && vid == id);
            self.count(&item, 1);
            let mark = self.watermarks.entry(rec.source).or_insert(i64::MIN);
            *mark = (*mark).max(rec.ts_ms);
            self.by_key.insert(rec.source_key.clone(), id);
            self.items.push(item);
            self.live.push(true);
            self.raw.push(rec);
            rep.raw_appended += 1;
        }
        rep
    }

    fn retire(&mut self, id: u32) {
        let item = self.items[id as usize].clone();
        self.count(&item, -1);
        self.live[id as usize] = false;
        self.keywords.retire(id);
    }

    fn count(&mut self, item: &Item, delta: i32) {
        let day = self.day_of(item.ts_ms);
        let bump = |v: &mut u32| *v = (*v as i64 + delta as i64).max(0) as u32;
        let c = self.by_day.entry((day, item.source)).or_default();
        bump(&mut c.total);
        match item.direction {
            Direction::Incoming => bump(&mut c.incoming),
            Direction::Outgoing => bump(&mut c.outgoing),
            Direction::Unknown => {}
        }
        if let Some(p) = item.person {
            bump(self.by_person_day.entry((day, p)).or_default());
        }
    }

    /// Items per day for one source (or all), over an inclusive time range. Answers
    /// "how many calls this week" without touching a single item.
    pub fn day_counts(&self, since_ms: i64, until_ms: i64, source: Option<Source>) -> Vec<(i64, DayCount)> {
        let (from, to) = (self.day_of(since_ms), self.day_of(until_ms));
        let mut out: BTreeMap<i64, DayCount> = BTreeMap::new();
        for ((day, src), c) in self.by_day.range((from, Source::Sms)..=(to, Source::Chat)) {
            if source.map_or(true, |s| s == *src) && c.total > 0 {
                let e = out.entry(*day).or_default();
                e.total += c.total;
                e.incoming += c.incoming;
                e.outgoing += c.outgoing;
            }
        }
        out.into_iter().collect()
    }

    /// The people with the most items in a time range, as `(person, count)`.
    pub fn top_people(&self, since_ms: i64, until_ms: i64, n: usize) -> Vec<(u32, u32)> {
        let (from, to) = (self.day_of(since_ms), self.day_of(until_ms));
        let mut totals: HashMap<u32, u32> = HashMap::new();
        for ((_, p), c) in self.by_person_day.range((from, 0)..=(to, u32::MAX)) {
            *totals.entry(self.people.find(*p)).or_default() += c;
        }
        let mut out: Vec<(u32, u32)> = totals.into_iter().filter(|x| x.1 > 0).collect();
        out.sort_by(|a, b| b.1.cmp(&a.1).then(a.0.cmp(&b.0)));
        out.truncate(n);
        out
    }

    /// Rough memory held by the two indexes' fixed parts, for the size budget.
    pub fn vector_bytes(&self) -> usize { self.vectors.bytes() }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sms(key: &str, ts: i64, who: &str, num: &str, body: &str) -> RawRecord {
        RawRecord::new(Source::Sms, key, ts, body).from(who, num).dir(Direction::Incoming)
    }

    #[test]
    fn ingest_is_idempotent_and_keeps_changed_versions() {
        let mut lake = Lake::new(0);
        let batch = vec![sms("sms:1", 1000, "Ann", "0611111111", "hello"), sms("sms:2", 2000, "Ann", "0611111111", "rent due")];
        assert_eq!(lake.ingest(batch.clone()), IngestReport { raw_appended: 2, items_new: 2, items_updated: 0, duplicates: 0 });
        assert_eq!(lake.ingest(batch), IngestReport { raw_appended: 0, items_new: 0, items_updated: 0, duplicates: 2 });
        let rep = lake.ingest(vec![sms("sms:2", 2000, "Ann", "0611111111", "rent due friday")]);
        assert_eq!((rep.items_updated, rep.raw_appended), (1, 1));
        assert_eq!((lake.len(), lake.raw_len()), (2, 3));
        assert_eq!(lake.items().filter(|i| i.source_key == "sms:2").count(), 1);
        assert_eq!(lake.items().find(|i| i.source_key == "sms:2").unwrap().body, "rent due friday");
        assert_eq!(lake.watermark(Source::Sms), Some(2000));
        assert_eq!(lake.watermark(Source::Call), None);
    }

    #[test]
    fn rollups_follow_ingest_and_updates() {
        let mut lake = Lake::new(3_600_000);
        // 23:30 UTC is already the next local day at UTC+1.
        lake.ingest(vec![
            sms("a", DAY_MS - 1_800_000, "Ann", "0611111111", "late"),
            sms("b", DAY_MS + 10, "Ann", "0611111111", "early"),
            sms("c", DAY_MS + 20, "Bob", "0622222222", "hi"),
            RawRecord::new(Source::Call, "d", DAY_MS + 30, "").from("Bob", "0622222222").dir(Direction::Outgoing),
        ]);
        let days = lake.day_counts(0, 3 * DAY_MS, None);
        assert_eq!(days, vec![(1, DayCount { total: 4, incoming: 3, outgoing: 1 })]);
        assert_eq!(lake.day_counts(0, 3 * DAY_MS, Some(Source::Call))[0].1.total, 1);
        assert!(lake.day_counts(5 * DAY_MS, 6 * DAY_MS, None).is_empty());
        let top = lake.top_people(0, 3 * DAY_MS, 5);
        assert_eq!(top.iter().map(|x| x.1).collect::<Vec<_>>(), vec![2, 2]);
        // Moving an item to another day moves its count.
        lake.ingest(vec![sms("c", 5 * DAY_MS, "Bob", "0622222222", "hi again")]);
        assert_eq!(lake.day_counts(0, 3 * DAY_MS, None)[0].1.total, 3);
        assert_eq!(lake.day_counts(5 * DAY_MS, 5 * DAY_MS, None)[0].1.total, 1);
    }

    #[test]
    fn people_are_linked_at_ingest() {
        let mut lake = Lake::new(0);
        lake.ingest(vec![
            RawRecord::new(Source::Contact, "c:1", 0, "").from("Youssef Alami", "+212612345678"),
            sms("s:1", 10, "", "0612345678", "salam"),
            RawRecord::new(Source::Call, "k:1", 20, "").from("", "00212612345678"),
        ]);
        let ids: Vec<u32> = lake.items().map(|i| lake.people.find(i.person.unwrap())).collect();
        assert!(ids.windows(2).all(|w| w[0] == w[1]));
        assert_eq!(lake.people.len(), 1);
    }
}
