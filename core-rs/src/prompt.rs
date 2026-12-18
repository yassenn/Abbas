//! Prompt builder composition (port of `PromptBuilder.buildPrompt`).
//!
//! The caller passes the selected blocks already de-duplicated and in catalogue order.

use crate::util::kt_trim;

pub const CAT_ROLE: &str = "Role";
pub const CAT_FORMAT: &str = "Output format";
pub const CAT_LENGTH: &str = "Length";
pub const DRAFT_PLACEHOLDER: &str = "[your request here]";

/// Layout: role line, task, rules bullets, output bullets. Duplicate lines are dropped.
/// An empty selection returns `draft` unchanged.
pub fn build(draft: &str, categories: &[&str], instructions: &[&str]) -> String {
    let n = categories.len().min(instructions.len());
    if n == 0 {
        return draft.to_string();
    }
    let mut seen: Vec<String> = Vec::new();
    let mut fresh = |text: &str| {
        let key = kt_trim(text).to_lowercase();
        if seen.contains(&key) {
            false
        } else {
            seen.push(key);
            true
        }
    };
    let is_output = |c: &str| c == CAT_FORMAT || c == CAT_LENGTH;

    // Only the first role block is considered, even when its line is empty.
    let role = (0..n)
        .find(|&i| categories[i] == CAT_ROLE)
        .map(|i| kt_trim(instructions[i]))
        .filter(|t| !t.is_empty() && fresh(t));
    let mut rules: Vec<&str> = Vec::new();
    for i in 0..n {
        if categories[i] != CAT_ROLE && !is_output(categories[i]) {
            let t = kt_trim(instructions[i]);
            if !t.is_empty() && fresh(t) {
                rules.push(t);
            }
        }
    }
    let mut output: Vec<&str> = Vec::new();
    for wanted in [CAT_FORMAT, CAT_LENGTH] {
        for i in 0..n {
            if categories[i] == wanted {
                let t = kt_trim(instructions[i]);
                if !t.is_empty() && fresh(t) {
                    output.push(t);
                }
            }
        }
    }

    let task = kt_trim(draft);
    let mut sections: Vec<String> = Vec::new();
    if let Some(r) = role {
        sections.push(r.to_string());
    }
    sections.push(format!("Task: {}", if task.is_empty() { DRAFT_PLACEHOLDER } else { task }));
    let bullets = |title: &str, items: &[&str]| {
        let mut s = String::from(title);
        for it in items {
            s.push_str("\n- ");
            s.push_str(it);
        }
        s
    };
    if !rules.is_empty() {
        sections.push(bullets("Rules:", &rules));
    }
    if !output.is_empty() {
        sections.push(bullets("Output:", &output));
    }
    sections.join("\n\n")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn empty_selection_returns_draft() {
        assert_eq!(build("  hi ", &[], &[]), "  hi ");
    }

    #[test]
    fn composes_sections_in_order() {
        let cats = ["Role", "Role", "Task framing", "Output format", "Length", "Tone"];
        let ins = ["You are an expert.", "You are a critic.", "Work step by step.", "Use a bullet list.", "Keep it short.", "work step by step."];
        assert_eq!(
            build(" fix my CV ", &cats, &ins),
            "You are an expert.\n\nTask: fix my CV\n\nRules:\n- Work step by step.\n\nOutput:\n- Use a bullet list.\n- Keep it short."
        );
        assert_eq!(build(" ", &["Length"], &["Keep it short."]), "Task: [your request here]\n\nOutput:\n- Keep it short.");
    }
}
