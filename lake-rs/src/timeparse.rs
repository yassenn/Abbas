//! Relative dates in English, French, Arabic and Darija (Arabic or Latin letters).
//!
//! "yesterday", "hier", "أمس", "البارح" and "lbare7" all become the same exact range, so
//! a tool call gets real `since`/`until` values instead of leaving the date arithmetic
//! to a small model.

use crate::normalize::{has_phrase, pattern, words};
use crate::store::DAY_MS;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TimeRange {
    pub since_ms: i64,
    /// Inclusive.
    pub until_ms: i64,
    /// `today`, `yesterday`, `day_before_yesterday`, `tomorrow`, `this_week`,
    /// `last_week`, `this_month`, `last_month` or `last_n_days:N`.
    pub label: String,
}

// Longer phrases first within and across groups: "avant-hier" must win over "hier".
const PHRASES: &[(&str, &[&str])] = &[
    ("day_before_yesterday", &["day before yesterday", "avant hier", "اول امس", "اول البارح", "ول البارح", "ولبارح", "wel bare7", "wellbare7", "wl bare7"]),
    ("last_week", &["last week", "semaine derniere", "semaine passee", "الاسبوع الماضي", "الاسبوع الفايت", "الاسبوع لي فات", "السيمانه لي فاتت", "السيمانه الفايته", "simana li fatt", "simana li fatet", "simana lfayta", "semana li fatt"]),
    ("this_week", &["this week", "cette semaine", "هذا الاسبوع", "هاد السيمانه", "هاد الاسبوع", "had simana", "had ssimana", "had semana"]),
    ("last_month", &["last month", "mois dernier", "mois passe", "الشهر الماضي", "الشهر لي فات", "الشهر الفايت", "chhar li fat", "chher li fat"]),
    ("this_month", &["this month", "ce mois", "هذا الشهر", "هاد الشهر", "had chhar", "had chher"]),
    ("yesterday", &["yesterday", "hier", "امس", "بالامس", "البارح", "البارحه", "lbare7", "lbareh", "lbar7", "elbare7", "lbera7", "bare7"]),
    ("tomorrow", &["tomorrow", "demain", "غدا", "غدوه", "ghda", "ghedda", "gheda"]),
    ("today", &["today", "tonight", "this morning", "this evening", "aujourd hui", "ce matin", "ce soir", "اليوم", "هذا الصباح", "هاد الصباح", "lyoum", "lyom", "lyouma", "had sbah"]),
];

/// Word sequences around a number: `[before..] N [after..]`.
const N_DAYS: &[(&[&str], &[&str])] = &[
    (&["last"], &["days"]), (&["past"], &["days"]), (&[], &["derniers", "jours"]),
    (&["depuis"], &["jours"]), (&["اخر"], &["ايام"]), (&["هاد"], &["ايام"]), (&["had"], &["iyam"]),
    (&["had"], &["yam"]), (&["اخر"], &["يوم"]),
];

fn days_from_civil(y: i64, m: i64, d: i64) -> i64 {
    let y = if m <= 2 { y - 1 } else { y };
    let era = y.div_euclid(400);
    let yoe = y.rem_euclid(400);
    let doy = (153 * (if m > 2 { m - 3 } else { m + 9 }) + 2) / 5 + d - 1;
    era * 146_097 + yoe * 365 + yoe / 4 - yoe / 100 + doy - 719_468
}

fn civil_from_days(days: i64) -> (i64, i64, i64) {
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    (yoe + era * 400 + if m <= 2 { 1 } else { 0 }, m, d)
}

/// The range a label stands for at `now_ms`, in the zone `utc_offset_ms` east of UTC.
/// Weeks start on Monday.
pub fn range_for(label: &str, now_ms: i64, utc_offset_ms: i64) -> Option<TimeRange> {
    let today = (now_ms + utc_offset_ms).div_euclid(DAY_MS);
    let start = |day: i64| day * DAY_MS - utc_offset_ms;
    let span = |from: i64, to: i64| Some(TimeRange { since_ms: start(from), until_ms: start(to + 1) - 1, label: label.to_string() });
    let monday = today - (today + 3).rem_euclid(7);
    let (y, m, _) = civil_from_days(today);
    match label {
        "today" => span(today, today),
        "yesterday" => span(today - 1, today - 1),
        "day_before_yesterday" => span(today - 2, today - 2),
        "tomorrow" => span(today + 1, today + 1),
        "this_week" => span(monday, monday + 6),
        "last_week" => span(monday - 7, monday - 1),
        "this_month" => {
            let (ny, nm) = if m == 12 { (y + 1, 1) } else { (y, m + 1) };
            span(days_from_civil(y, m, 1), days_from_civil(ny, nm, 1) - 1)
        }
        "last_month" => {
            let (py, pm) = if m == 1 { (y - 1, 12) } else { (y, m - 1) };
            span(days_from_civil(py, pm, 1), days_from_civil(y, m, 1) - 1)
        }
        _ => {
            let n: i64 = label.strip_prefix("last_n_days:")?.parse().ok().filter(|n| (1..=3660).contains(n))?;
            Some(TimeRange { since_ms: start(today - n), until_ms: now_ms, label: label.to_string() })
        }
    }
}

