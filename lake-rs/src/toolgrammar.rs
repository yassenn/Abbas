//! Constrained tool calls: a grammar that lets a small model emit only a valid call.
//!
//! Today a call is free text that is parsed and repaired afterwards. With a grammar
//! (llama.cpp's GBNF, applied at sampling time) the model cannot produce an unknown tool,
//! a misspelt argument, a source outside the list, or a date in another format: every
//! token that would break the format is removed before sampling.
//!
//! The format is one line, keys in a fixed order, every argument optional unless the
//! tool requires it:
//!
//! ```text
//! <tool_call>{"name":"personal_search","arguments":{"query":"rent","source":"SMS","since":"2026-12-27","until":"2026-12-27"}}</tool_call>
//! ```
//!
//! Dates are always `YYYY-MM-DD`. The router fills in relative dates before the model is
//! asked, so the model copies a date instead of computing one.
//!
//! Use: when the router (or the model's first token) decides a tool is needed, sample the
//! call under [`gbnf`]; otherwise sample free text. [`gbnf_optional`] allows either in one
//! pass. The grammar text has not yet been run through llama.cpp on a phone.

use crate::item::Source;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ArgType {
    /// Free text of 1 to 200 characters without quotes or line breaks.
    Text,
    /// One of the collected-data sources.
    SourceName,
    /// `YYYY-MM-DD`.
    Date,
    /// A whole number from 1 to 999.
    Count,
    Boolean,
}

