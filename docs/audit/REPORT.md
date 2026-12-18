# Alal: fixes, Rust core and resource estimate

Branch `rust-core` (local only, nothing pushed), from `feature/personal-data-and-summaries` at `9d59b438` (v1.6.49).
Now at v1.6.54 (versionCode 215). The full list of findings is in [AUDIT.md](AUDIT.md).

**Short answer on the Rust gain.** The code that moved to Rust runs 2 to 5 times faster and creates 95% less
garbage or better (measured on a desktop JVM, not on a phone). That code is a small part of what the app spends:
the model (llama.cpp, C++) uses almost all the RAM, CPU and battery, and Rust does not change it. For the whole
app, expect about 1–5% less CPU and battery per chat turn on a low-end phone and 0–2% on a flagship, and a wait
before the answer starts that is 1–3 seconds shorter on a low-end phone when phone data is searched. The larger
wins for low-end phones in this branch come from the fixes, not from the language.

Nothing here was run on a real phone. Every figure for a phone is an estimate.

## 1. Status

| Check | Result |
|---|---|
| `assembleDebug` | Passes |
| `testDebugUnitTest` | 223 tests, 0 failures, 1 skipped (the benchmark, which runs only with `-Pbench=true`). Baseline was 205 tests. |
| `assembleRelease` (R8) | Passes; APK is unsigned |
| `cargo test` in `core-rs` | 29 pass |
| Tests with `-PrustCore=false` (Kotlin only) | 223 tests, 0 failures, 14 skipped (the parity tests and the benchmark) |
| On a device | Not run |

The six "Rust core module" commits were not built one by one. The state after them was built and tested.

## 2. Fixes made

All in the existing languages (Kotlin and the C++ JNI layer), commit `4198af42`, unless noted.

| Finding | Fix |
|---|---|
| C1 | A conversation longer than the context no longer drops the newest turns or overruns the context. The oldest turns are dropped first, room is kept for the answer, and a prompt that still cannot fit returns a clear error. |
| C2 | Stop pressed during the document, web or phone-data lookup now stops the turn. |
| C3 | Stop followed by a quick re-send no longer mixes two answers. Each generation writes only to its own message. |
| C4 | Encrypted preferences are opened once and cached, instead of at least five times on the main thread at start-up. |
| H1 | Stop works while the prompt is being evaluated (llama.cpp abort callback). |
| H2 | A chat-template error in a custom model returns an error message instead of terminating the app. |
| H3 | Downloads go to a `.part` file, are checked for length, and are renamed only when complete. A cancelled download no longer counts as a model. |
| H4 | Custom model ids `.` and `..` are rejected (deleting one removed every model). |
| H5 | New chat, switch chat, delete chat and clear all stop a running generation. |
| H6 | A failed generation is saved as a failed turn, so Regenerate works. |
| H7 | A duplicate custom-model id is rejected (it crashed the Hub on every open). |
| H8 | The database key is written to disk before the database is created. |
| H9 | An SMS to a name that matches several contacts is refused, with the matches listed, instead of going to the first one. |
| H10 | Summary batches are sized from the context the model was loaded with. |
| H11 | A failed model load frees the model. |
| H12 | Hardware acceleration is on app-wide (`69dc9a4d`, v1.6.52). **Not tested on a real low-end device.** |
| H13 | Models too big for the phone are greyed out with the reason, in the model picker and the Hub (`3a555c30`, v1.6.53). A model fits when its estimated RAM is no more than total RAM minus a reserve of one quarter, at least 1 GB. The picker used to hide such models. |
| H17 | Ranking moved to Rust (section 3). The scan of up to 5,000 rows per message remains. |
| H22 | Stripe and PayPal SDKs removed with the donation screen, its entry points, the Stripe start-up call and the exported PayPal activity (`d67ded4d`, v1.6.54). Both gateways only had placeholder keys, so the screen could not take a payment. |
| M1 | Generation length is clamped to the context size. |
| M4 | The smart-context gate now receives the raw BM25 score it was written for. |
| M5 | The download service no longer stops while a new download is starting; its state maps are thread-safe. |
| M8 | Neural speech stops when the audio track dies instead of waiting forever. |
| M9 | Credible-source matching uses whole host labels (`microsoft.com` no longer matched `ft.com`). |
| Low | `llama_batch` is freed; the batch size follows the context; the stop flag is atomic; the summariser no longer logs exception text. |

