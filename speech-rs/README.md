# alal-speech

Text preparation for reading Moroccan Darija aloud, in Rust with no dependencies (Android,
iOS, desktop). Not wired into the app yet.

`prepare(text)` rewrites what a Darija voice cannot read into Arabic-script words:

| Written | Said |
|---|---|
| `15`, `148`, `٣` | خمسطاش، مية وتمنية وربعين، تلاتة |
| `9:30`, `18:45`, `18h` | التسعود ونص، السبعة قل ربع، الستة |
| `14/03/2026` | ربعطاش مارس ألفين وستة وعشرين |
| `49.90 DH`, `1200 MAD` | تسعود وربعين درهم وتسعين سنتيم، ألف وميتين درهم |
| `20%`, `32°C`, `15 km/h` | عشرين فالمية، تنين وتلاتين درجة، خمسطاش كيلومتر فالساعة |
| `0612345678` | صفر ستة، طناش، ربعة وتلاتين، ستة وخمسين، تمنية وسبعين |
| `la gare`, `rendez-vous` | لاگار، رونديڤو |
| `3lach ma jitich?` | علاش ما جيتيش? |

`classify(text)` says which voice family should read a text (Arabic letters, arabizi, or
French/English prose that is left to its own voice). `chunk(text, max)` cuts a long reply
at sentence ends, commas and linking words, and never leaves a very short piece alone.

The word lists in `src/lexicon.rs` and the number forms in `src/numbers.rs` NEED A NATIVE
CHECK: they were written without a Moroccan speaker's review and without listening.

```bash
cargo test --offline
```

```bash
cargo run --offline --example prepare_tsv -- sentences.tsv out.tsv 4
```
