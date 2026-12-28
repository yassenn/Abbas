//! Tool-trigger evaluation: does a router pick the right phone-data tool, with the
//! right arguments, for a question in English, French, Arabic or Darija?
//!
//! A [`Router`] is anything that turns a question into a [`Prediction`]: the rule-based
//! [`RuleRouter`] below, or a language model whose tool calls were written to a file
//! ([`parse_predictions`]). [`evaluate`] scores either against the fixed question set.

use crate::entity::PersonResolver;
use crate::item::Source;
use crate::normalize::{fold, has_phrase, pattern, strip_article, tokens, words};
use crate::timeparse::{is_time_word, parse_range, range_for};
use std::collections::{BTreeMap, HashMap};
use std::fmt;

pub const CASES_TSV: &str = include_str!("../eval/tool_trigger_cases.tsv");
/// Monday 2026-12-28 12:00 UTC.
pub const EVAL_NOW_MS: i64 = 1_798_459_200_000;
pub const EVAL_UTC_OFFSET_MS: i64 = 3_600_000;

#[derive(Clone, Debug)]
pub struct Case {
    pub id: String,
    pub split: String,
    pub lang: String,
    /// Accepted tools; empty means the question must not trigger a tool.
    pub tools: Vec<String>,
    pub source: Option<Source>,
    pub time: Option<String>,
    pub person: Option<String>,
    pub terms: Vec<String>,
    pub question: String,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Prediction {
    pub tool: Option<String>,
    pub source: Option<Source>,
    pub time_label: Option<String>,
    pub since_ms: Option<i64>,
    pub until_ms: Option<i64>,
    pub person: Option<u32>,
    pub query: Option<String>,
}

pub struct RouteCtx<'a> {
    pub people: &'a PersonResolver,
    pub now_ms: i64,
    pub utc_offset_ms: i64,
}

pub trait Router {
    fn route(&self, question: &str, ctx: &RouteCtx) -> Prediction;
}

pub fn parse_cases(tsv: &str) -> Vec<Case> {
    let opt = |s: &str| (s != "-" && !s.is_empty()).then(|| s.to_string());
    tsv.lines()
        .filter(|l| !l.starts_with('#') && !l.starts_with("id\t") && !l.trim().is_empty())
        .map(|l| {
            let c: Vec<&str> = l.splitn(9, '\t').collect();
            assert_eq!(c.len(), 9, "bad case line: {l}");
            Case {
                id: c[0].into(), split: c[1].into(), lang: c[2].into(),
                tools: if c[3] == "none" { Vec::new() } else { c[3].split('|').map(str::to_string).collect() },
                source: opt(c[4]).map(|s| Source::parse(&s).unwrap_or_else(|| panic!("bad source in {}", c[0]))),
                time: opt(c[5]), person: opt(c[6]),
                terms: opt(c[7]).map(|t| t.split(',').map(str::to_string).collect()).unwrap_or_default(),
                question: c[8].into(),
            }
        })
        .collect()
}

/// The address book the question set assumes.
pub fn fixture_people() -> PersonResolver {
    let mut r = PersonResolver::new();
    for (name, addr) in [
        ("Youssef Alami", "+212612345678"), ("يوسف العلمي", "0612345678"),
        ("Karim Bennani", "0661223344"), ("كريم بناني", "0661223344"),
        ("Fatima Zahra", "0655667788"), ("فاطمة الزهراء", "0655667788"),
        ("Said Idrissi", "0633333333"), ("Sara", "0644444444"),
    ] {
        r.observe(Some(name), Some(addr));
    }
    r
}

