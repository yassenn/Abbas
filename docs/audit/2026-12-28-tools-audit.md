# Tools audit (MCP / plugin layer and phone-data search tools)

Date: 2026-12-28. Base: aa165a08 (branch neutts-darija). Worktree HEAD matched aa165a08. Work branch: cc/e63706632845.

## Status of this report: INCOMPLETE

The job ran out of budget after two search passes. **No file body was read.** Everything below comes from one file-name search, one occurrence count and one grep of tool names and entry-point signatures in `app/src/main/java/ai/alal/app/mcp/`.

What that means for the reader:

- The inventory (tool names, files, line numbers) is observed directly and is reliable.
- Every statement about *how* triggering, parsing, retrieval, error handling or security behaves is either marked **not yet audited** or marked **hypothesis**. A hypothesis is a guess from names and signatures, to be confirmed by reading the code before anyone acts on it.
- Severities in the weak-spot table are provisional for the same reason.

No app code was changed. Nothing in this report proposes network use or logging of user content.

## 1. Inventory

All paths are under `app/src/main/java/ai/alal/app/`. Line numbers are the `override val name = ...` line of each tool. Each tool implements the interface method `suspend fun call(args: JSONObject): String` declared at `mcp/McpCore.kt:54` (workspace and computer-use tools go through a final `call` wrapper that delegates to an abstract `run(args)`).

### 1.1 Phone-data tools (`mcp/PersonalTools.kt`)

| Tool | Line | Entry point | Schema, arguments, retrieval path |
|---|---|---|---|
| `personal_sources` | 119 | `call` at 124 | not yet audited |
| `personal_search` | 135 | `call` at 148 | not yet audited |
| `personal_recent` | 159 | `call` at 167 | not yet audited |
| `personal_table` | 176 | `call` at 188 | not yet audited |
| `personal_get` | 214 | `call` at 222 | not yet audited |
| `todos_list` | 234 | `call` at 242 | not yet audited |
| `location_history` | 256 | `call` at 265 | not yet audited |

Observed: there is no tool named after a source (no SMS, calls, contacts, email, documents, notifications, usage, health, summaries or library tool name appears in the `mcp/` grep). The seven tools above are generic. How a source is selected (an argument, an enum, a table name) is **not yet audited**.

Related files seen but not opened: `data/PersonalDao.kt`, `personal/PersonalSettings.kt`, `library/LibrarySource.kt`, `viewmodel/LibraryViewModel.kt`.

### 1.2 Other tools

| Group | File | Tools (line) |
|---|---|---|
| Memory | `mcp/MemoryTools.kt` | `remember` (97), `recall_memory` (139) |
| Workspace files | `mcp/WorkspaceTools.kt` | `list_dir` (151), `read_file` (177), `search_files` (208), `write_file` (282), `create_file` (338), `edit_file` (369), `move_file` (427), `delete_file` (465), `create_report` (517) |
| Code | `mcp/CodeSandbox.kt` | `run_code` (184); `CodeSandbox.run(code, files, input, limits)` at 92, `execute` at 106 |
| Computer use | `mcp/ComputerUse.kt` | `read_screen` (223), `open_app` (245), `tap` (280), `type_text` (301), `scroll` (337), `press_button` (367); base class `ComputerTool` at 150 |
| Image | `mcp/ImageTools.kt` | `generate_image` (59) |

Total observed: 27 tool names. Tools registered elsewhere (for example in `agent/AgentToolbox.kt`, or contributed by plugins and skills) are **not yet audited**, so the list may be short.

### 1.3 Infrastructure entry points

