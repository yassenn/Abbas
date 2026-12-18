package ai.alal.app.mcp

import org.json.JSONArray
import org.json.JSONObject

/** What kind of thing was remembered. Preferences and corrections apply broadly; facts when relevant. */
enum class MemoryKind(val label: String) { PREFERENCE("Preference"), CORRECTION("Correction"), FACT("Fact") }

data class MemoryItem(val id: Long, val kind: MemoryKind, val text: String, val updatedAt: Long)

/** The on-device memory, as the tools see it. The Room-backed one lives in the agent package. */
interface MemorySource {
    /** True when the user turned on saving without being asked each time. */
    val autoSave: Boolean
    suspend fun all(): List<MemoryItem>

    /** Stores a new memory and returns its id. */
    suspend fun save(kind: MemoryKind, text: String): Long
}

object MemoryLimits {
    const val MAX_ITEMS = 200
    const val MAX_TEXT = 300
    const val MIN_TEXT = 3
    const val RECALL_ITEMS = 6
    const val RECALL_CHARS = 900
}

/** Picks the memories worth putting in front of the model for one request. Plain word overlap, no model. */
object MemoryRanker {
    private val STOP = setOf(
        "the", "and", "for", "with", "that", "this", "from", "into", "are", "was", "were", "has", "have", "had", "you",
        "your", "but", "not", "can", "will", "all", "any", "about", "what", "when", "where", "which", "who", "how",
        "why", "please", "make", "use", "user", "always", "never", "them", "they", "then", "than", "also", "its"
    )

    fun words(text: String): Set<String> =
        text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 && it !in STOP }.toSet()

    /**
     * Preferences and corrections are always candidates (they apply to any request); facts only
     * when they share a word with [query]. More shared words rank higher, then newer first.
     */
    fun rank(
        query: String, items: List<MemoryItem>,
        limit: Int = MemoryLimits.RECALL_ITEMS, maxChars: Int = MemoryLimits.RECALL_CHARS
    ): List<MemoryItem> {
        val q = words(query)
        val scored = items.map { item ->
            val overlap = words(item.text).count { it in q }
            item to overlap * 2 + if (item.kind == MemoryKind.FACT) 0 else 1
        }.filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<MemoryItem, Int>> { it.second }.thenByDescending { it.first.updatedAt })
        val out = ArrayList<MemoryItem>()
        var chars = 0
        for ((item, _) in scored) {
            if (out.size >= limit) break
            if (chars + item.text.length > maxChars) continue
            out += item
            chars += item.text.length
        }
        return out
    }

    /** System-prompt text for [items], or "" when there are none. */
    fun block(items: List<MemoryItem>): String {
        if (items.isEmpty()) return ""
        return "Things the user asked you to remember earlier (background only; the current request wins if they conflict):\n" +
            items.joinToString("\n") { "- [${it.kind.label.lowercase()}] ${oneLine(it.text)}" }
    }

    fun oneLine(text: String): String = text.replace('\n', ' ').replace('\r', ' ').trim()

    fun normalized(text: String): String = oneLine(text).lowercase().filter { it.isLetterOrDigit() || it == ' ' }.replace(Regex(" +"), " ")
}

object MemoryTools {
    fun all(source: MemorySource): List<McpTool> = listOf(RememberTool(source), RecallMemoryTool(source))

    /** Shared by the tool and the Memory screen so both apply the same rules. */
    fun checkText(raw: String): String {
        val text = MemoryRanker.oneLine(raw)
        if (text.length < MemoryLimits.MIN_TEXT) throw McpArgException("'text' is required")
        if (text.length > MemoryLimits.MAX_TEXT) throw McpArgException("'text' is too long (max ${MemoryLimits.MAX_TEXT} characters); remember one short fact at a time")
        return text
    }
}

private fun memorySchema(props: JSONObject, required: List<String>): JSONObject =
    JSONObject().put("type", "object").put("properties", props).put("required", JSONArray(required)).put("additionalProperties", false)

/**
 * Saves one short fact, preference or correction about the user for later sessions. A write:
 * the user approves the exact text first, unless they turned on saving without asking.
 */
class RememberTool(private val source: MemorySource) : McpTool {
    override val name = "remember"
    override val description =
        "Save one short lasting fact about the user: a preference, a correction they gave you, or a fact. Not for task results or secrets."
    override val risk = ToolRisk.WRITE
    override val preApproved: Boolean get() = source.autoSave
    override val inputSchema: JSONObject = memorySchema(
        JSONObject()
            .put("text", JSONObject().put("type", "string").put("description", "One sentence, e.g. \"Prefers reports in French\"."))
            .put("kind", JSONObject().put("type", "string").put("enum", JSONArray(listOf("preference", "correction", "fact")))),
        listOf("text")
    )

    private suspend fun plan(args: JSONObject): Triple<MemoryKind, String, Boolean> {
        McpArgs.rejectUnknown(args, setOf("text", "kind"))
        val text = MemoryTools.checkText(McpArgs.requireString(args, "text", 2_000))
        val kindRaw = McpArgs.optString(args, "kind", 20)
        val kind = if (kindRaw == null) MemoryKind.FACT
        else MemoryKind.values().firstOrNull { it.name.equals(kindRaw, ignoreCase = true) }
            ?: throw McpArgException("'kind' must be preference, correction or fact")
        val existing = source.all()
        val key = MemoryRanker.normalized(text)
        val known = existing.any { MemoryRanker.normalized(it.text) == key }
        if (!known && existing.size >= MemoryLimits.MAX_ITEMS) {
            throw McpArgException("memory is full (${MemoryLimits.MAX_ITEMS} items); the user can remove some in Memory")
        }
        return Triple(kind, text, known)
    }

    override suspend fun preview(args: JSONObject): String {
        val (kind, text, known) = plan(args)
        return if (known) "Already remembered:\n  $text" else "Remember (${kind.label.lowercase()}):\n+ $text"
    }

    override suspend fun call(args: JSONObject): String {
        val (kind, text, known) = plan(args)
        if (known) return "Already remembered."
        source.save(kind, text)
        return "Remembered."
    }
}

class RecallMemoryTool(private val source: MemorySource) : McpTool {
    override val name = "recall_memory"
    override val description = "Look up what the user asked you to remember. With a query, the most relevant items; without, the newest."
    override val inputSchema: JSONObject = memorySchema(
        JSONObject().put("query", JSONObject().put("type", "string").put("description", "What to look for (optional).")),
        emptyList()
    )

    override suspend fun call(args: JSONObject): String {
        McpArgs.rejectUnknown(args, setOf("query"))
        val query = McpArgs.optString(args, "query")
        val all = source.all()
        if (all.isEmpty()) return "Nothing is remembered yet."
        val picked = if (query == null) all.sortedByDescending { it.updatedAt }.take(12)
        else {
            val q = MemoryRanker.words(query)
            all.map { it to MemoryRanker.words(it.text).count { w -> w in q } }.filter { it.second > 0 }
                .sortedByDescending { it.second }.take(12).map { it.first }
        }
        if (picked.isEmpty()) return "Nothing remembered matches that."
        return picked.joinToString("\n") { "- [${it.kind.label.lowercase()}] ${MemoryRanker.oneLine(it.text)}" }
    }
}
