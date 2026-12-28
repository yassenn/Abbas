//! Alal lake: the phone-data lakehouse and search core.
//!
//! Layers:
//! - raw: records exactly as a collector handed them over, append-only ([`store`]);
//! - items: one cleaned, deduplicated model for every source ([`item`]);
//! - serving: per-day and per-person rollups kept current on ingest ([`store`]);
//! - entities: people linked across sources by phone, email and name ([`entity`]);
//! - search: keyword (BM25) and vector search fused, with time, person and source
//!   filters ([`keyword`], [`vector`], [`search`]).
//!
//! [`timeparse`] reads relative dates in English, French, Arabic and Darija, and
//! [`trigger`] scores how well a router (rules or a model) picks the right tool.
//!
//! Nothing here performs I/O, opens sockets or logs. The crate has no dependencies, so
//! it builds unchanged for Android, iOS and the desktop. Persistence is the host's job:
//! [`schema`] holds the SQL layout for the encrypted database.

pub mod normalize;
pub mod item;
pub mod entity;
pub mod keyword;
pub mod vector;
pub mod store;
pub mod search;
pub mod timeparse;
pub mod trigger;
pub mod toolgrammar;
pub mod schema;
