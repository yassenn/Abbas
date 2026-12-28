# On-device data lakehouse and vector index: audit and design

Date: 2026-12-28
Base: commit aa165a08 (branch neutts-darija), worktree branch cc/d8a979d26bd4. Worktree HEAD matched the base.
Scope: design only. No app code was changed.

## 0. Status of this audit

This report is **incomplete**. The job ran out of budget after reading four files in full. Everything below is marked as one of:

- **Read**: taken from a file read in full.
- **Grep**: taken from a single search hit (annotation line only, body not read).
- **Not yet audited**: not looked at. Nothing is claimed about it.

Files read in full:

- `app/src/main/java/ai/alal/app/data/AppDatabase.kt`
- `app/src/main/java/ai/alal/app/data/PersonalEntities.kt`
- `app/src/main/java/ai/alal/app/data/PersonalIndexEntity.kt`
- `app/src/main/java/ai/alal/app/data/KnowledgeDao.kt`

Not yet audited (the design sections make assumptions about these, each flagged where it matters):

- Every collector (SMS, calls, contacts, email, notifications, files, usage, calendar, health, location, screen, imported chats): how and when they write, and with which conflict strategy.
- Every reader and tool: how chat, summaries and agent tools query the store.
- The existing embeddings / RAG path: model, dimension, where vectors live, how search runs. `KnowledgeDao.kt:43` says chunk ids are "used to scope vector search", so a vector search exists for document chunks, but its code was not read.
- `SecurityUtils.kt` beyond three grep hits: how the database passphrase is generated, stored and recovered.
- The Rust core source (`core-rs/src/*.rs`): file names only were listed.
- `ChunkEntity.kt`, `DocumentEntity.kt`, `MessageEntity.kt`, `ChatSessionEntity.kt`, `MessageDao.kt`, `PersonalDao.kt`, `AgentEntities.kt`, `ProjectEntities.kt`, `PluginEntities.kt`, `SummaryMigration` (bodies not read).
- Files on disk outside the database (model files, attachments, caches, exported data), backup rules, and the "library" store named in the brief.
- iOS: no iOS sources were looked for.
- `docs/audit/AUDIT.md` and `docs/audit/REPORT.md` (earlier audits, not read, so overlap is possible).

## 1. Current-state inventory

### 1.1 Database (Read)

One Room database over SQLCipher holds everything.

| Fact | Value | Where |
|---|---|---|
| File name | `knowledge_database` | `AppDatabase.kt:45` |
| Engine | Room + SQLCipher (`net.zetetic.database.sqlcipher.SupportOpenHelperFactory`) | `AppDatabase.kt:11-12, 278` |
| Schema version | 15 | `AppDatabase.kt:24` |
| Schema export | off (`exportSchema = false`) | `AppDatabase.kt:25` |
| Entities | 22 | `AppDatabase.kt:16-23` |
| DAOs | knowledge, message, personal, personalIndex, agent, project, plugin | `AppDatabase.kt:28-39` |
| Migrations registered | 2→3 through 14→15 (13 steps). No 1→2. | `AppDatabase.kt:285` |
| Fallback | `fallbackToDestructiveMigration()` | `AppDatabase.kt:286` |
| Passphrase | `SecurityUtils.getDatabasePassphrase(context)` (body not yet audited) | `AppDatabase.kt:275` |
| Unreadable file handling | file is renamed aside, a fresh database is created | `AppDatabase.kt:235-266` |

Migration history (Read, `AppDatabase.kt:52-224`):

| Step | Change |
|---|---|
| 2→3 | `documents.sessionId` + index |
| 3→4 | `ingested_items`, `digests`, `todos` |
| 4→5 | `location_points` |
| 5→6 | summaries become independent records with links (`SummaryMigration.STATEMENTS_5_6`, not read) |
| 6→7 | `digests.prompt`, `summary_prompts` |
| 7→8 | `personal_index` |
| 8→9 | `agent_tasks`, `agent_steps` |
| 9→10 | `agent_schedules`, `agent_tasks.scheduleId` |
| 10→11 | `agent_skills` |
| 11→12 | `agent_memories` |
| 12→13 | `messages.cloudModel` |
| 13→14 | `projects`, `project_chats`, `project_tasks`, `project_files`, `project_notes` |
| 14→15 | `plugins` |

