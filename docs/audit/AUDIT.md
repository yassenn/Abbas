# Alal audit

Base: `feature/personal-data-and-summaries` at `9d59b438` (v1.6.49, versionCode 210).
Scope: every Kotlin source under `app/` (134 files, about 23,000 lines), the `llama` JNI module, the build files and the manifest. `llama.cpp-vendor` and the sherpa-onnx AAR were reviewed only for how they are configured and called.

Method: all files were read in full. Each finding below was checked against the code path it names. Nothing was run on a phone, so anything that needs a device to confirm is marked **unverified**.

Severity:

- **Critical**: crashes the app, loses data, or does something the user explicitly cancelled.
- **High**: wrong results, wasted battery or likely failure on low-end phones.
- **Medium**: real defect with a narrower trigger or a smaller cost.
- **Low**: minor, or needs unusual input.

File references are relative to `app/src/main/java/ai/alal/app/` unless they start with `llama/` or `app/`.

## 1. Baseline

Measured on this machine (x86_64 Linux, JDK 17, NDK 27.1) before any change.

| Item | Value |
|---|---|
| Debug APK (arm64-v8a only) | 55.2 MB |
| Release APK, unsigned, R8 + resource shrinking (arm64-v8a only) | 28.0 MB |
| Unit tests | 205 tests, 0 failures, 1.03 s total |
| Slowest test class | `ModelDownloaderProgressTest` 0.51 s; all others under 0.1 s |
| Debug build + tests, cold | 2 min 53 s |
| Release build | 5 min 2 s |
| ABIs shipped | arm64-v8a (x86_64 only with `-PincludeX86=true`) |
| Permissions declared | 23 |

Native libraries in the release APK (arm64-v8a):

| Library | On disk | Compressed in APK |
|---|---|---|
| `libsherpa-onnx-jni.so` (neural voice) | 18.3 MB | 6.7 MB |
| `libsqlcipher.so` | 5.8 MB | 2.4 MB |
| `libllama-common.so` | 4.3 MB | 1.6 MB |
| `libllama.so` | 3.9 MB | 1.4 MB |
| `libggml-cpu.so` | 1.6 MB | 0.6 MB |
| `libggml-base.so` | 1.2 MB | 0.5 MB |
| `libomp.so` | 1.0 MB | 0.3 MB |
| `libggml.so` | 0.1 MB | 0.06 MB |
| `libalal-llama.so` (JNI glue) | 0.06 MB | 0.03 MB |
| **Native total** | **36.3 MB** | **13.1 MB** |

Dex in the release APK: 11.3 MB on disk, 5.1 MB compressed. `extractNativeLibs="true"` means the 36 MB of native code is stored twice on the phone (inside the APK and extracted).

Allocation-heavy and CPU-heavy paths found by reading (not profiled):

| Path | Why it is expensive |
|---|---|
| `repository/Retrieval.kt` `Bm25.rank` | Every query lower-cases, regex-splits and stems every document, and builds a set and a count map per document. |
| `personal/index/PersonalIndex.search` | Loads up to 5,000 index rows (about 1 KB each) per chat message and re-tokenises all of them. `ChatViewModel` can call it twice per message. |
| `viewmodel/ChatViewModel.kt` streaming loop | `fullContent += chunk` per token is quadratic. Every 100 ms the whole reply is re-scanned for thinking markers and tool calls. |
| `ui/ChatScreen.kt` message bubble | The whole streaming reply is re-parsed as markdown on every update. |
| `data/SecurityUtils.getEncryptedPrefs` | Builds a new `EncryptedSharedPreferences` (Keystore plus Tink) on every call. Called at start-up, in composition and per accessibility event. |
| `PersonalSummarizer.formatItem`, `PersonalIndexText.build`, `DigestParser`, `ChatContextBuilder.parseTimeRange`, `TextChunker.chunk` | A `SimpleDateFormat` or `Regex` is created per item, per line or per call. |
| `repository/DocumentTextExtractor`, `personal/ChatImporter` | Whole files (up to 32 MB) are read into memory, then copied into a `String`, then parsed into a DOM. |
| `personal/ScreenReaderService.collect` | One IPC per accessibility node, on the main thread. |
| `llama/src/main/cpp/llama_jni.cpp` `submitMessages` | The KV cache is cleared and the whole conversation is re-evaluated on every turn. |

## 2. Findings

### Critical

