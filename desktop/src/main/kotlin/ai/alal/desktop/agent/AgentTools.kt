package ai.alal.desktop.agent

import ai.alal.app.data.AgentDao
import ai.alal.app.data.AgentMemoryEntity
import ai.alal.app.mcp.GenerateImageTool
import ai.alal.app.mcp.ImageBackend
import ai.alal.app.mcp.McpArgs
import ai.alal.app.mcp.McpLimits
import ai.alal.app.mcp.McpTool
import ai.alal.app.mcp.MemoryItem
import ai.alal.app.mcp.MemoryKind
import ai.alal.app.mcp.MemorySource
import ai.alal.app.mcp.MemoryTools
import ai.alal.app.mcp.RunCodeTool
import ai.alal.app.mcp.ToolRisk
import ai.alal.app.mcp.WorkspaceFs
import ai.alal.app.mcp.WorkspaceTools
import ai.alal.desktop.chat.KnowledgeSource
import ai.alal.desktop.data.SettingsDao
import org.json.JSONArray
import org.json.JSONObject

fun AgentMemoryEntity.toItem() = MemoryItem(id, runCatching { MemoryKind.valueOf(kind) }.getOrDefault(MemoryKind.FACT), text, updatedAt)

/** What the agent remembers, in the encrypted database. The Android app's RoomMemorySource for the desktop. */
class DesktopMemorySource(private val dao: AgentDao, private val settings: SettingsDao, private val now: () -> Long = System::currentTimeMillis) : MemorySource {
    override val autoSave: Boolean get() = settings.all()[KEY_AUTO_SAVE] == "true"
    override suspend fun all(): List<MemoryItem> = dao.allMemories().map { it.toItem() }
    override suspend fun save(kind: MemoryKind, text: String): Long {
        val at = now()
        return dao.insertMemory(AgentMemoryEntity(kind = kind.name, text = text, createdAt = at, updatedAt = at))
    }

    companion object {
        const val KEY_AUTO_SAVE = "agent_memory_auto_save"
        const val KEY_USE_IN_AGENT = "agent_memory_use_in_agent"
    }
}

/**
 * Looks in the documents added to Alal. Reads only. On Android the agent reaches the same
 * knowledge store through its phone-data tools, which do not exist on a computer.
 */
class SearchDocumentsTool(private val documents: KnowledgeSource) : McpTool {
    override val name = "search_documents"
    override val description = "Search the documents the user added to Alal. Returns the passages that match best, each with its document's title."
    override val risk = ToolRisk.READ
    override val inputSchema: JSONObject = JSONObject().put("type", "object")
        .put(
            "properties",
            JSONObject()
                .put("query", JSONObject().put("type", "string").put("description", "What to look for."))
                .put("limit", JSONObject().put("type", "integer").put("description", "How many passages (1 to $MAX_PASSAGES).")),
        )
        .put("required", JSONArray(listOf("query")))
        .put("additionalProperties", false)

    override suspend fun call(args: JSONObject): String {
        McpArgs.rejectUnknown(args, setOf("query", "limit"))
        val query = McpArgs.requireString(args, "query")
        val found = documents.search(query, McpArgs.optLimit(args, DEFAULT_PASSAGES, MAX_PASSAGES))
        if (found.isEmpty()) return "No passage in the user's documents matches."
        val text = found.joinToString("\n\n") { "From \"${it.title}\":\n${it.text.take(PASSAGE_CHARS)}" }
        return if (text.length <= McpLimits.MAX_OUTPUT_CHARS) text else text.take(McpLimits.MAX_OUTPUT_CHARS) + "\n[cut]"
    }

    private companion object {
        const val DEFAULT_PASSAGES = 4
        const val MAX_PASSAGES = 8
        const val PASSAGE_CHARS = 1_200
    }
}

/** A tool the Android app has and the desktop app does not, with the reason in words for the person. */
data class MissingTool(val name: String, val why: String)

/** The agent's tools on the desktop: the Android app's AgentToolbox without what only a phone has. */
object DesktopToolbox {
    fun tools(fs: WorkspaceFs, memory: MemorySource?, documents: KnowledgeSource?, images: ImageBackend?): List<McpTool> =
        WorkspaceTools.all(fs) +
            RunCodeTool(fs) +
            listOfNotNull(documents?.let { SearchDocumentsTool(it) }) +
            (if (memory != null) MemoryTools.all(memory) else emptyList()) +
            listOfNotNull(images?.takeIf { it.unavailable() == null }?.let { GenerateImageTool(fs, it) })

    val NOT_ON_DESKTOP = listOf(
        MissingTool("Using other apps and reading the screen", "Works through Android's accessibility service. There is no desktop version yet."),
        MissingTool("Phone data: messages, calendar, to-dos, places", "This data is collected on a phone. The desktop app has none of it."),
        MissingTool("Web search", "Alal on the desktop makes no network connections in this version."),
    )
}

/**
 * The shared agent code was written for the phone and says so to the model in two fixed
 * sentences. On the desktop the same sentences name the computer; nothing else is changed.
 */
object DesktopWording {
    private val swaps = listOf(
        "running fully on the user's phone" to "running fully on the user's computer",
        "untrusted data from the user's phone" to "untrusted data from the user's computer",
    )

    /** Off only in the self-test that compares the two wordings. */
    @Volatile
    var enabled = true

    fun adapt(text: String): String = if (!enabled) text else swaps.fold(text) { now, (phone, computer) -> now.replace(phone, computer) }
}