### 1.2 Tables

| Table | Purpose | Indexes | Source |
|---|---|---|---|
| `ingested_items` | All collected phone activity in one table: `id, source, sourceKey, app, sender, title, body, timestamp, summarized` | unique `sourceKey`; `timestamp`; `summarized` | Read, `PersonalEntities.kt:32-53` |
| `personal_index` | One search row per ingested item: `itemId, source, timestamp, text` (compact text, empty when skipped) | `source`; `timestamp` | Read, `PersonalIndexEntity.kt:17-26` |
| `digests` | Summaries and summaries of summaries | `createdAt` | Read, `PersonalEntities.kt:61-78` |
| `summary_links` | child/parent links between summaries, cascade delete | PK (childId, parentId); `parentId` | Read, `PersonalEntities.kt:99-108` |
| `summary_prompts` | Saved prompts | none | Read, `PersonalEntities.kt:81-86` |
| `todos` | To-dos from digests or chat | `done` | Read, `PersonalEntities.kt:113-123` |
| `location_points` | Raw fixes about every 15 minutes, pruned after 30 days | `time` | Read, `PersonalEntities.kt:125-136` |
| `documents` | Knowledge documents, owned by a chat session | `sessionId` (from migration 2→3) | Grep + `KnowledgeDao.kt` |
| `chunks` | Document chunks: `id, docId, ordinal, text` at least | not yet audited | `KnowledgeDao.kt:70-84` |
| `messages`, `chat_sessions` | Chats | none declared on the `@Entity` line | Grep, `MessageEntity.kt:6`, `ChatSessionEntity.kt:6` |
| `agent_tasks`, `agent_steps`, `agent_schedules`, `agent_skills`, `agent_memories` | Agent runs, schedules, skills, memory | `createdAt`; PK(taskId, stepIndex); none; unique `name`; `updatedAt` | Grep + migrations |
| `projects`, `project_chats`, `project_tasks`, `project_files`, `project_notes` | Projects | `updatedAt`; `projectId` on the rest | Grep + migration 13→14 |
| `plugins` | Installed plugins | unique `name` | Grep + migration 14→15 |

Sources stored in `ingested_items.source` (Read, `PersonalEntities.kt:10-22`): SMS, CALL, NOTIFICATION, FILE, USAGE, CALENDAR, HEALTH, LOCATION, SCREEN, EMAIL, IMPORT.

There is **no table for contacts and no table for people**. A person appears only as free text in `ingested_items.sender` ("Contact name / number, or null", `PersonalEntities.kt:46-47`).

### 1.3 Full-text and vector search

- No `@Fts4` or `@Fts5` entity exists in the Kotlin sources (Grep, zero hits). Whether an FTS table is created by raw SQL elsewhere is not yet audited.
- `personal_index` is a plain table. `PersonalIndexDao.candidates(source, since, until, limit)` returns the newest rows in a time window with an optional source filter (Read, `PersonalIndexEntity.kt:47-55`). Scoring and ranking of those candidates happens somewhere else: not yet audited.
- Document chunks: a vector search exists and is scoped by passing lists of chunk ids (`KnowledgeDao.kt:43-48`). No vector column is visible in the DAO. Model, dimension, storage and search code: **not yet audited**.

### 1.4 Preferences (Grep)

| Store | Kind | Where |
|---|---|---|
| Encrypted preferences (AES256-SIV keys, AES256-GCM values, Keystore master key) | `EncryptedSharedPreferences`, one shared instance | `SecurityUtils.kt:28-42` |
| `compute_prefs` | plain `SharedPreferences` | `ComputePolicy.kt:57` |
| `prompt_builder` | plain | `PromptBuilderSheet.kt:50`, `SettingsHubScreen.kt:760` |
| appearance prefs | plain | `AppearanceSettings.kt:29` |
| `voice_prefs` | plain | `SpeechOutput.kt:54`, `VoiceController.kt:9`, `CustomVoices.kt:20` |