/// Predictions of a model, one per line: `id<TAB>tool<TAB>source<TAB>since<TAB>until<TAB>person<TAB>query`
/// with `-` for none, times in epoch milliseconds, person as a name to look up.
pub fn parse_predictions(tsv: &str, people: &PersonResolver) -> HashMap<String, Prediction> {
    let opt = |s: &str| (s != "-" && !s.trim().is_empty()).then(|| s.trim().to_string());
    tsv.lines().filter(|l| !l.starts_with('#') && !l.trim().is_empty()).filter_map(|l| {
        let c: Vec<&str> = l.split('\t').collect();
        let get = |i: usize| c.get(i).and_then(|s| opt(s));
        Some((c.first()?.to_string(), Prediction {
            tool: get(1).filter(|t| t != "none"),
            source: get(2).and_then(|s| Source::parse(&s)),
            time_label: None,
            since_ms: get(3).and_then(|s| s.parse().ok()),
            until_ms: get(4).and_then(|s| s.parse().ok()),
            person: get(5).and_then(|n| people.mentions(&n).first().copied()),
            query: get(6),
        }))
    }).collect()
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Tally { pub right: u32, pub total: u32 }

impl Tally {
    fn add(&mut self, ok: bool) { self.total += 1; self.right += ok as u32; }
    pub fn pct(&self) -> f32 { if self.total == 0 { 100.0 } else { self.right as f32 * 100.0 / self.total as f32 } }
}

#[derive(Clone, Debug, Default)]
pub struct Report {
    pub tool: Tally,
    /// A tool was called for a question that needs none.
    pub false_triggers: u32,
    /// No tool was called for a question that needs one.
    pub missed: u32,
    pub wrong_tool: u32,
    pub source: Tally,
    pub time: Tally,
    pub person: Tally,
    pub terms: Tally,
    pub by_lang: BTreeMap<String, Tally>,
    pub by_split: BTreeMap<String, Tally>,
    pub failures: Vec<String>,
}

impl fmt::Display for Report {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        writeln!(f, "tool choice   {}/{} ({:.0}%)  false triggers {}  missed {}  wrong tool {}",
            self.tool.right, self.tool.total, self.tool.pct(), self.false_triggers, self.missed, self.wrong_tool)?;
        for (name, t) in [("source", self.source), ("time", self.time), ("person", self.person), ("terms", self.terms)] {
            writeln!(f, "{name:<13} {}/{} ({:.0}%)", t.right, t.total, t.pct())?;
        }
        for (k, t) in self.by_lang.iter().chain(self.by_split.iter()) {
            writeln!(f, "  {k:<11} {}/{} ({:.0}%)", t.right, t.total, t.pct())?;
        }
        Ok(())
    }
}

fn time_ok(expected: &str, p: &Prediction, ctx: &RouteCtx) -> bool {
    if p.time_label.as_deref() == Some(expected) {
        return true;
    }
    let (Some(want), Some(since)) = (range_for(expected, ctx.now_ms, ctx.utc_offset_ms), p.since_ms) else { return false };
    // A model may give a date with or without a time of day, and an open or closed end.
    let near = |a: i64, b: i64| (a - b).abs() <= 86_400_000;
    near(since, want.since_ms) && p.until_ms.map_or(true, |u| near(u, want.until_ms))
}

/// Scores predictions. Arguments are only scored when the tool choice was right.
pub fn score(cases: &[Case], predict: impl Fn(&Case) -> Prediction, ctx: &RouteCtx) -> Report {
    let mut r = Report::default();
    for c in cases {
        let p = predict(c);
        let ok = match &p.tool {
            None => c.tools.is_empty(),
            Some(t) => c.tools.iter().any(|x| x == t),
        };
        r.tool.add(ok);
        r.by_lang.entry(c.lang.clone()).or_default().add(ok);
        r.by_split.entry(c.split.clone()).or_default().add(ok);
        if !ok {
            match (&p.tool, c.tools.is_empty()) {
                (Some(_), true) => r.false_triggers += 1,
                (None, false) => r.missed += 1,
                _ => r.wrong_tool += 1,
            }
            r.failures.push(format!("{}: tool {} (wanted {})", c.id, p.tool.as_deref().unwrap_or("none"),
                if c.tools.is_empty() { "none".to_string() } else { c.tools.join("|") }));
            continue;
        }
        if c.tools.is_empty() {
            continue;
        }
        let mut arg = |tally: &mut Tally, good: bool, what: &str| {
            tally.add(good);
            if !good {
                r.failures.push(format!("{}: {what}", c.id));
            }
        };
        if let Some(s) = c.source {
            arg(&mut r.source, p.source == Some(s), "source");
        }
        if let Some(t) = &c.time {
            arg(&mut r.time, time_ok(t, &p, ctx), "time");
        }
        if let Some(name) = &c.person {
            let want = ctx.people.mentions(name).first().copied();
            arg(&mut r.person, want.is_some() && p.person.map(|x| ctx.people.find(x)) == want, "person");
        }
        if !c.terms.is_empty() {
            let q = fold(p.query.as_deref().unwrap_or(""));
            let good = c.terms.iter().all(|t| tokens(t).iter().all(|tok| q.contains(tok.as_str())));
            arg(&mut r.terms, good, "terms");
        }
    }
    r
}

