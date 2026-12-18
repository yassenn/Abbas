# Why replies take long to appear (v1.6.60 investigation, measured in v1.6.61)

Status: host numbers below; **no phone timings yet**. Causes are ranked from reading the
send-to-first-token path.

## Host numbers (v1.6.61)

Machine: 4-core desktop CPU, 3 threads, Q4_K_M models, `scripts/llm-latency-bench.sh`,
6 turns, ~40-word questions, 48 generated tokens per turn. "Before" is the same binary with
prefix reuse off, which is what f37b9bad did (whole conversation re-read every turn).
Host times are not phone times: compare the ratios.

| Model | Follow-up time to first token, before | after | Generation |
|---|---:|---:|---:|
| Qwen3.5 0.8B | 3736 ms | 857 ms (4.4x) | 29 tok/s (unchanged) |
| LFM2.5 1.2B | 4073 ms | 867 ms (4.7x) | 29 tok/s (unchanged) |
| Gemma 4 E2B | did not run (template rejected) / 8402 ms with reuse off | 1374 ms (6.1x) | 13 tok/s |

First question after loading a model, ~300-word system prompt, with the system prompt read
ahead (`--warm`): Qwen3.5 0.8B 3074 ms -> 548 ms, Gemma 4 E2B 6998 ms -> 1224 ms.

What changed in v1.6.61:

- **Gemma 4 chats now work.** Prompts are rendered with the model's own Jinja template in
  one pass (was: llama.cpp's built-in list of template families, one render per message).
  A strict template that refuses the conversation is retried with relaxed roles (system
  text folded into the first user turn, same-role turns merged) before the built-in
  families are tried. This also removes cause 8 (render is 2-17 ms for 6 turns).
- **Prefix reuse did nothing on Qwen3.5 and LFM2.5 in v1.6.60.** They are hybrid models:
  their recurrent state cannot be rolled back, so every follow-up fell back to a full
  re-read (reused = 0). The recurrent state is now snapshotted after the system turn and
  after the last user turn and restored instead. Cost: 0.3 MB (LFM2.5 1.2B) to 38 MB
  (Qwen3.5 0.8B) of RAM for the two snapshots; larger Qwen models will hold more.
- **System prompt is read ahead** after a model loads or the persona changes, so the first
  question waits only for its own words.
- Batch size 512 -> 256: prompt speed is the same from 64 to 1024 (within 2 %), so the
  smaller batch only saves scratch memory and lets Stop react sooner.
- Phones under 6.5 GB RAM default to a 4096-token context when the model's default is
  larger (a size chosen in Settings is kept). Context size does not change speed on the
  host (2048..16384 within 1 %); it saves several hundred MB of KV cache on the phone.
- One more batch thread than generation threads was already in v1.6.60 and is worth it:
  prompt evaluation was 21 % faster with 4 threads than with 3 on 4 cores.

## Path traced

Send → `ChatViewModel.sendMessage` (web search, document search, phone-data lookup) →
`generateInternal` (system prompt, tool manifest) → `LlamaEngineManager.generateResponse` →
JSON → JNI `submitMessages` (template render, tokenize, prompt evaluation) → `nextToken`
loop → Flow → throttled `StateFlow` update → Compose + markdown.

## Ranked causes

| # | Cause | Where | Status |
|---|---|---|---|
| 1 | The KV cache was cleared on every send, so the whole conversation (system prompt + up to 20 messages) was re-read before the first token. Cost grows with every turn. | `llama_jni.cpp` `submitMessages` | Fixed: longest shared token prefix is kept (`chat_core.cpp`); hybrid models through state snapshots (v1.6.61) |
| 2 | Thinking is on by default and raises max tokens to 3072; reasoning models write a long trace before any answer text. | `GenerationSettings`, `generateInternal` | Not changed (product choice) |
| 3 | Retrieval runs before generation: web search (network), document search, phone-data lookup, and `PersonalSummarizer.collect` re-collects phone data inline when the question mentions it. | `sendMessage`, `buildPhoneContext` | Now timed per stage; not yet moved off the path |
| 4 | Retrieved context sits in the system turn at position 0, so any change to it invalidates the whole cache. Plain chats (no documents/phone data) reuse fully. | `sendMessage` | Open: moving it next to the last user turn needs an answer-quality test on a phone |
| 5 | Threads were a flat "half the cores", wrong for 6+2, 2+6 and 1+3+4 layouts. | `LlamaEngineManager` | Fixed: `CpuTopology` picks fast cores; separate batch threads |
| 6 | Each streamed update re-parsed and re-laid-out the whole markdown answer; every visible bubble recomposed. | `ChatScreen.MessageBubble` | Fixed: one composable per markdown block |
| 7 | `fullContent += chunk` copied the whole answer per token; fixed 100 ms repaint interval. | `generateInternal` | Fixed: `StringBuilder`, first token painted at once, interval scales with length |
| 8 | Template rendering is O(turns²) (`common_chat_format_single` per message). | `chat_core.cpp` | Fixed in v1.6.61: one template pass per prompt |
| 9 | JNI per-token call and UTF-8 reassembly. | `LlamaEngine.chat` | Negligible; fast path added for whole-character pieces |

## Found on the way

- Greedy answers can differ in wording between "reuse on" and "reuse off": the prompt is
  evaluated in different batches, which changes rounding. The benchmark prints how many
  turns matched; it is not a correctness failure.
- With thinking on, the reasoning trace is not part of the next prompt, so a follow-up
  re-reads the previous answer (not the whole conversation).

## How to measure

- Phone, debug build: `adb logcat -s AlalPerf` prints one line per turn with stage
  durations and token counts (never text):
  `web= documents= phone_data= prepare= first_token= prompt_tok= reused_tok= evaluated_tok= render= prefill= generated_tok= total=`.
- Host: `scripts/llm-latency-bench.sh --model <file.gguf> [--warm]` replays a synthetic
  conversation with prefix reuse off and on. Any model in the catalogue works. Compare
  ratios, not absolute times.

## Still to do

Test on a low-end phone (`AlalPerf` lines), then decide on items 2, 3 and 4. Check the
snapshot size of the 4B and 9B Qwen models on a phone before relying on it there.