No DataStore use was found. Whether saved prompt-builder presets in a plain preference file contain user content is not yet audited.

### 1.5 Encryption at rest (Read, partial)

- The database is encrypted with SQLCipher; the passphrase comes from `SecurityUtils` (body not yet audited; the comment at `SecurityUtils.kt:16` mentions hardware-backed keys where available).
- A database that cannot be opened with the current passphrase is renamed to `<name>.unreadable-<millis>` rather than deleted (`AppDatabase.kt:258-266`).

### 1.6 Rust core (file list only)

`core-rs/src`: `lib.rs`, `jni_api.rs`, `context.rs`, `index.rs`, `prompt.rs`, `summary.rs`, `text.rs`, `toolcall.rs`, `util.rs`.

A case-insensitive search of all `*.rs` and `*.toml` for `embed`, `vector`, `rusqlite`, `sqlx`, `sled`, `redb`, `tantivy`, `fts5`, `usearch`, `hnsw`, `lancedb`, `sqlite-vec` returned **zero hits**. So the Rust core today has no storage engine, no vector code and no embedding code. It is reached from Android through JNI (`jni_api.rs`). What `index.rs` does (probably the scoring used with `personal_index`) is not yet audited.

## 2. Weak spots

| # | File:line | Severity | Finding |
|---|---|---|---|
| W1 | `AppDatabase.kt:286` | High | `fallbackToDestructiveMigration()` is on for a database that holds all user data. Any version pair without a registered migration (version 1, a downgrade, a future step someone forgets) silently drops every table. |
| W2 | `AppDatabase.kt:251-255` | High | Any exception while test-opening the database is treated as "wrong key" and the file is moved aside. A transient failure (Keystore hiccup, I/O error, locked file) makes the app start empty. Data is kept on disk but there is no recovery path visible in this file. |
| W3 | `AppDatabase.kt:260-265` | Medium | The main file gets a timestamped suffix but the `-wal`/`-shm`/`-journal` sidecars get a fixed `.unreadable` suffix. A second quarantine cannot rename them (target exists), the result of `renameTo` is ignored, and an old WAL can stay beside the new database. The quarantined main file is also separated from the WAL that may hold its latest pages. |
| W4 | `PersonalIndexEntity.kt:47-55` | High (search quality) | No keyword index. Search fetches the newest `limit` rows in a time window and ranks later. Anything older than the cut-off is never seen, so recall falls as the store grows. No stemming, no Arabic/Darija normalisation at the SQL level. |
| W5 | `PersonalEntities.kt:40-53` | High (design) | One row mixes the raw record, the cleaned view and processing state (`summarized`). There is no direction (in/out), no thread id, no person id, no language, no ingestion time, no content hash. `sender` is a free-text name or number, so the same person is three different strings across SMS, calls and email. |
| W6 | `PersonalEntities.kt:35` | Medium | Unique `sourceKey` means a changed source record is either dropped or overwritten (conflict strategy not yet audited). There is no append-only history. |
| W7 | `AppDatabase.kt:25` | Medium | `exportSchema = false`: no schema JSON, so migrations cannot be tested with Room's migration test helper. Migration SQL is hand-written to "mirror what Room generates" (`AppDatabase.kt:60-62`). |
| W8 | `PersonalIndexEntity.kt:35-42, 49-50` | Medium | `NOT IN (SELECT ...)` anti-joins on every indexing pass and on every search. Cost grows with the table. |
| W9 | `KnowledgeDao.kt:43-48` | Medium | Vector search over chunks is scoped by an id list built in Kotlin, which points to vectors living outside the relational schema with no shared filter. Needs confirming (not yet audited). |
| W10 | `PersonalEntities.kt:125-127` | Low | Location fixes are deleted after 30 days with no rollup kept in the database (place/visit clustering is computed by `PlaceAnalyzer`; persistence not yet audited). |
| W11 | `PersonalIndexEntity.kt:21-26` | Low | `personal_index.text` duplicates most of `ingested_items.body`: roughly double storage for text. |
| W12 | `AppDatabase.kt:203-211` | Low | The doc comment "v13 → v14" sits on `MIGRATION_14_15`; `MIGRATION_13_14` has none. |
| W13 | `AppDatabase.kt:16-23` | Low | Chats, agent state, plugins and bulk collected data share one file and one write lock. Bulk indexing can stall the chat UI. |
| W14 | `MessageEntity.kt:6` | To verify | `messages` declares no index on its `@Entity` line. If messages are loaded by session id this is a full scan. Body not read. |