| ID | Where | Problem | Suggested fix |
|---|---|---|---|
| C1 | `llama/src/main/cpp/llama_jni.cpp` `submitMessages` (overflow branch) and `nextToken` | When the conversation does not fit the context, the loop stops and drops the **newest** turns, including the one being answered. No logits are requested, and the next `common_sampler_sample` hits an assert in llama.cpp and aborts the process. History is capped only at 20 messages; there is no token budget. A long chat, or a large document or phone-data block, crashes the app on send. | Tokenise first, drop the **oldest** turns until the prompt fits with room for the answer, and return an error code if it still cannot fit. |
| C2 | `viewmodel/ChatViewModel.kt` `stopGeneration`, `sendMessage`, `generateInternal` | Stop pressed during the document, web or phone-data lookup does not stop anything: the send coroutine continues and generates the answer after the user cancelled. | Check the turn is still current before starting generation. |
| C3 | `viewmodel/ChatViewModel.kt` `generateInternal` | Stop followed by a quick re-send mixes two turns. The old coroutine writes into the new turn's bubble and saves its text under the new id; the second answer is discarded. Updates never check which message they belong to. | Id-check every update and the final save. |
| C4 | `data/SecurityUtils.kt` `getEncryptedPrefs` | No caching. It runs at least five times on the main thread before the first frame (`AlalApp`, `NetworkPrivacy.init`, `ModelCatalog.init`, `ChatViewModel`, database key), again inside composition, and on every accessibility event in `ScreenReaderService`. Each call is a Keystore round trip. This is the main start-up cost on a slow phone. | Cache one instance per process. |

### High

