package ai.alal.desktop.data

import ai.alal.app.data.DigestEntity
import ai.alal.app.data.IngestedItemEntity
import ai.alal.app.personal.SummaryStore
import kotlinx.coroutines.flow.StateFlow
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Types

/**
 * Where summaries are kept: the Android app's `digests` and `summary_links` tables, behind
 * the shared [SummaryStore] interface that its SummaryManager writes through.
 */
class DesktopSummaryStore internal constructor(connection: Connection) : SummaryStore {
    private val sql = Sql(connection)

    val revision: StateFlow<Long> get() = sql.revision

    /** Pinned first, then newest first. */
    fun list(): List<DigestEntity> =
        sql.query("SELECT * FROM digests ORDER BY pinned DESC, createdAt DESC, id DESC") { it.digest() }

    override suspend fun create(entity: DigestEntity, parentIds: List<Long>): Long = sql.transaction {
        val id = insert(
            "INSERT INTO digests (createdAt, periodStart, periodEnd, itemCount, summary, title, updatedAt, pinned, sourceRef, prompt) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
        ) {
            setLong(1, entity.createdAt)
            setLong(2, entity.periodStart)
            setLong(3, entity.periodEnd)
            setInt(4, entity.itemCount)
            setString(5, entity.summary)
            setObject(6, entity.title, Types.VARCHAR)
            setLong(7, entity.updatedAt)
            setInt(8, if (entity.pinned) 1 else 0)
            setObject(9, entity.sourceRef, Types.VARCHAR)
            setObject(10, entity.prompt, Types.VARCHAR)
        }
        parentIds.distinct().forEach { parent ->
            update("INSERT OR IGNORE INTO summary_links (childId, parentId) VALUES (?, ?)") { setLong(1, id); setLong(2, parent) }
        }
        id
    }

    override suspend fun get(id: Long): DigestEntity? =
        sql.query("SELECT * FROM digests WHERE id = ?", { setLong(1, id) }) { it.digest() }.firstOrNull()

    override suspend fun parents(id: Long): List<DigestEntity> = sql.query(
        "SELECT d.* FROM digests d JOIN summary_links l ON l.parentId = d.id WHERE l.childId = ? ORDER BY d.createdAt",
        { setLong(1, id) },
    ) { it.digest() }

    override suspend fun updateText(id: Long, text: String, now: Long) {
        sql.update("UPDATE digests SET summary = ?, updatedAt = ? WHERE id = ?") { setString(1, text); setLong(2, now); setLong(3, id) }
    }

    override suspend fun rename(id: Long, title: String?, now: Long) {
        sql.update("UPDATE digests SET title = ?, updatedAt = ? WHERE id = ?") {
            setObject(1, title, Types.VARCHAR); setLong(2, now); setLong(3, id)
        }
    }

    override suspend fun setPinned(id: Long, pinned: Boolean) {
        sql.update("UPDATE digests SET pinned = ? WHERE id = ?") { setInt(1, if (pinned) 1 else 0); setLong(2, id) }
    }

    override suspend fun delete(id: Long) {
        sql.update("DELETE FROM digests WHERE id = ?") { setLong(1, id) }
    }

    /** Only asked for when a summary of mail is written again, which the desktop does not offer. */
    override suspend fun itemsForPeriod(start: Long, end: Long): List<IngestedItemEntity> = emptyList()

    private fun ResultSet.digest() = DigestEntity(
        id = getLong("id"), createdAt = getLong("createdAt"), periodStart = getLong("periodStart"),
        periodEnd = getLong("periodEnd"), itemCount = getInt("itemCount"), summary = getString("summary"),
        title = getString("title"), updatedAt = getLong("updatedAt"), pinned = getInt("pinned") != 0,
        sourceRef = getString("sourceRef"), prompt = getString("prompt"),
    )
}
