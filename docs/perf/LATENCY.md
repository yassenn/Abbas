# Why replies take long to appear (v1.6.60 investigation)

Status: work in progress. Causes are ranked from reading the send-to-first-token path.
**No phone or host timings yet**: the host benchmark built but its only local test model
(Gemma 4) was rejected by the chat-template path, so every size below is an estimate.

## Path traced

Send → `ChatViewModel.sendMessage` (web search, document search, phone-data lookup) →
`generateInternal` (system prompt, tool manifest) → `LlamaEngineManager.generateResponse` →
JSON → JNI `submitMessages` (template render, tokenize, prompt evaluation) → `nextToken`
loop → Flow → throttled `StateFlow` update → Compose + markdown.

## Ranked causes

| # | Cause | Where | Status |
|---|---|---|---|
| 1 | The KV cache was cleared on every send, so the whole conversation (system prompt + up to 20 messages) was re-read before the first token. Cost grows with every turn. | `llama_jni.cpp` `submitMessages` | Fixed: longest shared token prefix is kept (`chat_core.cpp`) |
| 2 | Thinking is on by default and raises max tokens to 3072; reasoning models write a long trace before any answer text. | `GenerationSettings`, `generateInternal` | Not changed (product choice) |
| 3 | Retrieval runs before generation: web search (network), document search, phone-data lookup, and `PersonalSummarizer.collect` re-collects phone data inline when the question mentions it. | `sendMessage`, `buildPhoneContext` | Now timed per stage; not yet moved off the path |
| 4 | Retrieved context sits in the system turn at position 0, so any change to it invalidates the whole cache. Plain chats (no documents/phone data) reuse fully. | `sendMessage` | Open: moving it next to the last user turn needs an answer-quality test on a phone |
| 5 | Threads were a flat "half the cores", wrong for 6+2, 2+6 and 1+3+4 layouts. | `LlamaEngineManager` | Fixed: `CpuTopology` picks fast cores; separate batch threads |
| 6 | Each streamed update re-parsed and re-laid-out the whole markdown answer; every visible bubble recomposed. | `ChatScreen.MessageBubble` | Fixed: one composable per markdown block |
| 7 | `fullContent += chunk` copied the whole answer per token; fixed 100 ms repaint interval. | `generateInternal` | Fixed: `StringBuilder`, first token painted at once, interval scales with length |
| 8 | Template rendering is O(turns²) (`common_chat_format_single` per message). | `chat_core.cpp` | Measured per submit (`render_ms`); not yet changed |
| 9 | JNI per-token call and UTF-8 reassembly. | `LlamaEngine.chat` | Negligible; fast path added for whole-character pieces |

## Found on the way

- `common_chat_format_single(..., use_jinja=false)`: a GGUF whose template needs Jinja
  (Gemma 4 here) fails with error 4 ("template rejected the conversation"). This is the
  behaviour before this branch too. Needs a decision and a phone test before changing.

## How to measure

- Phone, debug build: `adb logcat -s AlalPerf` prints one line per turn with stage
  durations and token counts (never text):
  `web= documents= phone_data= prepare= first_token= prompt_tok= reused_tok= evaluated_tok= render= prefill= generated_tok= total=`.
- Host: `scripts/llm-latency-bench.sh --model <file.gguf>` replays a synthetic
  conversation with prefix reuse off and on. Use a model whose template works without
  Jinja (ChatML family). Compare ratios, not absolute times.

## Still to do

Run the benchmark with a compatible model, record before/after numbers here, test on a
low-end phone, then decide on items 2, 3 and 4.