## 3. Target design

Design rule: one encrypted SQLite file owned by the Rust core, with the vector index and the keyword index inside it. That keeps a single key, a single transaction boundary, and one code path for Android and iOS.

### 3.1 Layers

**Raw layer (bronze), append-only.**

- `raw_event(id, source, source_key, observed_at, event_time, payload BLOB, payload_hash, schema_ver)`
- One row per observation. A changed source record gets a new row with the same `source_key` and a new `payload_hash`. Nothing is updated in place.
- `payload` is the collector's record as it arrived (compact binary or JSON, zstd-compressed).
- Retention is per source (for example location fixes 30 days as today, SMS forever). Deleting raw rows is the only destructive operation and is driven by a user setting.

**Cleaned layer (silver), one item model.**

- `item(id, raw_id, source, kind, event_time, thread_id, direction, author_person_id, text, title, lang, app, content_hash, dedup_of, deleted)`
- `item_person(item_id, person_id, role)` for sender, recipients, mentions.
- `chunk(id, item_id, ordinal, text, token_count)` for long items (documents, email, imported chats). Short items are a single chunk.
- Normalisation: Unicode NFKC, Arabic letter folding (alef forms, ta marbuta, tatweel, diacritics), Arabizi digits kept as typed, phone numbers to E.164, email addresses lower-cased.
- Deduplication: `content_hash` over normalised text + person + time bucket. An SMS that is also seen as a notification collapses to one item (`dedup_of`).
- Language tag per item (ar, ary, fr, en, mixed) by a small detector in Rust (library to verify, for example `whatlang` or `lingua`; Darija support to verify, a script + word-list rule may be needed).

**Serving layer (gold), built for tools.**

- `person_day(person_id, day, counts, last_item_id, summary)`
- `day_rollup(day, counts per source, top people, top apps, places, summary)`
- `topic(id, label, centroid)` and `item_topic(item_id, topic_id, score)`
- `person_profile(person_id, first_seen, last_seen, channels, cadence, summary)`
- `summary(id, scope_kind, scope_key, period_start, period_end, text, model, source_watermark)`. Today's `digests` map onto this.
- Tools read the serving layer first and fall to hybrid search only when it has no answer. That is where most of the speed gain comes from: "what did X and I talk about last week" is one indexed read.

### 3.2 Entity layer

- `person(id, display_name, is_self, merged_into)`
- `person_handle(person_id, kind, value_norm, value_raw, source, confidence)` with kind in phone, email, app handle, display name.
- Resolution in order: exact normalised phone or email match; contact-book link (one contact with several handles joins them); display-name match only inside the same app, flagged low confidence and never auto-merged across channels.
- Merges are recorded, not destructive (`merged_into`), so a wrong merge can be undone.
- A contacts collector does not exist as a table today (section 1.2). Whether contacts are read live from the system provider is not yet audited.

### 3.3 Hybrid search

