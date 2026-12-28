//! Summaries and to-dos: lenient parsing of the model's digest reply, noise detection,
//! to-do normalisation and budget chunking (ports of `DigestParser`, `SummaryChunker` and
//! the pure helpers of `PersonalSummarizer`).

use crate::text::is_term_char;
use crate::util::{collapse_ws, kt_lines, kt_trim, rx, u16len};
use regex::Regex;
use std::sync::OnceLock;

pub const MAX_SUMMARY_LINES: usize = 30;
pub const MAX_TODOS: usize = 20;

#[derive(Debug, PartialEq, Default)]
pub struct Digest {
    pub summary: Vec<String>,
    /// `(task, raw due text)`; the due text is empty when the model gave none.
    pub todos: Vec<(String, String)>,
}

struct Patterns {
    think: Regex,
    bullet: Regex,
    due: Regex,
    noise: [Regex; 3],
}

fn patterns() -> &'static Patterns {
    static P: OnceLock<Patterns> = OnceLock::new();
    P.get_or_init(|| Patterns {
        think: rx(r"(?s)<think>.*?</think>"),
        bullet: rx(r"^[ \t\n\x0B\f\r]*(?:[-*•]|[0-9]+[.)])[ \t\n\x0B\f\r]*"),
        due: rx(r"(?i)\|?[ \t\n\x0B\f\r]*due[ \t\n\x0B\f\r]*:[ \t\n\x0B\f\r]*"),
        noise: [
            rx(r"(?i)\b(otp|one[- ]time (pass)?code|verification code|security code|login code|2fa)\b"),
            rx(r"(?i)\bis your [A-Za-z0-9_ ]{0,25}code\b"),
            rx(r"(?i)\bcode[: ]+[0-9]{4,8}\b"),
        ],
    })
}

fn is_none_line(content: &str) -> bool {
    let b = content.as_bytes();
    (b.len() == 4 && b.eq_ignore_ascii_case(b"none")) || (b.len() >= 5 && b[..5].eq_ignore_ascii_case(b"none "))
}

fn parse_todo(content: &str) -> Option<(String, String)> {
    let (head, due) = match patterns().due.find(content) {
        Some(m) => (&content[..m.start()], kt_trim(&content[m.end()..])),
        None => (content, ""),
    };
    let task = kt_trim(head).trim_end_matches(['|', '-', ' ']);
    if u16len(task) < 3 {
        return None;
    }
    Some((task.to_string(), due.to_string()))
}

/// Lenient parser for the model's SUMMARY / TODOS reply. Dates are left as text for the
/// caller, which owns the device time zone.
pub fn parse_digest(raw: &str) -> Digest {
    let p = patterns();
    let text = p.think.replace_all(raw, "").replace("**", "");
    let mut out = Digest::default();
    let mut section = 0; // 0 = before headings, 1 = summary, 2 = todos
    for line in kt_lines(&text) {
        let trimmed = kt_trim(line);
        if trimmed.is_empty() {
            continue;
        }
        let heading: String = trimmed.trim_end_matches(':').to_lowercase().chars().filter(char::is_ascii_lowercase).collect();
        match heading.as_str() {
            "summary" => {
                section = 1;
                continue;
            }
            "todos" | "todo" | "tasks" | "actionitems" => {
                section = 2;
                continue;
            }
            _ => {}
        }
        let unbulleted = p.bullet.replace(trimmed, "");
        let content = kt_trim(&unbulleted);
        if content.is_empty() || is_none_line(content) {
            continue;
        }
        if section == 2 {
            if let Some(t) = parse_todo(content) {
                out.todos.push(t);
            }
        } else {
            out.summary.push(content.to_string());
        }
    }
    out.summary.truncate(MAX_SUMMARY_LINES);
    out.todos.truncate(MAX_TODOS);
    out
}

/// One-time codes and similar notices never produce useful summaries or tasks.
pub fn is_noise(body: &str) -> bool {
    u16len(body) < 300 && patterns().noise.iter().any(|r| r.is_match(body))
}

/// Comparable form of a to-do: lower-case letters, digits and single spaces only.
pub fn normalize_todo(s: &str) -> String {
    let kept: String = s.to_lowercase().chars().filter(|c| *c == ' ' || is_term_char(*c)).collect();
    kt_trim(&collapse_ws(&kept)).to_string()
}

fn utf16(s: &str) -> Vec<u16> {
    s.encode_utf16().collect()
}