pub fn evaluate(cases: &[Case], router: &dyn Router, ctx: &RouteCtx) -> Report {
    score(cases, |c| router.route(&c.question, ctx), ctx)
}

// ------------------------------------------------------------------------ rule router

// Email first: "رسائل البريد" (mail messages) is email, not SMS.
const SOURCE_HINTS: &[(Source, &[&str])] = &[
    (Source::Email, &["email*", "mail", "mails", "courriel*", "ايميل*", "بريد"]),
    (Source::Sms, &["sms", "text", "texted", "texts", "message*", "msg", "texto*", "رسال*", "رسايل", "ميساج*"]),
    (Source::Call, &["call", "calls", "called", "appel", "appels", "appele", "مكالم*", "اتصل*", "عيط*", "3iyet", "3ayet", "3iyt"]),
    (Source::Notification, &["notification*", "notif*", "اشعار*", "نوتيفيكاسيون*"]),
    (Source::Calendar, &["meeting*", "appointment*", "calendar", "rendez vous", "reunion*", "agenda", "موعد", "مواعيد", "اجتماع*", "rdv"]),
    (Source::File, &["document*", "file", "files", "fichier*", "ملف*", "وثيق*", "وثايق"]),
    (Source::Usage, &["apps", "app", "screen time", "application*", "تطبيق*", "temps d ecran"]),
    (Source::Health, &["steps", "pas marches", "خطوات", "sleep", "sommeil"]),
];
const TODO_HINTS: &[&str] = &["to do", "todo*", "tasks", "task", "taches", "tache", "a faire", "مهام*", "مهمه", "خاصني ندير", "khassni ndir"];
const PLACE_HINTS: &[&str] = &["where was i", "places", "visit*", "ou etais je", "endroits", "اين كنت", "فين كنت", "فين مشيت", "اماكن", "fin kont", "fin mchit"];
const SOURCES_HINTS: &[&str] = &["data have you collected", "donnees as tu collectees", "what data", "quelles donnees", "بيانات", "معلومات لي جمعتي"];
const RECENT_HINTS: &[&str] = &["latest", "last", "recent", "dernier*", "اخر", "akhir", "lekher"];
const LIST_HINTS: &[&str] = &["list", "liste", "table", "tableau", "قايمه", "all"];
/// A request to produce or explain text is not a question about the phone's data.
const GENERATE_HINTS: &[&str] = &["translate", "traduis", "ترجم", "explain", "explique", "اشرح", "شرح", "write", "ecris",
    "اكتب", "كتب", "poem*", "recipe", "recette", "وصفه", "fix the grammar", "corrige", "joke", "نكته", "kifach ndir", "كيفاش ندير"];
const PERSONAL_CUES: &[&str] = &["my", "me", "i", "mon", "ma", "mes", "m", "je", "j", "moi", "لي", "ليا", "ديالي", "عندي", "بي",
    "lia", "liya", "dyali", "3ndi", "وصلتني", "جاوني", "لدي"];
/// "Find", "show", "summarise": asking to look something up in a named source.
const LOOKUP_CUES: &[&str] = &["find", "search", "show", "summarize", "summarise", "trouve", "cherche", "montre", "resume",
    "ابحث", "ارني", "اعرض", "لخص", "وريني", "قلب", "werrini", "9elleb", "list", "liste"];
const FILLER: &[&str] = &["find", "search", "show", "tell", "told", "send", "sent", "say", "said", "get", "give", "how", "much",
    "who", "which", "where", "when", "still", "one", "trouve", "cherche", "montre", "dit", "envoye", "resume", "combien", "quel",
    "quels", "quelle", "quelles", "est", "qu", "ابحث", "قال", "ارسل", "ارسلت", "اعرض", "ارني", "لخص", "كم", "وقت", "قلب",
    "وريني", "صيفط", "9elleb", "werrini", "sift", "sifat", "ch7al", "chkoun", "شكون", "اي", "هوما", "temps", "time", "spend",
    "spent", "passe", "قضيت", "مره", "جمله", "tu", "ci", "ces", "do", "does", "any", "des", "de", "دخل", "وصل"];

fn hit(ws: &[String], hints: &[&str]) -> bool {
    hints.iter().any(|h| has_phrase(ws, &lex(h)))
}