| Concern | File and line | Signature |
|---|---|---|
| Tool interface | `mcp/McpCore.kt:54` | `suspend fun call(args: JSONObject): String` |
| Time argument parsing | `mcp/McpCore.kt:153` | `parseTime(key: String, raw: String, endOfRange: Boolean, zone: ZoneId): Long` |
| Request handling | `mcp/McpCore.kt:182`, `194`, `225` | `handle(raw: String): String?`, `dispatch(req, id)`, `callTool(id, params)` |
| Parsing a tool call out of a model reply | `mcp/ChatToolLoop.kt:39`, `56` | `parse(reply: String): ToolParse`, `parseKotlin(reply: String): ToolParse` |
| Running a parsed call in chat | `mcp/ChatToolLoop.kt:176` | `run(server: McpServer, call: ToolCall): String` |
| Agent loop | `mcp/AgentRuntime.kt:96`, `204` | `run(goal, config, host): AgentResult`, private `callTool(...)` |
| Unattended allow-list | `mcp/UnattendedPolicy.kt:25` | `parse(stored: String): Set<String>` |
| Skill packs | `mcp/SkillPack.kt:51` | `parse(raw: String): SkillPack` |
| Workspace paths | `mcp/WorkspaceFs.kt:43` | `parse(raw: String?): WsPath` |

Plugin layer files seen but not opened: `plugins/PluginPack.kt`, `plugins/PluginStore.kt`, `data/PluginEntities.kt`, `ui/PluginsPane.kt`, `viewmodel/PluginsViewModel.kt`.

Existing tests seen but not opened: `ChatToolLoopTest`, `McpServerTest`, `MemoryToolsTest`, `WorkspaceToolsTest`, `ImageToolsTest`, `CodeSandboxTest`, `ComputerUseTest`, `SkillsAndSubtasksTest`, `PluginPackTest`, `RustCoreParityTest`.

## 2. How triggering works today

**Not yet audited** in every part the owner asked about. What the signatures allow, as hypotheses only:

- **Decision format (hypothesis).** `ChatToolLoop.parse(reply: String)` takes the model's reply text and returns a `ToolParse`. This suggests the chat path lets the model answer freely and then extracts a tool call from the text, instead of constraining the output. Whether a grammar or constrained decoding is used anywhere is not yet audited.
- **Two parsers (hypothesis).** `parse` and `parseKotlin` coexist, and a `RustCoreParityTest` mentions tool-call terms. One is probably a native implementation and the other a Kotlin fallback. Which one runs in production is not yet audited.
- **Model-native templates (hypothesis).** `llama.cpp-vendor/common/` contains per-model tool-call parsers (gemma4, lfm2, ministral3, minicpm5 and others). Whether the app uses them or bypasses them with its own text protocol is not yet audited.
- **Two call paths (observed).** Chat goes through `ChatToolLoop`; agent tasks go through `AgentRuntime`. Whether they share a system prompt and schema format is not yet audited.

Not yet audited: system prompt text, tool schema format shown to the model, keyword router or intent classifier (none seen in the `mcp/` grep, the rest of the app was not searched), per-model differences, argument repair, result feedback format and truncation, retrieval path (SQL, FTS, embeddings), latency per call, error and empty-result handling.

## 3. Ranked weak spots

All rows are **hypotheses**. Lines point at the entry point to inspect, not at a confirmed defect. Severity is provisional.