/// Like `chunks`, but an emoji or other two-unit character is not cut in half.
fn chunks_whole(line: &[u16], budget: usize) -> Vec<&[u16]> {
    let mut out = Vec::new();
    let mut from = 0;
    while from < line.len() {
        let mut to = (from + budget).min(line.len());
        if to < line.len() && to - from > 1 && (0xD800..0xDC00).contains(&line[to - 1]) && (0xDC00..0xE000).contains(&line[to]) {
            to -= 1;
        }
        out.push(&line[from..to]);
        from = to;
    }
    out
}

/// Splits one oversize section on line breaks; a single line longer than the budget is hard-cut.
fn split_section(text: &str, budget: usize, out: &mut Vec<Vec<u16>>) {
    let units = utf16(text);
    if units.len() <= budget {
        out.push(units);
        return;
    }
    let mut current: Vec<u16> = Vec::new();
    for line in kt_lines(text) {
        let line = utf16(line);
        for part in chunks_whole(&line, budget) {
            if !current.is_empty() && current.len() + 1 + part.len() > budget {
                out.push(std::mem::take(&mut current));
            }
            if !current.is_empty() {
                current.push(b'\n' as u16);
            }
            current.extend_from_slice(part);
        }
    }
    if !current.is_empty() {
        out.push(current);
    }
}

/// Packs `sections` (in order) into chunks of at most `budget` UTF-16 units.
pub fn chunk_sections<S: AsRef<str>>(sections: &[S], budget: usize) -> Vec<String> {
    let budget = budget.max(1);
    let mut pieces = Vec::new();
    for s in sections {
        split_section(s.as_ref(), budget, &mut pieces);
    }
    let mut out = Vec::new();
    let mut current: Vec<u16> = Vec::new();
    for piece in pieces {
        if !current.is_empty() && current.len() + 2 + piece.len() > budget {
            out.push(String::from_utf16_lossy(&current));
            current.clear();
        }
        if !current.is_empty() {
            current.extend_from_slice(&[b'\n' as u16, b'\n' as u16]);
        }
        current.extend_from_slice(&piece);
    }
    if !current.is_empty() {
        out.push(String::from_utf16_lossy(&current));
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_summary_and_todos() {
        let raw = "SUMMARY:\n- Mom asked if you're coming Sunday\n* Missed call from Dentist\nTODOS:\n- Reply to Mom about Sunday | due: none\n- Call the dentist back | due: 2026-11-20 10:00";
        let d = parse_digest(raw);
        assert_eq!(d.summary, vec!["Mom asked if you're coming Sunday", "Missed call from Dentist"]);
        assert_eq!(
            d.todos,
            vec![
                ("Reply to Mom about Sunday".to_string(), "none".to_string()),
                ("Call the dentist back".to_string(), "2026-11-20 10:00".to_string())
            ]
        );
    }

    #[test]
    fn ignores_none_thinking_and_bold_headings() {
        let d = parse_digest("<think>hmm</think>**Summary:**\r\n1. Bank OTP ignored\n**To-dos:**\n- none\n- None at all\n- ok");
        assert_eq!(d.summary, vec!["Bank OTP ignored"]);
        assert!(d.todos.is_empty());
        let d = parse_digest("loose line\nTasks:\n3) Pay rent Due: tomorrow -");
        assert_eq!(d.summary, vec!["loose line"]);
        assert_eq!(d.todos, vec![("Pay rent".to_string(), "tomorrow -".to_string())]);
    }

    #[test]
    fn caps_lengths() {
        let many: String = (0..50).map(|i| format!("- line {i}\n")).collect();
        assert_eq!(parse_digest(&many).summary.len(), 30);
    }

    #[test]
    fn noise_and_normalise() {
        assert!(is_noise("Your verification code is 123456"));
        assert!(is_noise("482913 is your Acme login code"));
        assert!(is_noise("Code: 4821"));
        assert!(!is_noise("See you at 5pm"));
        assert!(!is_noise(&format!("OTP {}", "x".repeat(300))));
        assert_eq!(normalize_todo("  Reply to  Ana!! (re: Ünï-1) "), "reply to ana re ünï1");
    }

    #[test]
    fn chunks_sections() {
        assert_eq!(chunk_sections(&["aaa", "bbb", "cc"], 8), vec!["aaa\n\nbbb", "cc"]);
        assert_eq!(chunk_sections(&["l1\nl2\n\nl3l3l3l3"], 5), vec!["l1\nl2", "l3l3l", "3l3"]);
        assert_eq!(chunk_sections(&["ab\u{1F600}cd"], 3), vec!["ab", "\u{1F600}c", "d"]);
        assert!(chunk_sections::<&str>(&[], 5).is_empty());
    }
}
