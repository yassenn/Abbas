//! Scores the rule router on a question file.
//! Usage: cargo run --example trigger_eval -- <cases.tsv> [--failures]
//! Without --failures only totals are printed, so a held-out file can be scored without
//! showing which questions failed.

use alal_lake::trigger::{evaluate, fixture_people, parse_cases, RouteCtx, RuleRouter, EVAL_NOW_MS, EVAL_UTC_OFFSET_MS};

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let path = args.first().expect("usage: trigger_eval <cases.tsv> [--failures]");
    let tsv = std::fs::read_to_string(path).expect("cannot read the case file");
    let cases = parse_cases(&tsv);
    let people = fixture_people();
    let ctx = RouteCtx { people: &people, now_ms: EVAL_NOW_MS, utc_offset_ms: EVAL_UTC_OFFSET_MS };
    let report = evaluate(&cases, &RuleRouter, &ctx);
    print!("{report}");
    if args.iter().any(|a| a == "--failures") {
        for f in &report.failures {
            println!("  fail {f}");
        }
    }
}