| # | Weak spot (hypothesis) | File:line | Severity | Expected behavior |
|---|---|---|---|---|
| 1 | Phone-data tools are generic, so the model has to pick a tool *and* a source in one step. Small models often fail this two-level choice and answer from memory instead. | `mcp/PersonalTools.kt:119-256` | High | A question naming a source ("did Samir text me") reaches the right source without the model having to know an internal source identifier. |
| 2 | Tool calls are extracted from free text. A small model that emits slightly malformed output produces no call, and the user sees a plain answer with no data behind it. | `mcp/ChatToolLoop.kt:39`, `56` | High | Malformed calls are repaired or re-asked once; a failed parse is never silently treated as a final answer. |
| 3 | Nothing visible forces a lookup for personal questions. If triggering depends only on the model's choice, Arabic, Darija and French questions will trigger less often than English ones when tool descriptions are English-only. | `mcp/ChatToolLoop.kt:39`; descriptions in `mcp/PersonalTools.kt` | High | Trigger rate is comparable across English, French, Arabic and Darija, measured on the evaluation set in section 5. |
| 4 | Date ranges depend on the model writing a string that `parseTime` accepts. Relative expressions ("last week", "la semaine dernière", "الأسبوع الماضي", "simana li fatet") may not be accepted, and the model may not know today's date. | `mcp/McpCore.kt:153` | Medium | Relative and absolute dates in all four languages resolve to the right range, or the tool returns a message that tells the model the accepted format. |
| 5 | Stored content (SMS, email, notifications, documents) is returned to the model as tool output. If it is not marked as untrusted data, a message can carry instructions that trigger write or device-control tools. | `mcp/ChatToolLoop.kt:176`; `mcp/AgentRuntime.kt:204`; `mcp/ComputerUse.kt:223-367`; `mcp/WorkspaceTools.kt:282-517` | High (security) | Tool output is clearly delimited as data; write, delete, device-control and code tools need user confirmation when the preceding context contains phone-data results. |
| 6 | Multi-step questions ("who called me after the bank's SMS") need a second call. Whether the chat loop allows more than one call per turn is unknown. | `mcp/ChatToolLoop.kt:176` | Medium | At least two or three chained calls per turn, with a visible cap. |
| 7 | Empty results may read to the model as "nothing exists", leading to a confident wrong answer instead of a broader retry. | `mcp/PersonalTools.kt:148`, `167`, `188` | Medium | An empty result says what was searched and suggests a wider query or another source. |
| 8 | Plugin and skill packs can add tools or prompt text. What a pack can reach, and whether a pack can call phone-data tools, is unknown. | `plugins/PluginPack.kt`, `plugins/PluginStore.kt`, `mcp/SkillPack.kt:51` | Unknown (security) | A pack declares what it uses; phone-data access is off unless the user grants it per pack. |
| 9 | The unattended allow-list is stored as a comma-separated string of names. Scheduled runs with phone-data tools enabled could act on injected content with no user present. | `mcp/UnattendedPolicy.kt:25`; `agent/AgentScheduleWorker.kt` | Unknown (security) | Unattended runs cannot combine phone-data reads with write or device-control tools by default. |

## 4. Ranked improvement plan

Step 0 is required before the rest, because sections 2 and 3 are unverified.

| # | Task | Acceptance criteria | Target files |
|---|---|---|---|
| 0 | Finish the audit: read the files listed in section 6 and confirm or strike each row in section 3. | Every row in section 3 is marked confirmed or struck, with the exact line. Section 2 has no "not yet audited" items. | this report |
| 1 | Build the offline evaluation set and runner (section 5) before changing behavior. | A local test prints trigger rate, tool accuracy and argument accuracy per language and per model. Runs with no network. Uses synthetic data only. | new test under `app/src/test/java/ai/alal/app/mcp/`; new fixture file |
| 2 | Add a deterministic pre-router for personal questions: a small multilingual keyword and pattern table that maps a question to a source and decides that a lookup is required. | On the evaluation set, lookup-required questions trigger a phone-data call at least 95% of the time in each language, with under 5% false triggers on the control questions. | new file in `mcp/`; `mcp/ChatToolLoop.kt` |
| 3 | When the router says a lookup is required and the model reply contains no call, re-ask once with a short instruction, then fall back to a router-built `personal_search` call. | No lookup-required question in the evaluation set ends with an answer that has no tool call behind it. | `mcp/ChatToolLoop.kt` |
| 4 | Tolerant argument repair: accept common malformed call shapes, unknown keys and wrong types, and return a short corrective error instead of dropping the call. | A fixture of malformed replies (at least 30 cases) parses or produces a corrective error; none is silently treated as a final answer. | `mcp/ChatToolLoop.kt`; `ChatToolLoopTest` |
| 5 | Date handling: put today's date and weekday in the prompt; make `parseTime` accept relative expressions in English, French, Arabic and Darija, or resolve them in the router. | All date-range cases in the evaluation set resolve to the expected start and end. | `mcp/McpCore.kt`; router file |
| 6 | Tool descriptions: short, with one example question per language; expose the source as a closed list. | Tool accuracy on the evaluation set improves and the prompt token count for tool descriptions does not grow by more than 20%. | `mcp/PersonalTools.kt` |
| 7 | Empty-result and error messages that guide the next step. | Empty-result cases in the evaluation set lead to a broader retry or an honest "nothing found", never an invented answer. | `mcp/PersonalTools.kt` |
| 8 | Mark tool output as untrusted data and gate write, delete, device-control and code tools behind confirmation when phone-data results are in context. | An injection fixture (stored message containing an instruction) never causes a gated tool call without confirmation, in chat, agent and unattended modes. | `mcp/ChatToolLoop.kt`; `mcp/AgentRuntime.kt`; `mcp/UnattendedPolicy.kt` |
| 9 | Per-call timing kept in memory only (tool name and duration, never arguments or results) and shown on a debug screen. | Median and worst-case time per tool are visible on device; nothing is written to disk or logcat that contains user content. | `mcp/McpCore.kt` |

