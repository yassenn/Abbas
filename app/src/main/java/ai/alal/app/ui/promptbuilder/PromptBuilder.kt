package ai.alal.app.ui.promptbuilder

/**
 * Pure Kotlin prompt-builder logic (no Android imports).
 * Composes a compact prompt from a user draft and selected "prompt blocks",
 * tuned for small local models: role first, then task, then rules, then output format.
 */

data class PromptBlock(
    val id: String,
    val category: String,
    val label: String,
    val description: String,
    val instruction: String,
    val conflictsWith: Set<String> = emptySet()
)

data class PromptPreset(val name: String, val blockIds: List<String>)

object PromptBuilder {
    const val CAT_ROLE = "Role"
    const val CAT_TASK = "Task framing"
    const val CAT_FORMAT = "Output format"
    const val CAT_LENGTH = "Length"
    const val CAT_TONE = "Tone"
    const val CAT_GROUNDING = "Grounding"
    const val CAT_QUALITY = "Quality"
    const val CAT_LANGUAGE = "Language"

    const val DRAFT_PLACEHOLDER = "[your request here]"

    /** Section order: role line, task, rules (these categories), output (these categories). */
    private val outputCategories = setOf(CAT_FORMAT, CAT_LENGTH)

    private fun b(id: String, cat: String, label: String, desc: String, text: String) =
        PromptBlock(id, cat, label, desc, text)

    private val base: List<PromptBlock> = listOf(
        b("role_expert", CAT_ROLE, "Expert", "Answer like a domain expert", "You are a knowledgeable expert in the topic."),
        b("role_teacher", CAT_ROLE, "Teacher", "Explain patiently", "You are a patient teacher who explains clearly."),
        b("role_critic", CAT_ROLE, "Critic", "Find weaknesses", "You are a sharp critic who finds flaws and risks."),
        b("role_editor", CAT_ROLE, "Editor", "Improve the text", "You are a careful editor who improves clarity and style."),

        b("task_steps", CAT_TASK, "Step by step", "Work through it in order", "Work through the problem step by step."),
        b("task_think", CAT_TASK, "Think first", "Reason, then answer", "Think first, then give the final answer."),
        b("task_options", CAT_TASK, "3 options", "Offer three alternatives", "Give 3 distinct options."),
        b("task_clarify", CAT_TASK, "Ask me first", "Clarifying questions first", "If anything is unclear, ask clarifying questions before answering."),

        b("fmt_bullets", CAT_FORMAT, "Bullets", "Bullet list", "Use a bullet list."),
        b("fmt_table", CAT_FORMAT, "Table", "Markdown table", "Present the answer as a table."),
        b("fmt_numbered", CAT_FORMAT, "Numbered steps", "Ordered steps", "Use numbered steps."),
        b("fmt_json", CAT_FORMAT, "JSON", "Valid JSON only", "Reply with valid JSON only."),
        b("fmt_paragraph", CAT_FORMAT, "One paragraph", "Single paragraph", "Write one paragraph."),
        b("fmt_tldr", CAT_FORMAT, "TL;DR first", "Summary line on top", "Start with a one-line TL;DR."),

        b("len_line", CAT_LENGTH, "One line", "A single line", "Keep it to one line."),
        b("len_short", CAT_LENGTH, "Short", "Brief answer", "Keep it short."),
        b("len_detailed", CAT_LENGTH, "Detailed", "Thorough answer", "Be detailed and thorough."),

        b("tone_blunt", CAT_TONE, "Blunt", "Direct, no fluff", "Be blunt and direct."),
        b("tone_formal", CAT_TONE, "Formal", "Professional tone", "Use a formal tone."),
        b("tone_friendly", CAT_TONE, "Friendly", "Warm tone", "Use a friendly tone."),
        b("tone_simple", CAT_TONE, "Simple words", "Plain language", "Use simple words."),

        b("ground_use", CAT_GROUNDING, "Use my phone data", "Prefer my data", "Use my phone data when relevant."),
        b("ground_only", CAT_GROUNDING, "Only my phone data", "No outside facts", "Use only my phone data."),
        b("ground_idk", CAT_GROUNDING, "Say \"I don't know\"", "Admit gaps", "Say \"I don't know\" if the answer is not in the data."),
        b("ground_quote", CAT_GROUNDING, "Quote dates & senders", "Cite sources", "Quote dates and senders."),

        b("q_check", CAT_QUALITY, "Check answer", "Self-review", "Check your answer before replying."),
        b("q_assume", CAT_QUALITY, "List assumptions", "Make them explicit", "List your assumptions."),
        b("q_examples", CAT_QUALITY, "Give examples", "Concrete examples", "Give examples."),

        b("lang_mine", CAT_LANGUAGE, "My language", "Reply as I write", "Reply in the language I write in.")
    )