fn lex(phrase: &str) -> Vec<String> {
    pattern(phrase).into_iter().map(|w| strip_article(&w).to_string()).collect()
}

/// A rule-based router: no model, microseconds per question. It is the baseline a model
/// must beat, and a candidate first stage in front of a small model (hand the model the
/// tool and the exact dates instead of asking it to work them out).
pub struct RuleRouter;

impl Router for RuleRouter {
    fn route(&self, question: &str, ctx: &RouteCtx) -> Prediction {
        let ws: Vec<String> = words(question).into_iter().map(|w| strip_article(&w).to_string()).collect();
        let none = Prediction::default();
        if hit(&ws, GENERATE_HINTS) {
            return none;
        }
        let time = parse_range(question, ctx.now_ms, ctx.utc_offset_ms);
        let persons = ctx.people.mentions(question);
        let source = SOURCE_HINTS.iter().find(|(_, hints)| hit(&ws, hints)).map(|(s, _)| *s);
        let personal = PERSONAL_CUES.iter().any(|c| ws.iter().any(|w| w == c));
        let with_time = |mut p: Prediction| {
            if let Some(t) = &time {
                p.time_label = Some(t.label.clone());
                p.since_ms = Some(t.since_ms);
                p.until_ms = Some(t.until_ms);
            }
            p
        };
        let tool = |name: &str| Prediction { tool: Some(name.to_string()), ..Prediction::default() };
        if hit(&ws, SOURCES_HINTS) {
            return tool("personal_sources");
        }
        if hit(&ws, TODO_HINTS) {
            return tool("todos_list");
        }
        if hit(&ws, PLACE_HINTS) {
            return with_time(tool("location_history"));
        }
        let about_person = !persons.is_empty() && (personal || time.is_some());
        let lookup = hit(&ws, LOOKUP_CUES);
        if !(source.is_some() && (personal || lookup || time.is_some() || !persons.is_empty())) && !about_person {
            return none;
        }
        // What is left to search for once routing words are taken out.
        let name_words: Vec<String> = persons.iter().flat_map(|p| ctx.people.person(*p).names.iter())
            .flat_map(|n| crate::entity::name_words(n)).collect();
        let routing: Vec<Vec<String>> = SOURCE_HINTS.iter().flat_map(|(_, h)| h.iter())
            .chain(RECENT_HINTS).chain(LIST_HINTS).map(|h| lex(h)).collect();
        let content: Vec<String> = tokens(question).into_iter().filter(|t| {
            !is_time_word(t) && !FILLER.contains(&t.as_str()) && !PERSONAL_CUES.contains(&t.as_str())
                && !name_words.iter().any(|n| n == t || crate::normalize::skeleton(n) == crate::normalize::skeleton(t) && t.chars().count() > 2)
                && !routing.iter().any(|p| p.len() == 1 && has_phrase(std::slice::from_ref(t), p))
        }).collect();
        let mut p = if source.is_some() && persons.is_empty() && content.is_empty() && time.is_none() && hit(&ws, RECENT_HINTS) {
            tool("personal_recent")
        } else if source.is_some() && persons.is_empty() && content.is_empty() && (time.is_some() || hit(&ws, LIST_HINTS)) {
            tool("personal_table")
        } else {
            let mut q = content.join(" ");
            if q.is_empty() {
                q = persons.first().and_then(|p| ctx.people.person(*p).names.first().cloned()).unwrap_or_default();
            }
            let mut p = tool("personal_search");
            p.query = Some(q);
            p
        };
        p.source = source;
        p.person = persons.first().copied();
        with_time(p)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ctx(people: &PersonResolver) -> RouteCtx<'_> {
        RouteCtx { people, now_ms: EVAL_NOW_MS, utc_offset_ms: EVAL_UTC_OFFSET_MS }
    }