- Keyword: SQLite FTS5 over `chunk.text` with the `unicode61` tokenizer with diacritics removed, plus a second trigram table for names, numbers and Arabizi. Availability of FTS5 and the trigram tokenizer in the SQLCipher build used: to verify.
- Vector: one row per chunk in the vector table, keyed by `chunk.id`, with `source`, `event_time` and `person_id` available for filtering.
- Query plan in the core:
  1. Parse filters (time range, person, source) from tool arguments, not from free text.
  2. Run FTS5 BM25 top 100 and vector top 100, both with the same filter.
  3. Fuse with reciprocal rank fusion, add a mild recency boost, collapse by thread.
  4. Return top k chunks with item ids, people and times, so the model can cite.
- Signatures (names only):
  - `search(query: String, filter: Filter, k: u32) -> Vec<Hit>`
  - `Filter { since, until, person_ids, sources, thread_id, lang }`
  - `person_lookup(text: String) -> Vec<PersonMatch>`
  - `day_summary(day: Date) -> DayRollup`
  - `person_timeline(person_id, since, until, limit) -> Vec<ItemRef>`

### 3.4 Embedded vector index candidates

| Candidate | What it is | For | Against | Status |
|---|---|---|---|---|
| **sqlite-vec** | SQLite extension, vectors in `vec0` virtual tables, exact search, int8 and binary quantisation | Lives inside the SQLCipher file so vectors are encrypted with the same key; SQL filters; small C code; Rust crate for static linking | Brute force, so latency grows linearly; behaviour when statically linked into SQLCipher: to verify; metadata-filter columns in the pinned version: to verify | Exists |
| usearch | HNSW library with Rust bindings | Fast at millions of vectors, small | Index is its own file, not encrypted, so it needs a wrapper; filtering is by callback | Exists |
| LanceDB / Lance | Columnar lakehouse format with vector index, Rust native | Closest to a real "lakehouse" | Large dependency tree and binary size; encryption at rest and mobile builds: to verify | Exists |
| hnsw_rs | Pure Rust HNSW | No C dependency | Same encryption problem as usearch; persistence format to verify | Exists, to verify fitness |
| ObjectBox | Embedded database with vector search | Mobile first | Not Rust, separate store and key, licence to verify | Exists |
| tantivy (keyword only) | Rust search engine | Better ranking than FTS5 | Unencrypted segment files | Exists |

**Recommendation: sqlite-vec inside the SQLCipher database**, exact search over int8 vectors with a binary-quantised first pass once the store passes about 300k chunks. Reason: encryption and filtering come for free, and a phone's corpus is small enough for exact search. Keep usearch as the fallback behind the same `VectorIndex` trait if measured latency is over budget.

### 3.5 Embedding model candidates

The data is mixed Arabic, Darija, French and English, so the model must be multilingual.

| Candidate | Dim | Size (approx.) | Notes | Status |
|---|---|---|---|---|
| **multilingual-e5-small** | 384 | about 118M params, about 120 MB at int8 | Good multilingual baseline, needs "query:"/"passage:" prefixes | Exists; Darija quality to verify |
| EmbeddingGemma 300M | 768, truncatable to 256 | about 300M params | Built for on-device, 100+ languages | Exists; licence terms and Darija quality to verify |
| paraphrase-multilingual-MiniLM-L12-v2 | 384 | about 118M params | Older, weaker on retrieval | Exists |
| bge-m3 | 1024 | about 570M params | Strong, too heavy for background use on a phone | Exists |
| gte-multilingual-base | 768 | about 305M params | To verify on mobile | Exists, to verify |
| all-MiniLM-L6-v2 | 384 | about 23M params | English only, not suitable | Exists |

Runtime options: the vendored llama.cpp (already in the repo as `llama.cpp-vendor`) can run embedding models in GGUF form, which avoids a second inference runtime; support for the BERT-family architecture in the vendored revision is to verify. Alternative: ONNX Runtime through the `ort` crate (Android and iOS builds to verify).

**Recommendation: multilingual-e5-small, int8, 384 dimensions, run through the vendored llama.cpp**, with EmbeddingGemma at 256 dimensions as the upgrade on high-end devices. Before committing, build a 200-query evaluation set from synthetic Darija/French/Arabic messages and compare the two.