fn n_days(ws: &[String]) -> Option<i64> {
    for (i, w) in ws.iter().enumerate() {
        let Ok(n) = w.parse::<i64>() else { continue };
        for (before, after) in N_DAYS {
            let b_ok = before.len() <= i && before.iter().enumerate().all(|(j, b)| ws[i - before.len() + j].trim_start_matches("ال") == *b);
            let a_ok = i + after.len() < ws.len() && after.iter().enumerate().all(|(j, a)| ws[i + 1 + j] == *a);
            if b_ok && a_ok {
                return Some(n);
            }
        }
    }
    None
}

/// The first relative date found in `text`, or `None`.
pub fn parse_range(text: &str, now_ms: i64, utc_offset_ms: i64) -> Option<TimeRange> {
    let ws = words(text);
    if let Some(n) = n_days(&ws) {
        return range_for(&format!("last_n_days:{n}"), now_ms, utc_offset_ms);
    }
    for (label, phrases) in PHRASES {
        if phrases.iter().any(|p| has_phrase(&ws, &pattern(p))) {
            return range_for(label, now_ms, utc_offset_ms);
        }
    }
    None
}

/// The words that carried the date, so a router can leave them out of the search text.
pub fn is_time_word(word: &str) -> bool {
    const EXTRA: &[&str] = &["last", "past", "days", "derniers", "dernier", "derniere", "jours", "depuis", "اخر", "ايام",
        "iyam", "week", "month", "semaine", "mois", "soir", "matin", "afternoon", "morning", "evening",
        "اسبوع", "شهر", "سيمانه", "simana", "chhar", "فاتت", "فات", "ماضي", "passee", "passe", "avant"];
    word.parse::<i64>().is_ok() || EXTRA.contains(&word)
        || PHRASES.iter().any(|(_, ps)| ps.iter().any(|p| pattern(p).iter().any(|pw| pw == word && pw.chars().count() > 2)))
}

#[cfg(test)]
mod tests {
    use super::*;

    // Monday 2026-12-28 12:00 UTC, in Morocco (UTC+1).
    const NOW: i64 = 1_798_459_200_000;
    const OFF: i64 = 3_600_000;

    fn label(text: &str) -> Option<String> { parse_range(text, NOW, OFF).map(|r| r.label) }

    #[test]
    fn civil_round_trip() {
        for d in [-1, 0, 59, 60, 11_016, 20_815, 20_816] {
            let (y, m, dd) = civil_from_days(d);
            assert_eq!(days_from_civil(y, m, dd), d);
        }
        assert_eq!(civil_from_days(NOW / DAY_MS), (2026, 12, 28));
    }

    #[test]
    fn same_day_in_five_ways() {
        for t in ["Did Youssef text me yesterday?", "Est-ce qu'il m'a écrit hier ?", "هل أرسل لي رسالة أمس؟",
                  "واش صيفط ليا شي ميساج البارح؟", "wach sift lia chi message lbare7?"] {
            assert_eq!(label(t).as_deref(), Some("yesterday"), "{t}");
        }
        let r = parse_range("hier", NOW, OFF).unwrap();
        // Local day 2026-12-27, 00:00 to 23:59:59.999 at UTC+1.
        assert_eq!(r.since_ms, NOW - 12 * 3_600_000 - DAY_MS - OFF);
        assert_eq!(r.until_ms - r.since_ms, DAY_MS - 1);
    }

    #[test]
    fn longer_phrase_wins() {
        assert_eq!(label("mes mails d'avant-hier").as_deref(), Some("day_before_yesterday"));
        assert_eq!(label("the day before yesterday").as_deref(), Some("day_before_yesterday"));
        assert_eq!(label("أول أمس").as_deref(), Some("day_before_yesterday"));
    }

    #[test]
    fn weeks_months_and_counts() {
        assert_eq!(label("la semaine dernière").as_deref(), Some("last_week"));
        assert_eq!(label("فين مشيت السيمانة لي فاتت؟").as_deref(), Some("last_week"));
        assert_eq!(label("chkoun 3iyet lia had simana?").as_deref(), Some("this_week"));
        assert_eq!(label("هذا الشهر").as_deref(), Some("this_month"));
        assert_eq!(label("in the last 3 days").as_deref(), Some("last_n_days:3"));
        assert_eq!(label("ces 3 derniers jours").as_deref(), Some("last_n_days:3"));
        assert_eq!(label("في آخر ٣ أيام").as_deref(), Some("last_n_days:3"));
        assert_eq!(label("f had 3 iyam").as_deref(), Some("last_n_days:3"));
        assert_eq!(label("What is the capital of Morocco?"), None);
        // NOW is a Monday: this week starts today, last week is the seven days before.
        let this = range_for("this_week", NOW, OFF).unwrap();
        let last = range_for("last_week", NOW, OFF).unwrap();
        assert_eq!(this.since_ms, range_for("today", NOW, OFF).unwrap().since_ms);
        assert_eq!(last.until_ms + 1, this.since_ms);
        assert_eq!(last.until_ms - last.since_ms, 7 * DAY_MS - 1);
        let m = range_for("this_month", NOW, OFF).unwrap();
        assert_eq!((m.until_ms - m.since_ms + 1) / DAY_MS, 31);
        let lm = range_for("last_month", NOW, OFF).unwrap();
        assert_eq!((lm.until_ms - lm.since_ms + 1) / DAY_MS, 30);
        // January: last month is December of the year before.
        let jan = range_for("last_month", NOW + 10 * DAY_MS, OFF).unwrap();
        assert_eq!((jan.until_ms - jan.since_ms + 1) / DAY_MS, 31);
    }
}