    #[test]
    fn the_question_set_is_well_formed() {
        let cases = parse_cases(CASES_TSV);
        assert!(cases.len() >= 90);
        let people = fixture_people();
        let mut ids = std::collections::HashSet::new();
        for c in &cases {
            assert!(ids.insert(c.id.clone()), "duplicate id {}", c.id);
            assert!(["dev", "test"].contains(&c.split.as_str()));
            assert!(["en", "fr", "ar", "darija"].contains(&c.lang.as_str()));
            for t in &c.tools {
                assert!(["personal_search", "personal_recent", "personal_table", "personal_sources", "personal_get",
                         "todos_list", "location_history"].contains(&t.as_str()), "{}: {t}", c.id);
            }
            if let Some(t) = &c.time {
                assert!(range_for(t, EVAL_NOW_MS, EVAL_UTC_OFFSET_MS).is_some(), "{}: {t}", c.id);
            }
            if let Some(p) = &c.person {
                assert_eq!(people.mentions(p).len(), 1, "{}: {p}", c.id);
            }
        }
        for lang in ["en", "fr", "ar", "darija"] {
            let n = cases.iter().filter(|c| c.lang == lang).count();
            let none = cases.iter().filter(|c| c.lang == lang && c.tools.is_empty()).count();
            assert!(n >= 20 && none >= 5, "{lang}: {n} cases, {none} without a tool");
        }
    }

    #[test]
    fn scoring_counts_each_kind_of_error() {
        let cases = parse_cases("a\tdev\ten\tpersonal_search\tSMS\tyesterday\tyoussef\trent\tq\nb\tdev\ten\tnone\t-\t-\t-\t-\tq\nc\tdev\tfr\ttodos_list\t-\t-\t-\t-\tq\n");
        let people = fixture_people();
        let ctx = ctx(&people);
        let y = people.mentions("youssef")[0];
        let day = range_for("yesterday", ctx.now_ms, ctx.utc_offset_ms).unwrap();
        let perfect = |c: &Case| match c.id.as_str() {
            "a" => Prediction { tool: Some("personal_search".into()), source: Some(Source::Sms), since_ms: Some(day.since_ms),
                                until_ms: None, person: Some(y), query: Some("the Rent".into()), time_label: None },
            "c" => Prediction { tool: Some("todos_list".into()), ..Default::default() },
            _ => Prediction::default(),
        };
        let r = score(&cases, perfect, &ctx);
        assert_eq!((r.tool.right, r.source.right, r.time.right, r.person.right, r.terms.right), (3, 1, 1, 1, 1));
        assert!(r.failures.is_empty());
        let bad = |c: &Case| match c.id.as_str() {
            "a" => Prediction { tool: Some("personal_search".into()), ..Default::default() },
            "b" => Prediction { tool: Some("personal_recent".into()), ..Default::default() },
            _ => Prediction::default(),
        };
        let r = score(&cases, bad, &ctx);
        assert_eq!((r.tool.right, r.false_triggers, r.missed, r.wrong_tool), (1, 1, 1, 0));
        assert_eq!((r.source.right, r.time.right, r.person.right, r.terms.right), (0, 0, 0, 0));
        assert_eq!(r.by_lang["fr"], Tally { right: 0, total: 1 });
    }

    #[test]
    fn model_predictions_file_is_read() {
        let people = fixture_people();
        let preds = parse_predictions("en01\tpersonal_search\tSMS\t1798326000000\t-\tYoussef\tyoussef\nen08\tnone\n", &people);
        assert_eq!(preds["en01"].source, Some(Source::Sms));
        assert_eq!(preds["en01"].person, people.mentions("يوسف").first().copied());
        assert_eq!(preds["en08"].tool, None);
    }

    #[test]
    fn rule_router_baseline() {
        let cases = parse_cases(CASES_TSV);
        let people = fixture_people();
        let r = evaluate(&cases, &RuleRouter, &ctx(&people));
        println!("{r}");
        for f in &r.failures {
            println!("  fail {f}");
        }
        // Floors, not targets: they catch a regression in the router or the parsers.
        assert!(r.tool.pct() >= 85.0, "tool choice fell to {:.0}%", r.tool.pct());
        assert!(r.false_triggers <= 2, "{} false triggers", r.false_triggers);
        assert!(r.time.pct() >= 90.0 && r.person.pct() >= 90.0 && r.source.pct() >= 85.0);
    }

    #[test]
    fn contact_names_alone_do_not_trigger() {
        let people = fixture_people();
        let c = ctx(&people);
        for q in ["He said he would come later. Fix the grammar of this sentence.", "Sara is a nice name", "Say hello in one short sentence."] {
            assert_eq!(RuleRouter.route(q, &c).tool, None, "{q}");
        }
        let p = RuleRouter.route("Did Sara call me today?", &c);
        assert_eq!((p.tool.as_deref(), p.source, p.time_label.as_deref()), (Some("personal_search"), Some(Source::Call), Some("today")));
    }
}