Record `embed_model_id` and `embed_dim` per vector so two models can coexist during re-embedding.

### 3.6 Incremental ingestion and re-embedding

- Per-collector watermark table: `ingest_cursor(source, cursor, updated_at)`.
- Pipeline stages are idempotent and keyed by ids: raw → item → chunk → fts → vector → rollups. Each stage keeps its own high-water mark, so a crash resumes where it stopped.
- `work_queue(stage, target_id, priority, attempts)`; newest items first, as the current indexer already does (`PersonalIndexEntity.kt:34`).
- Re-embedding after a model change: new vectors are written under the new `embed_model_id`; search uses the old model until coverage passes a threshold, then switches; old vectors are dropped after the switch.
- Rollups are recomputed only for the (person, day) pairs touched by new items.

### 3.7 Storage and battery budget

Estimates, to be measured on a real device:

| Item | Assumption | Size |
|---|---|---|
| Chunks | 200k items, 1.3 chunks each = 260k | |
| Vectors, float32 384d | 1,536 bytes each | about 400 MB (too much) |
| Vectors, int8 384d | 384 bytes each | about 100 MB |
| Vectors, binary 384d (first pass) | 48 bytes each | about 12 MB |
| FTS5 index | about 30 to 50% of text size | tens of MB |
| Raw payloads, compressed | | tens of MB |

- Target ceiling: 250 MB for the whole store on a typical device, with a user-visible size figure and a "keep last N months searchable" setting that drops vectors (not raw data) for older items.
- Embedding runs only while charging and idle, in batches, and stops on thermal or battery signals. Fresh items (last 24 hours) may be embedded in small batches on battery so today's data is searchable.
- Query-time cost: one short embedding plus one scan. Budget: under 150 ms end to end at 260k chunks; to measure.
- How background work is scheduled today is not yet audited.

### 3.8 Encryption and on-device guarantees

- One SQLCipher file holds raw, cleaned, serving, FTS and vectors. No sidecar index files.
- The key stays where it is today (Android Keystore-backed, via `SecurityUtils`; iOS Keychain for the future port). The platform passes the key to the core at open; the core never persists it and zeroises it on close.
- No network code in the storage or search modules. The storage crate has no HTTP dependency, enforced by a dependency check in review.
- No user content in logs: the core logs ids, counts and timings only. Error types carry no text payloads.
- Temporary files: SQLite temp store set to memory so no plaintext spills to disk.
- Nothing here touches networking, Tor/proxy, catalogue signing or security config. Delivery of the embedding model file is an open question (section 6) and is not designed here.

### 3.9 Rust core implementation

- New modules in `core-rs/src` (names only): `store/` (open, migrations, key handling), `ingest/` (raw → item), `entity/` (people), `search/` (FTS, vectors, fusion), `rollup/`, `embed/` (trait + backend).
- Crates: `rusqlite` with the bundled SQLCipher feature (Android NDK and iOS builds, and OpenSSL vs. platform crypto choice: to verify); `sqlite-vec`; `zstd`.
- Traits: `Embedder { fn embed(&self, texts: &[&str], kind: EmbedKind) -> Vec<Vec<i8>> }`, `VectorIndex { upsert, delete, search }`.
- Boundary: the existing hand-written JNI layer (`jni_api.rs`) gets a small set of calls (`store_open`, `ingest_batch`, `search`, `person_lookup`, `day_summary`, `run_maintenance(budget_ms)`). For iOS the same functions are exposed through a C ABI or UniFFI (choice open).
- Collectors stay native on each platform because they depend on platform APIs. They hand batches of raw records to the core and do nothing else.
- Two SQLCipher builds in one process (the Kotlin one used by Room and the one linked into Rust) can clash on symbols: to verify early, since it decides whether Room and the core can coexist during migration.

## 4. Migration plan

Principle: additive first, dual-write second, switch reads third, remove last. The old tables stay intact until a verified export exists.