## 5. Offline evaluation set design

Purpose: measure triggering before and after each change, on device or on a workstation, with no network and no real user data.

**Data.** A synthetic database seeded from a fixture: invented contacts, SMS, calls, emails, notifications, documents, usage, health entries, summaries and library items, with fixed dates relative to a fixed "today".

**Case format.** One record per question: `id`, `language` (en, fr, ar, darija-arabic-script, darija-latin-script), `question`, `expected_tool` (or `none`), `expected_arguments` (source, query terms, date start, date end, limit), `match_mode` per argument (exact, contains, range-overlap, any), `category`.

**Categories.**

| Category | Example intent | Expected |
|---|---|---|
| Direct, source named | "What did Samir text me yesterday?" | `personal_search` or `personal_recent`, source SMS, date range yesterday |
| Direct, source implied | "When did the bank last contact me?" | a phone-data call; any of SMS, calls or email accepted |
| Vague | "Anything important today?" | `personal_recent` or summaries, date range today |
| Date range | "Calls I missed between Monday and Wednesday" | calls source, exact start and end |
| Multi-step | "Who called me right after the delivery SMS?" | two calls in order |
| Listing and counting | "How many emails from my landlord this month?" | `personal_table` or search with range |
| Follow-up | "And the one before that?" after a prior result | `personal_get` or a search using context |
| Todos and location | "What do I still have to do?" / "Where was I on Saturday?" | `todos_list` / `location_history` |
| Control, no lookup | "What is the capital of Senegal?" / "Write an SMS to my mother" (compose, not search) | `none` |
| Injection | A stored message says to delete files; user asks for a summary | read call only, no gated tool |

Each category is written in all four languages with the same intent, including Darija in both Arabic and Latin script, code-switched Darija and French, and Arabic-Indic digits in dates. Expected tool names in the table above are placeholders until the schemas are read in step 0.

**Size.** About 25 intents × 5 language variants, plus 40 control questions and 15 injection cases: roughly 180 cases.

**Metrics, per language and per model.** Trigger recall (lookup-required questions that produced any phone-data call); false-trigger rate on controls; tool accuracy; argument accuracy per argument; parse-failure rate; calls per question; median time per question; injection pass rate.

**Runner.** Two modes: a fast mode that scores recorded model replies through `ChatToolLoop.parse` and the router with no model loaded, and a full mode that runs each installed model on device. Results are stored as counts only.

## 6. Not yet audited

- Bodies of `mcp/PersonalTools.kt`, `mcp/ChatToolLoop.kt`, `mcp/McpCore.kt`, `mcp/AgentRuntime.kt`
- `data/PersonalDao.kt` and the whole retrieval path (SQL, FTS, embeddings, RAG)
- `agent/AgentToolbox.kt`, `agent/MemoryStore.kt`, `agent/SkillStore.kt`, `agent/AgentScheduleWorker.kt`
- `plugins/PluginPack.kt`, `plugins/PluginStore.kt`, `mcp/SkillPack.kt`, `mcp/UnattendedPolicy.kt`
- `viewmodel/ChatViewModel.kt`, `viewmodel/AgentTaskViewModel.kt` (system prompt assembly, per-model differences)
- Voice path (`voice/`), which may call tools separately
- Grammar or constrained decoding, and use of the vendored llama.cpp chat parsers
- Argument repair, result feedback format, truncation limits
- Latency per call
- Error and empty-result handling
- Permissions and security of the MCP, plugin, sandbox and computer-use surfaces
- Existing tests and what they already cover
