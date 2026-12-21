package ai.alal.app.agent

import android.content.Context
import ai.alal.app.data.AgentDao
import ai.alal.app.data.AgentMemoryEntity
import ai.alal.app.data.SecurityUtils
import ai.alal.app.mcp.MemoryItem
import ai.alal.app.mcp.MemoryKind
import ai.alal.app.mcp.MemoryRanker
import ai.alal.app.mcp.MemorySource

/** Memory switches, kept in the encrypted preferences. */
class MemoryPrefs(context: Context) {
    private val prefs = SecurityUtils.getEncryptedPrefs(context.applicationContext)

    /** Save what the agent wants to remember without asking each time. Off by default. */
    var autoSave: Boolean
        get() = prefs.getBoolean(KEY_AUTO, false)
        set(v) = prefs.edit().putBoolean(KEY_AUTO, v).apply()

    /** Give agent tasks the memory tools and recalled background. On by default. */
    var useInAgent: Boolean
        get() = prefs.getBoolean(KEY_AGENT, true)
        set(v) = prefs.edit().putBoolean(KEY_AGENT, v).apply()

    /** Chats where the user switched memory off. */
    var chatsWithoutMemory: Set<String>
        get() = prefs.getStringSet(KEY_CHATS_OFF, emptySet()).orEmpty().toSet()
        set(v) = prefs.edit().putStringSet(KEY_CHATS_OFF, v).apply()

    private companion object {
        const val KEY_AUTO = "agent_memory_auto_save"
        const val KEY_AGENT = "agent_memory_use_in_agent"
        const val KEY_CHATS_OFF = "agent_memory_chats_off"
    }
}

fun AgentMemoryEntity.toItem() = MemoryItem(
    id, runCatching { MemoryKind.valueOf(kind) }.getOrDefault(MemoryKind.FACT), text, updatedAt
)

/** The memory in the encrypted database. Nothing here leaves the device or is logged. */
class RoomMemorySource(private val dao: AgentDao, private val prefs: MemoryPrefs) : MemorySource {
    override val autoSave: Boolean get() = prefs.autoSave
    override suspend fun all(): List<MemoryItem> = dao.allMemories().map { it.toItem() }
    override suspend fun save(kind: MemoryKind, text: String): Long {
        val now = System.currentTimeMillis()
        return dao.insertMemory(AgentMemoryEntity(kind = kind.name, text = text, createdAt = now, updatedAt = now))
    }
}

object MemoryRecall {
    /** The recalled-memory text for one request, or "" when there is nothing relevant. Does I/O. */
    suspend fun block(dao: AgentDao, query: String): String =
        MemoryRanker.block(MemoryRanker.rank(query, dao.allMemories().map { it.toItem() }))
}
