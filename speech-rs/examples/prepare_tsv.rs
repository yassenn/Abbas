//! Runs the text preparation over a sentence file and writes before and after.
//! Usage: cargo run --example prepare_tsv -- <sentences.tsv> <out.tsv> [text column, default 4]
//! Input: tab-separated with a header; the first column is the id.

use alal_speech::{chunk, classify, prepare};

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let (input, output) = (args.first().expect("input file"), args.get(1).expect("output file"));
    let col: usize = args.get(2).and_then(|s| s.parse().ok()).unwrap_or(4);
    let text = std::fs::read_to_string(input).expect("cannot read the input");
    let mut out = String::from("id\tscript\tchanged\tbefore\tafter\tchunks\n");
    let (mut changed, mut total) = (0, 0);
    for line in text.lines().skip(1).filter(|l| !l.trim().is_empty()) {
        let cells: Vec<&str> = line.split('\t').collect();
        let Some(before) = cells.get(col - 1) else { continue };
        let after = prepare(before);
        let parts = chunk(&after, alal_speech::chunk::DEFAULT_MAX_CHARS);
        total += 1;
        changed += (after != *before) as u32;
        out.push_str(&format!("{}\t{:?}\t{}\t{}\t{}\t{}\n", cells[0], classify(before),
            if after != *before { "yes" } else { "no" }, before, after, parts.join(" ‖ ")));
    }
    std::fs::write(output, out).expect("cannot write the output");
    println!("sentences={total}");
    println!("changed={changed}");
}