#[derive(Clone, Debug)]
pub struct ArgSpec { pub name: &'static str, pub ty: ArgType, pub required: bool }

#[derive(Clone, Debug)]
pub struct ToolSpec { pub name: &'static str, pub args: Vec<ArgSpec> }

const fn arg(name: &'static str, ty: ArgType, required: bool) -> ArgSpec { ArgSpec { name, ty, required } }

/// The phone-data tools the app has today, with typed arguments.
pub fn phone_tools() -> Vec<ToolSpec> {
    use ArgType::*;
    vec![
        ToolSpec { name: "personal_search", args: vec![arg("query", Text, true), arg("source", SourceName, false),
            arg("since", Date, false), arg("until", Date, false), arg("limit", Count, false)] },
        ToolSpec { name: "personal_recent", args: vec![arg("source", SourceName, false), arg("limit", Count, false)] },
        ToolSpec { name: "personal_table", args: vec![arg("source", SourceName, true), arg("since", Date, false),
            arg("until", Date, false), arg("limit", Count, false)] },
        ToolSpec { name: "personal_sources", args: vec![] },
        ToolSpec { name: "todos_list", args: vec![arg("include_done", Boolean, false), arg("limit", Count, false)] },
        ToolSpec { name: "location_history", args: vec![arg("since", Date, false), arg("until", Date, false), arg("limit", Count, false)] },
    ]
}

fn rule_name(tool: &str) -> String { tool.replace('_', "-") }

fn type_rule(ty: ArgType) -> &'static str {
    match ty {
        ArgType::Text => "text",
        ArgType::SourceName => "source",
        ArgType::Date => "date",
        ArgType::Count => "count",
        ArgType::Boolean => "boolean",
    }
}

/// Arguments in their fixed order. Optional ones may be left out; a comma appears only
/// between arguments that are present.
fn args_rule(tool: &ToolSpec, out: &mut String) -> String {
    let base = rule_name(tool.name);
    // rest-i: what may follow once at least one argument has been written.
    for (i, a) in tool.args.iter().enumerate().rev() {
        let pair = format!("\"\\\"{}\\\":\" {}", a.name, type_rule(a.ty));
        let later = if i + 1 < tool.args.len() { format!(" {base}-rest-{}", i + 1) } else { String::new() };
        let with = format!("\",\" {pair}{later}");
        let body = if a.required { with } else if later.is_empty() { format!("({with})?") } else { format!("({with} |{later})") };
        out.push_str(&format!("{base}-rest-{i} ::= {body}\n"));
    }
    // first: the first argument present decides where the comma chain starts.
    let mut alts: Vec<String> = Vec::new();
    for (i, a) in tool.args.iter().enumerate() {
        let pair = format!("\"\\\"{}\\\":\" {}", a.name, type_rule(a.ty));
        let later = if i + 1 < tool.args.len() { format!(" {base}-rest-{}", i + 1) } else { String::new() };
        alts.push(format!("{pair}{later}"));
        if a.required {
            break;
        }
    }
    let all_optional = tool.args.iter().all(|a| !a.required);
    let first = if alts.is_empty() { "\"\"".to_string() } else if all_optional { format!("({})?", alts.join(" | ")) } else { alts.join(" | ") };
    out.push_str(&format!("{base}-args ::= {first}\n"));
    format!("{base}-args")
}

fn shared_rules() -> String {
    let sources: Vec<String> = Source::ALL.iter().filter(|s| !matches!(s, Source::Contact | Source::Chat))
        .map(|s| format!("\"\\\"{}\\\"\"", s.name())).collect();
    format!(
        "text ::= \"\\\"\" char char{{0,199}} \"\\\"\"\n\
         char ::= [^\"\\\\\\x00-\\x1F]\n\
         source ::= {}\n\
         date ::= \"\\\"\" \"20\" digit digit \"-\" month \"-\" day \"\\\"\"\n\
         month ::= \"0\" [1-9] | \"1\" [0-2]\n\
         day ::= \"0\" [1-9] | [12] digit | \"3\" [01]\n\
         digit ::= [0-9]\n\
         count ::= [1-9] digit? digit?\n\
         boolean ::= \"true\" | \"false\"\n",
        sources.join(" | ")
    )
}

fn call_rules(tools: &[ToolSpec]) -> String {
    let mut out = String::new();
    let mut calls = Vec::new();
    for t in tools {
        let args = args_rule(t, &mut out);
        let base = rule_name(t.name);
        out.push_str(&format!("{base} ::= \"{{\\\"name\\\":\\\"{}\\\",\\\"arguments\\\":{{\" {args} \"}}}}\"\n", t.name));
        calls.push(base);
    }
    out.push_str(&format!("call ::= \"<tool_call>\" ({}) \"</tool_call>\"\n", calls.join(" | ")));
    out.push_str(&shared_rules());
    out
}

/// A grammar whose only sentences are valid calls of `tools`.
pub fn gbnf(tools: &[ToolSpec]) -> String {
    format!("root ::= call\n{}", call_rules(tools))
}

/// A grammar that accepts either one valid call or a free-text answer that does not
/// start a call.
pub fn gbnf_optional(tools: &[ToolSpec]) -> String {
    format!("root ::= call | answer\nanswer ::= [^<] [^\\x00]*\n{}", call_rules(tools))
}

/// The one-line manifest shown to the model, with types, so the prompt and the grammar agree.
pub fn manifest(tools: &[ToolSpec]) -> String {
    tools.iter().map(|t| {
        let args: Vec<String> = t.args.iter().map(|a| {
            let ty = match a.ty {
                ArgType::Text => "text", ArgType::SourceName => "source", ArgType::Date => "YYYY-MM-DD",
                ArgType::Count => "number", ArgType::Boolean => "true|false",
            };
            format!("{}{}: {ty}", a.name, if a.required { "" } else { "?" })
        }).collect();
        format!("{}({})", t.name, args.join(", "))
    }).collect::<Vec<_>>().join("\n")
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashSet;

    fn rules(g: &str) -> Vec<(String, String)> {
        g.lines().filter(|l| !l.is_empty()).map(|l| {
            let (name, body) = l.split_once(" ::= ").unwrap_or_else(|| panic!("not a rule: {l}"));
            (name.to_string(), body.to_string())
        }).collect()
    }

    #[test]
    fn every_referenced_rule_is_defined_once() {
        for g in [gbnf(&phone_tools()), gbnf_optional(&phone_tools())] {
            let rs = rules(&g);
            let mut defined = HashSet::new();
            for (name, _) in &rs {
                assert!(defined.insert(name.clone()), "rule defined twice: {name}");
            }
            for (name, body) in &rs {
                // Strip quoted strings and character classes, then every word left is a rule name.
                let mut bare = String::new();
                let (mut in_str, mut in_class, mut esc) = (false, false, false);
                for c in body.chars() {
                    if esc { esc = false; continue; }
                    match c {
                        '\\' if in_str || in_class => esc = true,
                        '"' if !in_class => in_str = !in_str,
                        '[' if !in_str => in_class = true,
                        ']' if !in_str => in_class = false,
                        _ if in_str || in_class => {}
                        _ => bare.push(c),
                    }
                }
                assert!(!in_str && !in_class, "unbalanced quotes or class in {name}");
                assert_eq!(bare.matches('(').count(), bare.matches(')').count(), "{name}");
                for word in bare.split(|c: char| !(c.is_ascii_alphanumeric() || c == '-')).filter(|w| w.chars().any(|c| c.is_ascii_alphabetic())) {
                    assert!(defined.contains(word), "{name} uses undefined rule {word}");
                }
            }
            assert!(defined.contains("root") && defined.contains("call"));
        }
    }

    #[test]
    fn required_and_optional_arguments() {
        let g = gbnf(&phone_tools());
        // personal_search must start with its required query.
        assert!(g.contains("personal-search-args ::= \"\\\"query\\\":\" text personal-search-rest-1\n"));
        // personal_table may not skip its required source.
        assert!(g.contains("personal-table-args ::= \"\\\"source\\\":\" source personal-table-rest-1\n"));
        // A tool with only optional arguments may have none.
        assert!(g.contains("location-history-args ::= ("));
        assert!(g.contains("personal-sources-args ::= \"\"\n"));
        assert!(g.contains("\"\\\"SMS\\\"\"") && !g.contains("CONTACT"));
        assert!(g.contains("date ::= \"\\\"\" \"20\" digit digit \"-\" month \"-\" day \"\\\"\""));
    }

    #[test]
    fn manifest_shows_types() {
        let m = manifest(&phone_tools());
        assert!(m.contains("personal_search(query: text, source?: source, since?: YYYY-MM-DD, until?: YYYY-MM-DD, limit?: number)"));
        assert_eq!(m.lines().count(), 6);
    }
}