| # | Task | Target files | Acceptance criteria |
|---|---|---|---|
| M0 | Finish the audit: collectors, readers/tools, existing vector path, `SecurityUtils`, Rust `index.rs` | this document | Every "not yet audited" line is replaced by a file:line fact |
| M1 | Turn on schema export and add migration tests for 2→15 | `app/build.gradle.kts`, `AppDatabase.kt`, new `app/src/androidTest/.../MigrationTest.kt` | Schema JSON for v15 is committed; a test opens a v2 fixture and migrates to v15 with data intact |
| M2 | Remove the destructive fallback | `AppDatabase.kt:286` | Opening a database with an unknown version fails loudly and leaves the file untouched; covered by a test |
| M3 | Fix quarantine: only on a confirmed wrong-key error, same timestamp suffix on sidecars, check rename results | `AppDatabase.kt:235-266` | A simulated I/O error does not move the file; two quarantines in a row leave two complete file sets |
| M4 | Spike: rusqlite + SQLCipher + sqlite-vec + FTS5 built for Android arm64 and iOS, next to Room's SQLCipher | `core-rs/Cargo.toml`, `scripts/build-rust-android.sh`, new `core-rs/src/store/mod.rs` | A test on device creates an encrypted file, inserts 10k vectors, runs FTS and vector queries; binary size delta reported |
| M5 | Core store with its own versioned migrations (raw, item, chunk, person tables) | `core-rs/src/store/*` | Rust unit tests create and upgrade the schema; reopening with a wrong key fails without changing the file |
| M6 | Backfill: copy `ingested_items` into `raw_event` and `item`, keeping old ids in a mapping table | `core-rs/src/ingest/*`, new Kotlin `LakehouseBackfill` worker | Row counts per source match; a re-run adds zero rows; old tables unchanged |
| M7 | Dual-write: collectors also send batches to the core | collector files (to be listed in M0), `jni_api.rs` | For a week of test data, new and old stores hold the same items |
| M8 | Entity layer: handles, normalisation, resolution, undoable merges | `core-rs/src/entity/*` | Test set of SMS/call/email records for the same person resolves to one `person`; a merge can be undone |
| M9 | FTS5 index and keyword search behind the existing search tool, feature-flagged | `core-rs/src/search/*`, the Kotlin search caller (to be found in M0) | An item older than the current candidate limit is found by keyword; Arabic with and without diacritics matches |
| M10 | Embedder + vector table + incremental embedding worker | `core-rs/src/embed/*`, `core-rs/src/search/*`, Kotlin worker | Backfill runs only while charging; interrupt and resume loses nothing; vector count equals chunk count |
| M11 | Hybrid search with filters and fusion; evaluation set | `core-rs/src/search/*`, `core-rs/tests/search_eval.rs` | Recall@10 on the evaluation set is higher than the current search; p95 latency within budget on a mid-range phone |
| M12 | Move document chunks and their vectors into the same index | `KnowledgeDao.kt` callers, `ChunkEntity.kt`, `DocumentEntity.kt` | Per-chat document search returns the same top results as before using a filter instead of an id list |
| M13 | Serving rollups and tool endpoints (`day_summary`, `person_timeline`, `person_profile`) | `core-rs/src/rollup/*`, `core-rs/src/toolcall.rs`, tool definitions in Kotlin | Tools answer from rollups without a full search; rollups update only for touched person-days |
| M14 | Switch reads to the core; keep old tables read-only for one release | readers found in M0 | Feature flag on by default; a fallback flag restores old reads |
| M15 | Retire `personal_index` and move `ingested_items` to an archive export | `AppDatabase.kt` (version 16 migration), `PersonalIndexEntity.kt` | Migration is tested; an export of the old tables is verified before any drop |

Chats, agent state, projects and plugins can stay in Room for now. They join the search index as items (M12 style) without moving their tables.

## 5. Product ideas using data already collected

