//! Numbers the way they are said in Moroccan Darija, in Arabic letters.

const UNITS: [&str; 20] = ["صفر", "واحد", "جوج", "تلاتة", "ربعة", "خمسة", "ستة", "سبعة", "تمنية", "تسعود",
    "عشرة", "حداش", "طناش", "تلطاش", "ربعطاش", "خمسطاش", "سطاش", "سبعطاش", "تمنطاش", "تسعطاش"];
const TENS: [&str; 10] = ["", "", "عشرين", "تلاتين", "ربعين", "خمسين", "ستين", "سبعين", "تمانين", "تسعين"];
/// 3 to 10 in front of a counted noun ("تلت مية", "خمس آلاف").
const SHORT: [&str; 11] = ["", "", "", "تلت", "ربع", "خمس", "ست", "سبع", "تمن", "تسع", "عشر"];

fn below_100(n: u64) -> String {
    if n < 20 {
        return UNITS[n as usize].to_string();
    }
    let (t, u) = (n / 10, n % 10);
    match u {
        0 => TENS[t as usize].to_string(),
        // "Two" inside a compound is "تنين", never "جوج".
        2 => format!("تنين و{}", TENS[t as usize]),
        _ => format!("{} و{}", UNITS[u as usize], TENS[t as usize]),
    }
}

fn below_1000(n: u64) -> String {
    let (h, rest) = (n / 100, n % 100);
    let hundreds = match h {
        0 => String::new(),
        1 => "مية".to_string(),
        2 => "ميتين".to_string(),
        _ => format!("{} مية", SHORT[h as usize]),
    };
    match (h, rest) {
        (0, _) => below_100(rest),
        (_, 0) => hundreds,
        _ => format!("{hundreds} و{}", below_100(rest)),
    }
}

fn counted(n: u64, one: &str, two: &str, few: &str, many: &str) -> String {
    match n {
        1 => one.to_string(),
        2 => two.to_string(),
        3..=10 => format!("{} {few}", SHORT[n as usize]),
        // 11 to 19 take a linking "ر" before the noun: "حداشر ألف".
        11..=19 => format!("{}ر {many}", UNITS[n as usize]),
        _ => format!("{} {many}", below_1000(n)),
    }
}

/// A whole number in words. Numbers of a billion and more are read digit by digit.
pub fn cardinal(n: u64) -> String {
    if n >= 1_000_000_000 {
        return digits(&n.to_string());
    }
    let (millions, thousands, rest) = (n / 1_000_000, n / 1000 % 1000, n % 1000);
    let mut parts: Vec<String> = Vec::new();
    if millions > 0 {
        parts.push(counted(millions, "مليون", "جوج ملاين", "ملاين", "مليون"));
    }
    if thousands > 0 {
        parts.push(counted(thousands, "ألف", "ألفين", "آلاف", "ألف"));
    }
    if rest > 0 || parts.is_empty() {
        parts.push(below_1000(rest));
    }
    parts.join(" و")
}

/// Digits one by one ("صفر ستة واحد").
pub fn digits(s: &str) -> String {
    s.chars().filter_map(|c| c.to_digit(10)).map(|d| UNITS[d as usize]).collect::<Vec<_>>().join(" ")
}

/// A phone number the Moroccan way: the leading pair digit by digit, then pairs
/// ("06 12 34 56 78": "صفر ستة، طناش، ربعة وتلاتين، ...").
pub fn phone(digits_only: &str) -> String {
    let ds: Vec<u32> = digits_only.chars().filter_map(|c| c.to_digit(10)).collect();
    let mut out: Vec<String> = Vec::new();
    for (i, pair) in ds.chunks(2).enumerate() {
        out.push(match pair {
            [a, b] if i == 0 || *a == 0 => format!("{} {}", UNITS[*a as usize], UNITS[*b as usize]),
            [a, b] => below_100((a * 10 + b) as u64),
            [a] => UNITS[*a as usize].to_string(),
            _ => unreachable!(),
        });
    }
    out.join("، ")
}

const HOURS: [&str; 12] = ["الطناش", "الوحدة", "الجوج", "التلاتة", "الربعة", "الخمسة", "الستة", "السبعة",
    "التمنية", "التسعود", "العشرة", "الحداش"];

