//! Personal index: per-item search text and recency-aware ranking
//! (port of `personal/index/PersonalIndexLogic.kt`).

use crate::text;
use crate::util::{collapse_ws, kt_trim, kt_trim_end, take_u16, u16len};

pub const MAX_BODY_CHARS: usize = 1000;

/// `yyyy-MM-dd HH:mm` for an epoch-millisecond instant shifted by `utc_offset_ms`.
pub fn format_minute(timestamp_ms: i64, utc_offset_ms: i64) -> String {
    let local = timestamp_ms.saturating_add(utc_offset_ms);
    let secs = local.div_euclid(1000);
    let days = secs.div_euclid(86_400);
    let rem = secs.rem_euclid(86_400);
    // Civil-from-days (proleptic Gregorian), after Howard Hinnant.
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = yoe + era * 400 + if m <= 2 { 1 } else { 0 };
    format!("{:04}-{:02}-{:02} {:02}:{:02}", y, m, d, rem / 3600, (rem % 3600) / 60)
}

/// Compact one-item text: `[SMS] 2026-12-09 14:30 | from: Ann | title | app` then the body
/// (whitespace collapsed, cut to [`MAX_BODY_CHARS`]). Blank fields are omitted.
pub fn build(
    label: &str,
    timestamp_ms: i64,
    utc_offset_ms: i64,
    sender: Option<&str>,
    title: Option<&str>,
    app: Option<&str>,
    body: &str,
) -> String {
    let mut head = format!("[{}] {}", label, format_minute(timestamp_ms, utc_offset_ms));
    if let Some(s) = sender.map(kt_trim).filter(|s| !s.is_empty()) {
        head.push_str(" | from: ");
        head.push_str(s);
    }
    for field in [title, app] {
        if let Some(s) = field.map(kt_trim).filter(|s| !s.is_empty()) {
            head.push_str(" | ");
            head.push_str(s);
        }
    }
    let collapsed = collapse_ws(body);
    let cleaned = kt_trim(&collapsed);
    if cleaned.is_empty() {
        return head;
    }
    head.push('\n');
    if u16len(cleaned) > MAX_BODY_CHARS {
        head.push_str(kt_trim_end(take_u16(cleaned, MAX_BODY_CHARS)));
        head.push('…');
    } else {
        head.push_str(cleaned);
    }
    head
}

/// Keyword (BM25) relevance normalised to 0..1, multiplied by a mild recency boost
/// `1 + recency_weight * 0.5^(age_days / half_life_days)`. Items without a query-term match are
/// dropped. Ties go to the newer item. Returns `(index, score, raw_bm25)`.
pub fn rank<S: AsRef<str>>(
    query: &str,
    texts: &[S],
    timestamps: &[i64],
    k: usize,
    now: i64,
    recency_weight: f64,
    half_life_days: f64,
    relative_floor: f64,
) -> Vec<(usize, f64, f64)> {
    if k == 0 || texts.is_empty() || timestamps.len() != texts.len() {
        return Vec::new();
    }
    let hits = text::rank(query, texts, None, texts.len(), relative_floor);
    let best = match hits.first() {
        Some(h) => h.1,
        None => return Vec::new(),
    };
    let mut ranked: Vec<(usize, f64, f64)> = hits
        .into_iter()
        .map(|(i, score)| {
            let age_days = now.saturating_sub(timestamps[i]).max(0) as f64 / 86_400_000.0;
            let recency = 0.5f64.powf(age_days / half_life_days);
            (i, (score / best) * (1.0 + recency_weight * recency), score)
        })
        .collect();
    ranked.sort_by(|a, b| {
        b.1.partial_cmp(&a.1)
            .unwrap_or(std::cmp::Ordering::Equal)
            .then_with(|| timestamps[b.0].cmp(&timestamps[a.0]))
    });
    ranked.truncate(k);
    ranked
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn formats_dates() {
        assert_eq!(format_minute(0, 0), "1970-01-01 00:00");
        assert_eq!(format_minute(1_796_826_600_000, 0), "2026-12-09 14:30");
        assert_eq!(format_minute(1_796_826_600_000, 3_600_000), "2026-12-09 15:30");
        assert_eq!(format_minute(951_782_400_000, 0), "2000-02-29 00:00");
        assert_eq!(format_minute(-60_000, 0), "1969-12-31 23:59");
    }

    #[test]
    fn builds_head_and_body() {
        let t = build("SMS", 1_796_826_600_000, 0, Some(" Ann "), Some(""), None, " hi \n there ");
        assert_eq!(t, "[SMS] 2026-12-09 14:30 | from: Ann\nhi there");
        assert_eq!(build("Call", 0, 0, None, Some("Missed"), Some("Phone"), "  "), "[Call] 1970-01-01 00:00 | Missed | Phone");
        let long = "x".repeat(1200);
        let b = build("SMS", 0, 0, None, None, None, &long);
        assert!(b.ends_with('…'));
        assert_eq!(b.lines().nth(1).unwrap().chars().count(), 1001);
    }

    #[test]
    fn recency_breaks_ties_and_needs_a_match() {
        let day = 86_400_000i64;
        let texts = ["pay the rent", "pay the rent", "walk the dog"];
        let ts = [0, 10 * day, 10 * day];
        let r = rank("rent", &texts, &ts, 5, 10 * day, 0.25, 30.0, 0.2);
        assert_eq!(r.iter().map(|x| x.0).collect::<Vec<_>>(), vec![1, 0]);
        assert!(r[0].1 > r[1].1);
        assert!(r[0].2 > 0.0 && r[0].2 == r[1].2);
        assert!(rank("rent", &texts, &ts, 0, 0, 0.25, 30.0, 0.2).is_empty());
    }
}