| ID | Where | Problem | Suggested fix |
|---|---|---|---|
| H1 | `llama_jni.cpp` `submitMessages` | A Stop pressed while the prompt is being evaluated is lost: the stop flag is cleared after prompt evaluation, and prompt evaluation cannot be interrupted. The UI shows "[Interrupted]" while the engine generates up to 2,048–3,072 tokens unseen, holding the inference lock and draining the battery. | Atomic flag that is not cleared after a stop; `abort_callback` on the context. |
| H2 | `llama_jni.cpp` `createContext`, `submitMessages` | Chat-template calls run outside any `try`. A strict template (custom GGUFs; roles must alternate) raises a C++ exception that leaves the JNI function and terminates the process. **Unverified** on a device. | Catch at every JNI entry point and return a status code. |
| H3 | `inference/ModelDownloader.kt`, `LlamaEngineManager.isModelDownloaded` | Downloads write straight to the final file name, with no clean-up on cancel or failure. Any file over 100 MB counts as downloaded, so a download cancelled at 60% is shown as installed and a retry is skipped. | Download to `.part`, check the length, rename when complete. |
| H4 | `data/ModelConfig.kt` `validateCustomModel` | Accepts the ids `.` and `..`. "Delete model" then runs `deleteRecursively()` on `model/..`, removing every downloaded model. | Reject both ids. |
| H5 | `viewmodel/ChatViewModel.kt` `newChat`, `clearAllChats`, `selectSession`, `deleteSession` | None of them stop a running generation. The model keeps decoding with no UI. Switching chat shows the streaming reply inside the other chat; deleting the chat leaves an orphan row that is never shown or removed. | Stop and settle the turn in each of these. |
| H6 | `viewmodel/ChatViewModel.kt` `generateInternal` error path | On a generation error the message is neither saved nor cleared. It blocks Regenerate and vanishes on the next send. The `catch` also swallows coroutine cancellation. | Save the failed turn; rethrow cancellation. |
| H7 | `viewmodel/ChatViewModel.kt` `addCustomModel` | No duplicate-id check. A duplicate id gives duplicate list keys in the Hub and the model picker and crashes; it is saved, so the Hub then crashes on every open. | Reject existing ids. |
| H8 | `data/SecurityUtils.kt` `getDatabasePassphrase`, `data/AppDatabase.kt` | The database key is saved with `apply()` (asynchronous). If the process dies after the database is created but before the key reaches disk, the next start makes a new key, quarantines the database and starts empty. `fallbackToDestructiveMigration()` also wipes on any unmapped version. | `commit()` the key before first use. Remove the destructive fallback and export schemas (not done here: needs migration tests on a device). |
| H9 | `personal/PhoneActions.kt` SMS action | The confirm card shows the name the model wrote. The recipient is resolved only after Confirm, by `LIKE %name%`, taking the first match with a phone number. "Sam" can go to "Samantha (boss)". The SMS is sent silently and cannot be recalled. | Send only on one exact match or one match overall; otherwise refuse and list the matches. Better: resolve before showing the card. |
| H10 | `personal/PersonalSummarizer.kt`, `personal/LocalSummary.kt` | Summary batches are sized from the catalogue context size, not the context the model was loaded with. A user who picked 2,048 gets 12,000-character batches. | Use `activeContext()`. A real token count is better still. |
| H11 | `inference/LlamaEngineManager.kt` load failure path | On a failed load the engine reference is dropped without unloading, so a mapped multi-GB model stays in memory until the process dies. | Shut the engine down in the failure path. |
| H12 | `app/src/main/AndroidManifest.xml` | `android:hardwareAccelerated="false"` for the whole app. All Compose drawing is done on the CPU, competing with inference threads. It dates from the initial commit with no recorded reason. Likely the largest single UI cost on low and mid-range phones. | Remove it and test on real devices. **Not changed here**: it changes rendering everywhere and cannot be checked without a phone. |
| H13 | `inference/LlamaEngineManager.kt` `isDeviceCapable` | Compares total RAM with the model's estimate, with no headroom for the OS, no check of available RAM and no account of the chosen context size. A "4 GB" phone (about 3.7 GB reported) is offered 3.5 GB models, which then thrash or get the app killed. | Gate on a share of total RAM plus available RAM plus the KV-cache size. Product decision: it changes which models are offered. |
| H14 | `personal/PersonalDigestWorker.kt` | Runs full summarisation in a plain worker. On a slow phone this exceeds WorkManager's 10-minute limit; items are only marked summarised at the end, so each run redoes the same work and never produces a digest. | Foreground worker; save progress per batch. |
| H15 | `personal/PersonalSummarizer.kt`, `data/PersonalDao.kt` | Only summarised rows are pruned. With the screen reader or busy notifications the backlog of unsummarised rows grows without limit, and digests are always about stale items. | Age and size limits for all rows. |
| H16 | `repository/DocumentTextExtractor.kt`, `personal/ChatImporter.kt` | Up to 32 MB of text, any size of PDF, and 30 MB chat exports are loaded whole and parsed into a DOM. Out-of-memory is an `Error`, so the `catch (Exception)` blocks do not stop the crash, including in the background worker. | Cap reads; stream; PDFBox temp-file mode. |
| H17 | `personal/index/PersonalIndex.kt`, `repository/Retrieval.kt` | See the baseline table: 5,000 rows re-tokenised per chat message. Seconds of CPU and tens of MB of garbage on a 2 GB phone. Rows beyond the newest 5,000 are silently unsearchable. | Short term: allocation-free ranking in the Rust core. Long term: SQLite FTS5 or a persistent inverted index. |
| H18 | `viewmodel/ChatViewModel.kt`, `PersonalViewModel.kt` | Database open (SQLCipher load, key derivation), Gson parsing, file checks per model and package-manager queries run on the main thread at start-up and on every resume. | Move behind the existing "Initializing" state. |
| H19 | `viewmodel/ChatViewModel.kt` `regenerate` | Passes `lastUserMessage.context`, which is always null, so a regenerated answer loses all document, web and phone context. | Rebuild the context through the send pipeline. |
| H20 | `viewmodel/ChatViewModel.kt`, `LlamaEngineManager.initializeEngine` | Changing the context window never reloads the model (the load returns early for the same model), while budgets are already sized for the new value. The UI says "Model reloads to apply". | Force a reload when the context size changes. |
| H21 | `ui/ChatScreen.kt` | The full streaming message is re-parsed as markdown every 100 ms; cost grows with length. | Plain text for the live tail, markdown for finished blocks. |
| H22 | `app/build.gradle.kts`, `data/PaymentConfig.kt` | Stripe and PayPal SDKs ship although both gateways hold placeholder keys and the donate buttons are disabled. Dex weight, a Stripe init on every launch and an exported PayPal activity, for a feature that cannot work. | Remove, or replace with an external link. Product decision. |

### Medium