## 3. Improvements made

**Rust core** (`core-rs`, commits `80b52d41` to `ac6bca49`, v1.6.51). Compose UI, Android glue, llama.cpp and
sherpa-onnx are unchanged.

| Module | What moved |
|---|---|
| 1 | Document chunking and BM25 ranking |
| 2 | Personal index text and recency ranking |
| 3 | Smart-context decision, source hints, context packing |
| 4 | MCP tool-call parsing |
| 5 | Digest parsing, noise filter, to-do matching, summary chunks |
| 6 | Prompt builder |

- One library, `libalal_core.so`, called through plain JNI. No network code, no logging, no file access.
- The Kotlin versions are kept. If the library is missing or a call fails, the app uses Kotlin for the rest of
  the run. `-PrustCore=false` builds without Rust.
- 13 parity tests compare the Rust and Kotlin results on the same inputs.
- `scripts/build-rust-android.sh` builds any crate for Android ABIs; Gradle calls it. The library builds for
  arm64-v8a, armeabi-v7a and x86_64 and is 16 KB page aligned. Only arm64-v8a is packaged, as before.
- Building now needs Rust, `cargo-ndk` and the Android Rust targets on the build machine.

**Known differences from Kotlin**, accepted: text cut through the middle of an emoji gives U+FFFD instead of a
lone surrogate; a malformed `\uXXXX` in a tool call is rejected instead of guessed.

## 4. Suggested, not done

Ordered by expected benefit on a low-end phone.

1. Reuse the KV cache between turns (M2). Today the whole conversation is re-evaluated on every message. This is the largest remaining CPU and battery cost outside generation.
2. Thread count from performance cores (M6), CPU variants for dotprod and i8mm (M7), and fewer threads when the phone is hot. Needs device benchmarks.
3. Lower the default context for small models (8,192 today, including the model aimed at 4 GB phones); reload the model when the context size changes (H20).
4. Replace the per-message scan with SQLite FTS5 or a persistent index in the Rust core; add the missing database indices (M12).
5. Move start-up I/O off the main thread (H18); add Baseline Profiles; upgrade Compose.
6. Streaming UI: stop re-parsing the whole message as markdown every 100 ms (H21).
7. Digest worker as a foreground job with checkpoints (H14); skip runs with nothing new (M14); budget the merge pass (M15).
8. One retention limit for collected rows (H15); size caps for files and chat imports (H16).
9. Regenerate with its context (H19).
10. Resumable downloads with a free-space check.
11. Make neural voice an on-demand download: `libsherpa-onnx-jni.so` is 6.7 MB of the 23.9 MB release APK.
12. 32-bit phones: the llama build refuses armeabi-v7a, so phones with a 32-bit Android cannot install the app.
13. Remove the destructive database migration fallback; export schemas and test migrations.
14. Screen reader: per-app allowlist (M22). Request the notification permission (M23).
15. The rest of the medium list in AUDIT.md (M3, M10, M11, M13, M16–M21, M24).

## 5. Open issues

- No device testing. In particular: hardware acceleration on a low-end GPU, the new context trimming with real models, Stop during prompt evaluation, the grey-out thresholds on 3–4 GB phones.
- The RAM reserve for the grey-out (a quarter, at least 1 GB) is a rule of thumb. It does not look at free RAM or at the chosen context size.
- Removing the SDKs also removed "Donate to Support" from the drawer and the heart button. Restoring donations means a new integration with real keys.
- Commits are authored by the repo's configured identity, `yassenn`. The project rules name "YE". I did not change the git config.
- `app/libs/sherpa-onnx-static-link-onnxruntime-1.12.21.aar` is git-ignored and was copied in from another local checkout (SHA-256 matches the pinned value). A fresh clone needs it.
- The release APK is unsigned.

## 6. Resource estimate

### What was measured

Build machine, desktop JVM, Kotlin path against Rust path, same inputs (`RustCoreBenchmark`, `-Pbench=true`).

