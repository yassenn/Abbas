//! Text preparation for reading Moroccan Darija aloud.
//!
//! A voice model reads what it is given. Digits, clock times, prices, French words and
//! Darija typed in Latin letters ("arabizi") are not words it was trained on, so they come
//! out wrong or are skipped. This crate rewrites them, before the voice sees the text, into
//! Arabic-script words the way a Moroccan would say them.
//!
//! - [`numbers`]: cardinals, clock times, phone numbers;
//! - [`lexicon`]: French loan words, abbreviations and units in Arabic letters;
//! - [`arabizi`]: Latin-letter Darija to Arabic letters;
//! - [`prepare`]: the whole pass over a text;
//! - [`chunk`]: cutting a long reply into pieces a voice can say in one breath.
//!
//! The word lists were written without a native speaker's review and are marked so.
//! No I/O, no logging, no dependencies: the same code serves Android, iOS and the desktop.

pub mod numbers;
pub mod lexicon;
pub mod arabizi;
pub mod prepare;
pub mod chunk;

pub use chunk::chunk;
pub use prepare::{classify, prepare, Script};