| ID | Where | Problem | Suggested fix |
|---|---|---|---|
| M1 | `llama_jni.cpp` | `stop_pos = pos + max_tokens` is never clamped to the context size; on 4,096-token models generation ends silently mid-sentence. | Clamp; report "context full". |
| M2 | `llama_jni.cpp` | The whole history is re-evaluated every turn. | Keep the KV cache and decode only the new suffix. |
| M3 | `llama_jni.cpp` | `add_special` is true for every per-message chunk; a model with `add_bos` gets a BOS token mid-conversation. **Unverified** per model. | Tokenise the full rendered prompt once. |
| M4 | `personal/index/PersonalIndexLogic.kt`, `ContextPolicy.kt` | The ranker returns scores normalised to 0–1.25, but the smart-context gate compares them with `BM25_THRESHOLD = 4.0`. The "bm25" branch can never fire in the app. The unit test passes raw numbers, so it does not catch this. | Return the raw BM25 score as well and gate on it. |
| M5 | `service/DownloadService.kt` | `stopSelf()` is posted unconditionally 2 s after the last job; a download started in that window loses its foreground service. The state maps are plain `HashMap`s written from two threads. | Re-check before stopping; concurrent maps. |
| M6 | `inference/LlamaEngineManager.kt` | Thread count is half the cores, blind to big.LITTLE. On 2 big + 6 little cores two threads land on little cores and stall the rest. | Count performance cores from `cpuinfo_max_freq`. |
| M7 | `llama/build.gradle.kts` | Only baseline ARMv8 NEON kernels are built (`GGML_CPU_ALL_VARIANTS=OFF`). Phones with dotprod or i8mm lose speed. | Turn it on; runtime dispatch is already enabled. Needs device benchmarks. |
| M8 | `voice/neural/NeuralSpeaker.kt` | If `AudioTrack.write` fails (route change, Bluetooth drop), frames are still counted and the wait loop polls every 40 ms forever. | Count frames written; stop on stall. |
| M9 | `repository/WebSearchRepository.kt` `isCredibleSource` | `host.endsWith("ft.com")` makes `microsoft.com` a credible source; `un.org` matches `fun.org`. | Match whole labels. |
| M10 | `data/GenerationSettings.kt`, `ui/GenerationSettingsDialog.kt` | Frequency and presence penalty sliders are saved but never reach the sampler. | Wire them or remove them. |
| M11 | `viewmodel/ChatViewModel.kt` | With thinking on, Max Tokens is raised to at least 3,072 regardless of the context size or the phone's speed. | Scale to the context. |
| M12 | `data/MessageDao.kt`, `data/PersonalEntities.kt` | No index on `messages.sessionId` or `ingested_items.source`; searches are `LIKE '%x%'`; `countsBySource()` re-scans on every insert. | Indices with a migration; FTS. |
| M13 | `personal/ScreenReaderService.kt` | Encrypted-prefs read on every accessibility event before the debounce; node walk on the main thread. | In-memory flags; debounce first. Partly helped by C4. |
| M14 | `personal/PersonalSummarizer.kt` | With scope DAY or WEEK the four-hourly worker re-summarises the same window even when nothing is new. | Skip when there are no unsummarised rows. |
| M15 | `personal/PersonalSummarizer.kt` | The merge pass has no size budget; ten batches produce a prompt larger than the context. | Run it through `SummaryChunker`. |
| M16 | `personal/NotificationCollectorService.kt` | The last five messages of a conversation are stored again with each new one. | Store only messages newer than the last seen. |
| M17 | `personal/LocationTracker.kt` | Below Android 11 a stale last-known fix is stored every 15 minutes. Where no network provider exists GPS is powered 96 times a day. | Single-update request; age limit; battery constraint. |
| M18 | `personal/PhoneCollectors.kt`, `UsageCollector.kt`, `EmailCollector.kt` | Collection cursors advance before the rows are inserted; a failed insert loses them. Watched folders skip files beyond the first 40. | Advance cursors after the insert. |
| M19 | `personal/HealthCollector.kt` | A failed day still advances the cursor and is never retried. | Advance only past successful days. |
| M20 | `repository/KnowledgeRepository.kt` | Document and chunks are inserted without a transaction. | `withTransaction`. |
| M21 | `ui/ChatScreen.kt` | Error screen "Retry" calls `newChat()`, which does nothing there. The composer draft is lost on rotation. No back handling on Hub, Digest, Docs or Donation. | Fix each. |
| M22 | `personal/ScreenReaderService.kt` | Only password fields and 14 packages are excluded; banking apps and private tabs are stored. | Per-app allowlist. |
| M23 | `app/src/main/AndroidManifest.xml` | `POST_NOTIFICATIONS` is declared but never requested; on Android 13+ the download notification is hidden. | Request it when the first download starts. |
| M24 | `repository/Retrieval.kt` stemmer | "phones" becomes "phon" but "phone" stays "phone"; singular queries miss plural documents. | A real stemmer. Changes ranking, so it is a product decision. |