| Operation | Kotlin | Rust | Time | Java heap allocated |
|---|---|---|---|---|
| Rank 5,000 phone items of about 1 KB (one chat message) | 427.5 ms, 166.3 MB | 86.8 ms, 0.06 MB | 4.9× faster | 99.9% less |
| Rank 300 items | 24.2 ms, 10.0 MB | 5.0 ms, 4 KB | 4.8× faster | 99.9% less |
| Chunk a 40,000-word document | 31.4 ms, 8.4 MB | 10.0 ms, 0.3 MB | 3.1× faster | 96% less |
| Build index text, 200 items | 6.1 ms, 1.9 MB | 2.1 ms, 0.2 MB | 2.9× faster | 90% less |
| Smart-context decision | 0.039 ms | 0.007 ms | 5.6× faster | – |
| Tool-call parse | 0.017 ms | 0.009 ms | 1.9× faster | – |
| Digest parse | 0.188 ms, 97 KB | 0.063 ms, 17 KB | 3.0× faster | 82% less |

The Rust side makes a short-lived native copy of the texts it is given (a few MB for 5,000 items), which the
heap column does not count. A phone's runtime (ART) and cores differ from a desktop JVM, so the ratios on a
phone may be higher or lower.

APK, release, unsigned, measured:

| | Baseline v1.6.49 | Now v1.6.54 | Change |
|---|---|---|---|
| Release APK | 28.04 MB | 23.93 MB | −4.11 MB (−14.7%) |
| Dex, uncompressed | 11.3 MB | 7.3 MB | −4.0 MB |
| Native libraries, uncompressed | 36.3 MB | 38.0 MB | +1.6 MB (`libalal_core.so`) |

### Estimates

Ranges, not promises. "Rust" is the effect of the Rust core alone. "Branch" adds the fixes.

| | Low-end (2–4 GB RAM, slow cores) | Flagship (8 GB+, fast cores) |
|---|---|---|
| **RAM, Rust** | Peak RAM with a model loaded: 0–2% lower. The model is 1–3 GB and unchanged. The gain is less garbage: up to about 160 MB of short-lived allocations avoided per message when 5,000 phone items are searched, so fewer GC pauses and less risk of an out-of-memory during a lookup. | Under 1% of peak RAM. GC pauses were already short. |
| **RAM, branch** | Failed loads no longer leave a model in memory (H11). Too-big models are blocked before they thrash. Hardware acceleration adds a few MB of GPU memory. | Same, less visible. |
| **CPU, Rust** | 2–5× in the moved code. Wait before the answer starts: about 1–3 s shorter with phone data on and a full index, 0.1–0.3 s with documents only. Whole chat turn: 1–5% less CPU time, because generating 200 tokens at 2–5 tokens/s takes 40–100 s. | 2–5× in the moved code; 0.1–0.4 s per turn; 0–2% of a turn. |
| **CPU, branch** | Hardware acceleration moves drawing off the CPU cores the model uses; expected to help token speed while streaming, size unknown until measured. | Small. |
| **Battery, Rust** | Follows CPU: 1–5% per chat turn that searches phone data, about 0% otherwise. Background digests are almost all model time: under 1%. | 0–2%. |
| **Battery, branch** | Stop now really stops (C2, H1, H5); before, a "stopped" answer could run to the end with no UI. Saves a full generation each time it happened. | Same. |
| **APK size, Rust** | +0.69 MB download, +1.61 MB installed. The Kotlin copies stay as the fallback, so nothing is saved in dex. | Same. |
| **APK size, branch** | −4.11 MB (−14.7%), measured, from removing the payment SDKs. | Same. |
| **Startup, Rust** | None. The library loads on first use, a few ms. | None. |
| **Startup, branch** | Encrypted preferences opened once instead of five or more times, and no Stripe init: roughly 100–400 ms. | Roughly 30–100 ms. |

### What limits the gain

- Inference is llama.cpp. Model RAM, tokens per second, heat and most of the battery are set by the model size, the quantisation, the context size and the thread count. Rust changes none of them.
- Moving more Kotlin to Rust has little left to win. The larger remaining wins are items 1 to 4 of section 4.
- Low-end phones gain more than flagships from this branch because their garbage collector and their slow cores made the old ranking path expensive, and because the stop, download and model-fit fixes matter most where RAM and CPU are short.
