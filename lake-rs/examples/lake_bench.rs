//! Host benchmark of the lake: ingest speed, search latency, index size.
//! Prints `name=number` lines (read by scripts/bench/bench.py, scenario type host_cmd).
//! The data is synthetic. Host numbers are not phone numbers: compare runs, not devices.
//!
//! Usage: cargo run --release --example lake_bench [items]

use alal_lake::item::{Direction, RawRecord, Source};
use alal_lake::search::Query;
use alal_lake::store::{Lake, DAY_MS};
use alal_lake::trigger::{evaluate, fixture_people, parse_cases, RouteCtx, RuleRouter, CASES_TSV, EVAL_NOW_MS, EVAL_UTC_OFFSET_MS};
use std::time::Instant;

const WORDS: &[&str] = &["rent", "invoice", "facture", "loyer", "meeting", "réunion", "bank", "banque", "dinner",
    "football", "train", "ticket", "doctor", "médecin", "school", "école", "salam", "labas", "wach", "bzaf", "daba",
    "الفاتورة", "الكرا", "البنك", "موعد", "الطبيب", "المدرسة", "واش", "بزاف", "دابا", "غدا", "اليوم", "package",
    "delivery", "livraison", "password", "code", "holiday", "vacances", "car", "voiture", "pay", "payer", "خلص"];
const NAMES: &[(&str, &str)] = &[("Youssef Alami", "0612345678"), ("Karim Bennani", "0661223344"),
    ("Fatima Zahra", "0655667788"), ("Said Idrissi", "0633333333"), ("Sara", "0644444444"), ("CIH Bank", ""),
    ("Hassan Tazi", "0677001122"), ("خديجة", "0677003344")];

struct Rng(u64);
impl Rng {
    fn next(&mut self) -> u64 {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        self.0
    }
    fn pick<'a, T>(&mut self, xs: &'a [T]) -> &'a T { &xs[(self.next() % xs.len() as u64) as usize] }
}

fn percentile(sorted: &[f64], p: f64) -> f64 { sorted[((sorted.len() - 1) as f64 * p).round() as usize] }

fn main() {
    let n: usize = std::env::args().nth(1).and_then(|s| s.parse().ok()).unwrap_or(50_000);
    let mut rng = Rng(0x9E37_79B9_7F4A_7C15);
    let now = EVAL_NOW_MS;
    let sources = [Source::Sms, Source::Notification, Source::Email, Source::Call, Source::File];
    let records: Vec<RawRecord> = (0..n).map(|i| {
        let len = 4 + (rng.next() % 20) as usize;
        let body: Vec<&str> = (0..len).map(|_| *rng.pick(WORDS)).collect();
        let (name, addr) = *rng.pick(NAMES);
        let ts = now - (rng.next() % (365 * DAY_MS as u64)) as i64;
        RawRecord::new(*rng.pick(&sources), &format!("k:{i}"), ts, &body.join(" ")).from(name, addr).dir(Direction::Incoming)
    }).collect();

    let mut lake = Lake::new(EVAL_UTC_OFFSET_MS);
    let t = Instant::now();
    lake.ingest(records.clone());
    let ingest_s = t.elapsed().as_secs_f64();
    let t = Instant::now();
    lake.ingest(records.into_iter().take(n / 10));
    let reingest_s = t.elapsed().as_secs_f64();

    let karim = lake.people.mentions("Karim")[0];
    let queries: Vec<(&str, Query)> = vec![
        ("plain", Query::new("facture banque", now)),
        ("arabic", Query::new("الفاتورة ديال الكرا", now)),
        ("week", Query::new("rent", now).between(now - 7 * DAY_MS, now)),
        ("person", Query::new("loyer", now).person(karim)),
        ("recent", Query::new("", now).source(Source::Sms)),
    ];
    println!("items={n}");
    println!("ingest_items_per_s={:.0}", n as f64 / ingest_s);
    println!("reingest_items_per_s={:.0}", (n / 10) as f64 / reingest_s);
    println!("vector_index_bytes={}", lake.vector_bytes());
    let mut all = Vec::new();
    for (name, q) in &queries {
        let mut times: Vec<f64> = (0..30).map(|_| {
            let t = Instant::now();
            std::hint::black_box(lake.search(q));
            t.elapsed().as_secs_f64() * 1000.0
        }).collect();
        times.sort_by(|a, b| a.partial_cmp(b).unwrap());
        println!("search_{name}_p50_ms={:.3}", percentile(&times, 0.5));
        all.extend(times);
    }
    all.sort_by(|a, b| a.partial_cmp(b).unwrap());
    println!("search_p50_ms={:.3}", percentile(&all, 0.5));
    println!("search_p95_ms={:.3}", percentile(&all, 0.95));

    let t = Instant::now();
    let day_rows = lake.day_counts(now - 30 * DAY_MS, now, Some(Source::Sms)).len();
    println!("rollup_month_us={:.1}", t.elapsed().as_secs_f64() * 1e6);
    assert!(day_rows > 0);

    let cases = parse_cases(CASES_TSV);
    let people = fixture_people();
    let ctx = RouteCtx { people: &people, now_ms: EVAL_NOW_MS, utc_offset_ms: EVAL_UTC_OFFSET_MS };
    let t = Instant::now();
    let report = evaluate(&cases, &RuleRouter, &ctx);
    println!("route_us_per_question={:.1}", t.elapsed().as_secs_f64() * 1e6 / cases.len() as f64);
    println!("route_tool_score={:.1}", report.tool.pct());
}