### Low

`llama_batch` is never freed (small leak per model switch). Batching uses a constant 512 instead of the context's batch size. The stop flag is a plain `bool` shared between threads. `PersonalSummarizer.run` logs the exception to release logcat (the only log not behind `BuildConfig.DEBUG`; exception text can carry content). Stale ProGuard keeps (MLC, TFLite) and broad keeps on `javax.mail`, PDFBox and `ai.alal.app.data` limit R8. OpenCL `uses-native-library` entries remain in a CPU-only build. All-day calendar events are formatted in local time. A new `OkHttpClient` is built per web search and per Outlook poll. `SensitiveClipboard` cannot clear the clipboard once the app is in the background (Android 10+). The "Relevant and recent items:" header is not counted in the context budget. `GlobalScope` is used to release the voice engine. Tokenising splits only on non-letters, so Chinese, Japanese and Thai text is one token per sentence.

## 3. Low-end and mid-range device risks

| Risk | Detail |
|---|---|
| RAM | Model gating has no headroom (H13). Nothing handles `onTrimMemory`. Models are memory-mapped with no check of free RAM, so an oversized model thrashes at under one token per second instead of failing cleanly. |
| Context size | 8,192 is the default for most models, including the 0.8B model aimed at 4 GB phones. The KV cache is f16 and allocated up front. |
| CPU | Threads ignore core topology (M6). Only baseline NEON kernels (M7). Software rendering (H12) competes with inference. |
| Thermal | No use of `PowerManager` thermal status. Generation runs at a fixed thread count until the SoC throttles. |
| Storage | No free-space check before a multi-GB download, no resume. Native libraries are stored twice. Voice packs need about twice their size to install. |
| 32-bit phones | arm64 only. `llama/src/main/cpp/CMakeLists.txt` stops on other ABIs. A 32-bit address space cannot map a 2 GB model, so only sub-1 GB models would be realistic. The sherpa AAR does ship `armeabi-v7a`. Many low-end phones have 64-bit CPUs but a 32-bit Android build, so this excludes real devices. |
| Old Android | minSdk 26. No unguarded API use found. Voice input needs Android 12+. |
| 16 KB pages | The llama libraries and the sherpa library are 16 KB aligned. |

## 4. Suggested improvements

Ordered by expected benefit on a low-end phone.

1. Turn hardware acceleration back on (H12) and test.
2. Token-budgeted prompt assembly with KV-cache reuse (C1, M1, M2): fixes the crash, the silent truncation and the per-turn re-evaluation together.
3. A device profile at start-up (RAM class, performance-core count, thermal headroom) that drives model recommendations, context cap, thread count and batch size; reduce threads on `THERMAL_STATUS_SEVERE`.
4. Replace the per-query scan and all `LIKE '%x%'` queries with SQLite FTS5 (SQLCipher ships it) or a persistent index owned by the Rust core.
5. Move start-up I/O off the main thread; add Baseline Profiles; upgrade Compose (the 2023.08 BOM has no strong skipping).
6. Streaming UI: plain text for the live tail; a `StringBuilder` instead of `+=`.
7. Resumable, verified downloads with a free-space check.
8. One retention policy for collected rows, with a visible storage figure.
9. Foreground digest worker with per-batch checkpoints.
10. APK size: make neural voice an on-demand download (18 MB on disk), drop the payment SDKs, narrow the ProGuard keeps, drop `material-icons-extended` for a small icon set.
11. Export Room schemas, add migration tests, remove the destructive fallback.
12. Split `ChatViewModel` (1,610 lines) into models, chat and donation view models; add tests for stop, regenerate and chat-switch races (there are none).
13. Low-RAM mode: thinking off, smaller max-tokens default, a warning before loading a model near the device's RAM.

## 5. Rust migration plan

### What moves and what stays

Compose UI, view models, Room and SQLCipher, collectors (ContentResolver, UsageStats, Health Connect, JavaMail), services, workers and all networking stay in Kotlin. They are Android framework glue; Rust would have to call back into Java for every operation.

llama.cpp and sherpa-onnx stay C++.

