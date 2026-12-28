# alal-lake

The phone-data lakehouse and search core, in Rust with no dependencies, so the same code
builds for Android, iOS and the desktop.

Not wired into the app yet. It is a crate of its own for now; it becomes a member of the
core workspace (next to `core-rs`) when the app starts to use it.

| Module | Holds |
|---|---|
| `normalize` | one text folding for English, French, Arabic and Darija; cross-script name skeletons |
| `item` | the unified item and the raw record; language guess |
| `entity` | people linked across sources by phone, email and name |
| `store` | raw layer, item layer, per-day and per-person rollups, watermarks for incremental ingestion |
| `keyword`, `vector`, `search` | BM25 and byte-quantised vectors, fused by reciprocal rank, with time, person and source filters |
| `timeparse` | "yesterday", "hier", "أمس", "البارح", "lbare7" as exact ranges |
| `trigger` | tool-trigger evaluation: 92 questions in four languages, scoring, a rule-based baseline router |
| `toolgrammar` | grammar for constrained tool calls with typed arguments |
| `schema` | table layout for the encrypted database |

```bash
cargo test --offline
```

```bash
cargo run --offline --release --example lake_bench
```

The vector side uses a hashing embedder (character trigrams, words, name skeletons): no
model file, good at spelling variants and names across scripts, blind to meaning. A real
multilingual embedding model plugs in through the `Embedder` trait.

Rule router, tool choice (questions it was written against / blind held-out / final set never looked at):
100 % of 92 / 86 % of 85 (72 % before the second pass) / 77 % of 30. The held-out and final
files were written by someone who had not seen the rules; do not tune against them.

```bash
cargo run --offline --example trigger_eval -- eval/tool_trigger_heldout.tsv
```

`toolgrammar` generates the grammar (llama.cpp GBNF) that lets a model emit only a valid
call with typed arguments and `YYYY-MM-DD` dates. It has not yet been run through llama.cpp.
