//! Table layout for the encrypted on-device database (SQLCipher) behind the lake.
//!
//! The host opens the database and runs [`DDL`]; this crate never touches a file.
//! Version 1 sits beside today's tables: `ingested_items` is copied into `lake_raw`
//! and `lake_item` and stays untouched until the new path has been checked against it.

pub const SCHEMA_VERSION: u32 = 1;

pub const DDL: &str = r#"
-- Raw layer: every distinct version of every collected record, append-only.
CREATE TABLE IF NOT EXISTS lake_raw (
  seq INTEGER PRIMARY KEY AUTOINCREMENT,
  source TEXT NOT NULL,
  source_key TEXT NOT NULL,
  ts_ms INTEGER NOT NULL,
  hash INTEGER NOT NULL,
  ingested_ms INTEGER NOT NULL,
  payload TEXT NOT NULL,
  UNIQUE (source_key, hash)
);

-- Entity layer.
CREATE TABLE IF NOT EXISTS lake_person (
  id INTEGER PRIMARY KEY,
  merged_into INTEGER REFERENCES lake_person(id),
  display_name TEXT
);
CREATE TABLE IF NOT EXISTS lake_person_key (
  kind TEXT NOT NULL,            -- 'phone', 'email', 'name', 'skeleton'
  value TEXT NOT NULL,
  person_id INTEGER NOT NULL REFERENCES lake_person(id),
  PRIMARY KEY (kind, value, person_id)
);

-- Item layer: one cleaned row per origin key.
CREATE TABLE IF NOT EXISTS lake_item (
  id INTEGER PRIMARY KEY,
  source TEXT NOT NULL,
  source_key TEXT NOT NULL UNIQUE,
  ts_ms INTEGER NOT NULL,
  direction INTEGER NOT NULL DEFAULT 0,
  person_id INTEGER REFERENCES lake_person(id),
  sender TEXT,
  title TEXT,
  body TEXT NOT NULL,
  app TEXT,
  thread TEXT,
  lang TEXT,
  hash INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS lake_item_time ON lake_item (ts_ms);
CREATE INDEX IF NOT EXISTS lake_item_source_time ON lake_item (source, ts_ms);
CREATE INDEX IF NOT EXISTS lake_item_person_time ON lake_item (person_id, ts_ms);

-- One byte per dimension; `model` names the embedder so a model change re-embeds.
CREATE TABLE IF NOT EXISTS lake_vector (
  item_id INTEGER PRIMARY KEY REFERENCES lake_item(id) ON DELETE CASCADE,
  model TEXT NOT NULL,
  vec BLOB NOT NULL
);

-- Serving layer.
CREATE TABLE IF NOT EXISTS lake_day (
  day INTEGER NOT NULL,          -- local days since 1970-01-01
  source TEXT NOT NULL,
  total INTEGER NOT NULL,
  incoming INTEGER NOT NULL,
  outgoing INTEGER NOT NULL,
  PRIMARY KEY (day, source)
);
CREATE TABLE IF NOT EXISTS lake_person_day (
  day INTEGER NOT NULL,
  person_id INTEGER NOT NULL,
  total INTEGER NOT NULL,
  PRIMARY KEY (day, person_id)
);

-- Incremental ingestion: the newest timestamp taken from each source.
CREATE TABLE IF NOT EXISTS lake_watermark (
  source TEXT PRIMARY KEY,
  ts_ms INTEGER NOT NULL
);
"#;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ddl_is_balanced_and_complete() {
        assert_eq!(DDL.matches('(').count(), DDL.matches(')').count());
        for table in ["lake_raw", "lake_person", "lake_person_key", "lake_item", "lake_vector", "lake_day", "lake_person_day", "lake_watermark"] {
            assert!(DDL.contains(&format!("CREATE TABLE IF NOT EXISTS {table} (")), "{table}");
        }
        assert_eq!(DDL.matches("CREATE TABLE").count(), 8);
    }
}