Pure logic moves into one Rust crate, `core-rs` (`libalal_core.so`), in this order. Each step keeps the Kotlin implementation as the fallback.

| Order | Rust module | Replaces | Why this order |
|---|---|---|---|
| 1 | `text` | `TextChunker`, `Bm25` in `repository/Retrieval.kt` | Hottest path in the app outside inference (H17). No dependencies. |
| 2 | `index` | `PersonalIndexText.build`, `PersonalRanker.rank` | Built on `text`. Runs per chat message and per indexed item. |
| 3 | `context` | `ContextPolicy.decide`, `ChatContextBuilder.parseSourceHint`, `pack`, `wrap`, `sanitize` | Smart context; runs per chat message. |
| 4 | `toolcall` | `ToolCallParser.parse`, `stripCalls`, `MiniJson` | MCP tool layer: parsing of untrusted model output, where Rust's memory safety and strictness matter most. |
| 5 | `summary` | `DigestParser.parse`, `PersonalSummarizer.isNoise`, to-do normalisation, `SummaryChunker` | Summaries and to-dos. |
| 6 | `prompt` | `PromptBuilder.buildPrompt` | Prompt builder. Small; last because the gain is nil and it only completes the set. |

Not moved, with reasons:

- `splitThinking` and `ToolCallParser.displayText`: called on every UI update with the whole reply. A JNI call that copies the full string each time would cost more than the Kotlin `indexOf`. The right design is an incremental splitter that owns the stream; that is a larger change to the generation loop.
- `ChatContextBuilder.parseTimeRange`, `DigestParser.parseDate`, `McpArgs.parseTime`: need the device time zone rules, which live in the Java runtime. Bundling a time-zone database into the native library would add size for no gain.
- `McpServer` and `PersonalTools`: JSON-RPC dispatch into Kotlin suspend functions that query Room. In Rust every tool call would cross JNI twice.
- `ContextWindow`, `budgetChars`: a few arithmetic lines; a JNI call costs more than the work.
- Session logic in `llama_jni.cpp` (prompt assembly, overflow handling, generation loop): the best long-term candidate for Rust over the llama.cpp C API, but it is the inference path and needs device testing. Proposed as a follow-up.
- Chat import parsers and document extraction: good candidates (streaming parsers would remove H16), but they need zip, JSON and PDF handling in Rust; proposed as a follow-up.

### FFI design

- Plain JNI through the `jni` crate. UniFFI was considered and rejected for now: it adds JNA (about 1.5 MB of dex and native code) and generated bindings for an interface that is a dozen flat functions.
- One Kotlin object, `ai.alal.app.core.NativeCore`, holds the `external` functions. Arguments and results are primitives, `String`, and primitive or `String` arrays. Structured results use fixed, documented layouts (for example ranking returns `[index, score, bm25, ...]` as a `DoubleArray`). No Java objects are constructed from Rust and Rust never calls back into Java.
- The crate holds no state between calls, does no I/O, opens no sockets and does not log.
- Every entry point catches panics and returns `null`. The Kotlin wrapper (`RustCore`) then uses the Kotlin implementation and turns the Rust path off for the rest of the process. The same happens if the library fails to load.
- Flag: `-PrustCore=false` builds without the library (`BuildConfig.RUST_CORE`), and `RustCore.enabled` can be switched at run time.
- Strings cross as JNI modified UTF-8. Length limits in the logic count UTF-16 units, as the Kotlin code does, so limits and truncation points are the same on both paths.
- Build: `cargo-ndk` from a Gradle task, for the ABIs in `abiFilters` (arm64-v8a, plus x86_64 with `-PincludeX86=true`). `armeabi-v7a` builds too and is measured, but is not packaged until llama.cpp supports it in this project. Linked with 16 KB page alignment.
- Tests: Rust unit tests in the crate; Kotlin parity tests that load a host build of the library on the JVM and compare both implementations on fixed and randomised inputs; the existing 205 Kotlin tests run against the Rust path.

### Known behaviour differences to accept

- Text containing unpaired UTF-16 surrogates: Kotlin keeps the broken half, Rust drops or replaces it.
- `\s` in the ported patterns follows the JVM meaning (ASCII white space). Android's ICU regex also treats Unicode spaces as `\s`, so the two Kotlin run times already differ here.
- `\uXXXX` escapes in tool-call JSON accept exactly four hex digits; the Kotlin reader also accepts a sign.