/// A clock time as it is said: "9:30" is "التسعود ونص", "18:45" is "السبعة قل ربع".
/// The part of the day is not added; the sentence usually says it ("ديال الصباح").
pub fn clock(hour: u32, minute: u32) -> Option<String> {
    if hour > 24 || minute > 59 {
        return None;
    }
    let this = HOURS[(hour % 12) as usize];
    let next = HOURS[((hour + 1) % 12) as usize];
    Some(match minute {
        0 => this.to_string(),
        5 => format!("{this} وقسم"),
        10 => format!("{this} وقسمين"),
        15 => format!("{this} وربع"),
        20 => format!("{this} وتلت"),
        30 => format!("{this} ونص"),
        40 => format!("{next} قل تلت"),
        45 => format!("{next} قل ربع"),
        50 => format!("{next} قل قسمين"),
        55 => format!("{next} قل قسم"),
        m => format!("{this} و{} دقيقة", below_100(m as u64)),
    })
}

pub const MONTHS: [&str; 12] = ["يناير", "فبراير", "مارس", "أبريل", "ماي", "يونيو", "يوليوز", "غشت",
    "شتنبر", "أكتوبر", "نونبر", "دجنبر"];

/// "14/03/2026" as "ربعطاش مارس ألفين وستة وعشرين". Day first, as written in Morocco.
pub fn date(day: u32, month: u32, year: Option<u32>) -> Option<String> {
    if !(1..=31).contains(&day) || !(1..=12).contains(&month) {
        return None;
    }
    let mut s = format!("{} {}", if day == 1 { "فاتح".to_string() } else { cardinal(day as u64) }, MONTHS[month as usize - 1]);
    if let Some(y) = year {
        let y = if y < 100 { 2000 + y } else { y };
        s.push(' ');
        s.push_str(&cardinal(y as u64));
    }
    Some(s)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cardinals() {
        for (n, want) in [
            (0, "صفر"), (1, "واحد"), (2, "جوج"), (3, "تلاتة"), (9, "تسعود"), (10, "عشرة"), (11, "حداش"),
            (12, "طناش"), (15, "خمسطاش"), (16, "سطاش"), (19, "تسعطاش"), (20, "عشرين"), (21, "واحد وعشرين"),
            (22, "تنين وعشرين"), (27, "سبعة وعشرين"), (30, "تلاتين"), (48, "تمنية وربعين"), (80, "تمانين"),
            (99, "تسعود وتسعين"), (100, "مية"), (101, "مية وواحد"), (112, "مية وطناش"), (148, "مية وتمنية وربعين"),
            (200, "ميتين"), (250, "ميتين وخمسين"), (300, "تلت مية"), (999, "تسع مية وتسعود وتسعين"),
            (1000, "ألف"), (1200, "ألف وميتين"), (2000, "ألفين"), (2026, "ألفين وستة وعشرين"),
            (3000, "تلت آلاف"), (5000, "خمس آلاف"), (10_000, "عشر آلاف"), (11_000, "حداشر ألف"),
            (15_500, "خمسطاشر ألف وخمس مية"), (20_000, "عشرين ألف"), (100_000, "مية ألف"),
            (250_000, "ميتين وخمسين ألف"), (1_000_000, "مليون"), (2_000_000, "جوج ملاين"),
            (3_500_000, "تلت ملاين وخمس مية ألف"), (12_000_000, "طناشر مليون"),
        ] {
            assert_eq!(cardinal(n), want, "{n}");
        }
        assert_eq!(cardinal(1_000_000_000), "واحد صفر صفر صفر صفر صفر صفر صفر صفر صفر");
    }

    #[test]
    fn phones_clocks_dates() {
        assert_eq!(phone("0612345678"), "صفر ستة، طناش، ربعة وتلاتين، ستة وخمسين، تمنية وسبعين");
        assert_eq!(phone("0600070850"), "صفر ستة، صفر صفر، صفر سبعة، صفر تمنية، خمسين");
        assert_eq!(clock(9, 30).unwrap(), "التسعود ونص");
        assert_eq!(clock(18, 45).unwrap(), "السبعة قل ربع");
        assert_eq!(clock(21, 10).unwrap(), "التسعود وقسمين");
        assert_eq!(clock(0, 0).unwrap(), "الطناش");
        assert_eq!(clock(12, 55).unwrap(), "الوحدة قل قسم");
        assert_eq!(clock(7, 12).unwrap(), "السبعة وطناش دقيقة");
        assert_eq!(clock(25, 0), None);
        assert_eq!(date(14, 3, Some(2026)).unwrap(), "ربعطاش مارس ألفين وستة وعشرين");
        assert_eq!(date(1, 5, None).unwrap(), "فاتح ماي");
        assert_eq!(date(3, 13, None), None);
    }
}