    /** Groups of mutually exclusive block ids. */
    private val exclusiveGroups: List<Set<String>> = listOf(
        setOf("role_expert", "role_teacher", "role_critic", "role_editor"),
        setOf("fmt_bullets", "fmt_table", "fmt_numbered", "fmt_json", "fmt_paragraph"),
        setOf("len_line", "len_short", "len_detailed"),
        setOf("tone_blunt", "tone_formal", "tone_friendly"),
        setOf("ground_use", "ground_only"),
        // Extra pairs that contradict each other.
        setOf("fmt_json", "fmt_tldr"),
        setOf("len_line", "fmt_tldr"),
        setOf("len_line", "task_options"),
        setOf("tone_blunt", "tone_friendly")
    )

    val catalogue: List<PromptBlock> = base.map { blk ->
        val conflicts = exclusiveGroups
            .filter { blk.id in it }
            .flatMap { it }
            .filter { it != blk.id }
            .toSet()
        blk.copy(conflictsWith = conflicts)
    }

    val categories: List<String> = catalogue.map { it.category }.distinct()

    private val byId: Map<String, PromptBlock> = catalogue.associateBy { it.id }

    fun block(id: String): PromptBlock? = byId[id]

    fun blocksIn(category: String): List<PromptBlock> = catalogue.filter { it.category == category }

    /** Resolve ids to blocks in catalogue order, ignoring unknown ids. */
    fun resolve(ids: Collection<String>): List<PromptBlock> =
        catalogue.filter { it.id in ids }

    /**
     * Toggle [id]. Selecting a block deselects every block that conflicts with it
     * (in either direction). Unknown ids leave the selection unchanged.
     */
    fun toggle(selected: Set<String>, id: String): Set<String> {
        val blk = byId[id] ?: return selected
        if (id in selected) return selected - id
        val conflicting = catalogue
            .filter { it.id in blk.conflictsWith || id in it.conflictsWith }
            .map { it.id }
            .toSet()
        return (selected - conflicting) + id
    }

    /**
     * Compose the prompt. Empty selection returns [draft] unchanged.
     * Layout: role line, task, rules bullets, output bullets. Duplicate lines are dropped.
     */
    fun buildPrompt(draft: String, selected: List<PromptBlock>): String {
        if (selected.isEmpty()) return draft
        // Normalise to catalogue order, drop duplicates by id.
        val ordered = selected.distinctBy { it.id }
            .sortedBy { blk -> catalogue.indexOfFirst { it.id == blk.id }.let { if (it < 0) Int.MAX_VALUE else it } }
        ai.alal.app.core.RustCore.call {
            ai.alal.app.core.NativeCore.buildPrompt(
                draft,
                Array(ordered.size) { ordered[it].category },
                Array(ordered.size) { ordered[it].instruction }
            )
        }?.let { return it }
        return composeKotlin(draft, ordered)
    }

    /** Reference implementation and fallback for the Rust core. [ordered] is de-duplicated, in catalogue order. */
    internal fun composeKotlin(draft: String, ordered: List<PromptBlock>): String {

        val seen = HashSet<String>()
        fun fresh(text: String): Boolean = seen.add(text.trim().lowercase())

        val roleLine = ordered.firstOrNull { it.category == CAT_ROLE }
            ?.instruction?.trim()?.takeIf { it.isNotEmpty() && fresh(it) }
        val rules = ordered
            .filter { it.category != CAT_ROLE && it.category !in outputCategories }
            .map { it.instruction.trim() }
            .filter { it.isNotEmpty() && fresh(it) }
        val output = ordered
            .filter { it.category in outputCategories }
            .sortedBy { if (it.category == CAT_FORMAT) 0 else 1 }
            .map { it.instruction.trim() }
            .filter { it.isNotEmpty() && fresh(it) }

        val task = draft.trim().ifEmpty { DRAFT_PLACEHOLDER }
        val sections = ArrayList<String>()
        if (roleLine != null) sections += roleLine
        sections += "Task: $task"
        if (rules.isNotEmpty()) sections += "Rules:\n" + rules.joinToString("\n") { "- $it" }
        if (output.isNotEmpty()) sections += "Output:\n" + output.joinToString("\n") { "- $it" }
        return sections.joinToString("\n\n")
    }

    // ---- Presets (pure encode/decode; storage is done by the UI layer) ----

    private fun cleanName(name: String): String =
        name.replace(Regex("[\\t\\r\\n]+"), " ").trim().take(30)

    /** Add or replace a preset by (case-insensitive) name. Blank names or empty selections are ignored. */
    fun upsertPreset(presets: List<PromptPreset>, name: String, ids: Collection<String>): List<PromptPreset> {
        val n = cleanName(name)
        val valid = resolve(ids).map { it.id }
        if (n.isEmpty() || valid.isEmpty()) return presets
        return presets.filterNot { it.name.equals(n, ignoreCase = true) } + PromptPreset(n, valid)
    }

    fun encodePresets(presets: List<PromptPreset>): String =
        presets.joinToString("\n") { "${cleanName(it.name)}\t${it.blockIds.joinToString(",")}" }

    fun decodePresets(raw: String?): List<PromptPreset> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.lines().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size != 2) return@mapNotNull null
            val name = cleanName(parts[0])
            val ids = parts[1].split(',').filter { it in byId }
            if (name.isEmpty() || ids.isEmpty()) null else PromptPreset(name, ids)
        }
    }
}