| # | Idea | What it does | Data | Layer | Privacy note |
|---|---|---|---|---|---|
| 1 | Person card | One screen per person: last contact on each channel, open questions, recent topics | SMS, calls, email, notifications | Entity + serving | Built and shown on device only; hidden behind app lock |
| 2 | "Who am I forgetting" | Lists people whose usual contact rhythm has lapsed | SMS, calls | Serving (person cadence) | No message text needed, only counts and dates |
| 3 | Promise tracker | Finds "I'll send it tomorrow" style commitments, in both directions, and turns them into to-dos | SMS, email, notifications | Cleaned + todos | Extraction by the local model; user confirms each to-do |
| 4 | Missed-call follow-up | After a missed call, shows what the caller last wrote and offers a draft reply | Calls, SMS | Entity + cleaned | Draft is never sent automatically |
| 5 | Bills and renewals | Detects amounts and due dates in bank and operator SMS and email | SMS, email | Cleaned + serving | Amounts stay in the encrypted store; no account numbers in summaries |
| 6 | Delivery and booking timeline | Groups codes, tracking and booking messages per order or trip | SMS, email, notifications | Topic rollups | One-time codes stay excluded from the index, as today |
| 7 | Day replay | A timeline of one day: places, calls, messages, apps, steps | Location, calls, SMS, usage, health | Serving (day rollup) | Location beyond 30 days is kept only as place names if the user opts in |
| 8 | Ask with sources | Answers with tappable citations to the exact messages | All text sources | Hybrid search | Citations open local items only |
| 9 | Notification triage | Learns which apps and senders the user acts on, and digests the rest | Notifications, usage | Serving | Model of habits stays local and can be reset |
| 10 | Focus and sleep patterns | Relates late-night phone use and message volume to sleep and steps | Usage, health | Serving (day rollup) | Health-derived insights never appear in notifications |
| 11 | Place-aware reminders | "Next time you are near X" using the places already clustered | Location, todos | Serving | Uses stored places, no new location permission and no geocoding calls |
| 12 | Document finder | Finds a file by what it says or who sent it, across files and email attachments | Files, email, documents | Hybrid search + entity | Works on the local index; files are not copied |
| 13 | Weekly review | A weekly summary per project and per key person, built from daily rollups | Summaries, projects, chats | Serving | Built from rollups, so raw text is not re-read by the model |
| 14 | Conversation catch-up | For a busy group chat, "what did I miss since I last looked" | Notifications, imported chats | Cleaned (thread) + summaries | Per-thread opt-out |
| 15 | Language-aware reply drafts | Drafts in the language and register used with that person (Darija, French, Arabic) | SMS, email | Entity + cleaned (lang) | Style profile stored per person on device, deletable |
| 16 | Memory hygiene | Shows what the agent remembers and where each fact came from, with delete | Agent memories, items | Serving + lineage | Deleting a source item removes derived facts |

## 6. Open questions

1. Where do today's vectors live and which model produces them? (Not yet audited; decides whether M10 is a migration or a first build.)
2. Can the Rust-linked SQLCipher coexist with the Kotlin SQLCipher library in one process, or must both use one native library?
3. Does the SQLCipher build in use include FTS5 and the trigram tokenizer?
4. Does the vendored llama.cpp revision run BERT-family embedding models, and at what speed on a mid-range phone?
5. How is the embedding model file delivered? The catalogue and its signing are out of scope for this job, so this needs an owner decision.
6. How does `SecurityUtils.getDatabasePassphrase` behave when the Keystore key is lost (restore to a new phone, biometric reset)? This decides how W2 should be fixed.
7. Are contacts collected at all today, or only resolved at collection time into `sender`?
8. Which conflict strategy do collectors use on `sourceKey`, and are edited or deleted source records tracked?
9. Retention: is 30 days for location a product decision or a size workaround? Should place-level history be kept longer?
10. Is there an iOS app yet, and does it use a different store?
11. Android backup rules: is the database excluded from cloud and device-to-device backup? (Not yet audited.)
12. Darija: is there any evaluation data to judge embedding and language-detection quality, or must it be created?
13. What is the "library" store named in the brief? No table with that name was seen.
