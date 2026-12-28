package ai.alal.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

data class SourceCount(val source: String, val count: Int)

data class SourceStat(val source: String, val count: Int, val oldest: Long, val newest: Long)

data class RangeStat(val count: Int, val oldest: Long?, val newest: Long?)

/** A short name for [text], for the key of one version of an item. */
internal fun textKey(text: String): String =
    java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(8).joinToString("") { "%02x".format(it) }

/**
 * What to store when [item] is read again and [stored] is the text under its key: nothing when it
 * is all there, the longer text under the same key when it goes on where the stored one ends, and
 * otherwise (messages were removed or changed since) a row of its own next to the stored one.
 */
internal fun extending(stored: String?, item: IngestedItemEntity): IngestedItemEntity? = when {
    stored == null -> item
    stored.startsWith(item.body) -> null
    item.body.startsWith(stored) -> item
    else -> item.copy(sourceKey = "${item.sourceKey}:${textKey(item.body)}")
}

@Dao
interface PersonalDao {

    // ── Ingested items ────────────────────────────────────────────

    /** Duplicates (same sourceKey) are skipped; returns -1 for those rows. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertItems(items: List<IngestedItemEntity>): List<Long>

    @Query("SELECT * FROM ingested_items WHERE summarized = 0 ORDER BY timestamp ASC LIMIT :limit")
    suspend fun unsummarized(limit: Int): List<IngestedItemEntity>

    @Query("UPDATE ingested_items SET summarized = 1 WHERE id IN (:ids)")
    suspend fun markSummarized(ids: List<Long>)

    @Query("SELECT * FROM ingested_items WHERE timestamp >= :since ORDER BY timestamp DESC LIMIT :limit")
    suspend fun recentItems(since: Long, limit: Int): List<IngestedItemEntity>

    /** Older history mentioning [term] (e.g. a person's name), newest first. */
    @Query(
        "SELECT * FROM ingested_items WHERE timestamp < :before AND " +
            "(body LIKE '%' || :term || '%' OR sender LIKE '%' || :term || '%' OR title LIKE '%' || :term || '%') " +
            "ORDER BY timestamp DESC LIMIT :limit"
    )
    suspend fun searchItems(term: String, before: Long, limit: Int): List<IngestedItemEntity>

    @Query("SELECT COUNT(*) FROM ingested_items WHERE summarized = 0")
    fun pendingCount(): Flow<Int>

    @Query("SELECT source, COUNT(*) AS count FROM ingested_items GROUP BY source")
    fun countsBySource(): Flow<List<SourceCount>>

    @Query("SELECT * FROM ingested_items WHERE sourceKey = :sourceKey")
    suspend fun itemByKey(sourceKey: String): IngestedItemEntity?

    /** New words for a stored item. With [news] the next summary reads it again. */
    @Query("UPDATE ingested_items SET body = :body, summarized = CASE WHEN :news THEN 0 ELSE summarized END WHERE id = :id")
    suspend fun rewordItem(id: Long, body: String, news: Boolean)

    /** Drops a stored item that is about to be stored again with all of its text and more. */
    @Query("DELETE FROM ingested_items WHERE id = :id")
    suspend fun deleteForLonger(id: Long)

    /** Stores [items] without losing a word of what is stored: see [extending]. */
    @Transaction
    suspend fun insertOrExtend(items: List<IngestedItemEntity>) {
        for (item in items) {
            val stored = itemByKey(item.sourceKey)
            val change = extending(stored?.body, item)
            if (change == null) continue
            if (stored != null && change.sourceKey == stored.sourceKey) deleteForLonger(stored.id)
            insertItems(listOf(change))
        }
    }

    @Query("DELETE FROM ingested_items")
    suspend fun deleteAllItems()

    // ── Digests ───────────────────────────────────────────────────

    @Insert
    suspend fun insertDigest(digest: DigestEntity): Long

    /** Pinned first, then newest first. */
    @Query("SELECT * FROM digests ORDER BY pinned DESC, createdAt DESC LIMIT 200")
    fun digests(): Flow<List<DigestEntity>>

    @Query("SELECT * FROM digests WHERE id = :id")
    suspend fun digest(id: Long): DigestEntity?

    @Query("UPDATE digests SET title = :title, updatedAt = :now WHERE id = :id")
    suspend fun renameDigest(id: Long, title: String?, now: Long)

    @Query("UPDATE digests SET pinned = :pinned WHERE id = :id")
    suspend fun setDigestPinned(id: Long, pinned: Boolean)

    @Query("UPDATE digests SET summary = :summary, updatedAt = :now WHERE id = :id")
    suspend fun updateDigestText(id: Long, summary: String, now: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertLinks(links: List<SummaryLinkEntity>)

    /** Parents of [childId], in the order they were linked. */
    @Query(
        "SELECT d.* FROM digests d JOIN summary_links l ON l.parentId = d.id " +
            "WHERE l.childId = :childId ORDER BY d.createdAt ASC"
    )
    suspend fun parentsOf(childId: Long): List<DigestEntity>

    @Query("SELECT * FROM summary_prompts ORDER BY id ASC")
    fun promptPresets(): Flow<List<SummaryPromptEntity>>

    @Insert
    suspend fun insertPromptPreset(preset: SummaryPromptEntity): Long

    @Query("UPDATE summary_prompts SET name = :name WHERE id = :id")
    suspend fun renamePromptPreset(id: Long, name: String)

    @Query("DELETE FROM summary_prompts WHERE id = :id")
    suspend fun deletePromptPreset(id: Long)

    @Query("SELECT childId, COUNT(*) AS count FROM summary_links GROUP BY childId")
    fun linkCounts(): Flow<List<LinkCount>>

    @Query("SELECT * FROM summary_links")
    fun allLinks(): Flow<List<SummaryLinkEntity>>

    @Query("SELECT * FROM ingested_items WHERE timestamp BETWEEN :start AND :end ORDER BY timestamp ASC LIMIT :limit")
    suspend fun itemsBetween(start: Long, end: Long, limit: Int): List<IngestedItemEntity>

    @Query("SELECT * FROM digests ORDER BY createdAt DESC LIMIT 1")
    suspend fun latestDigest(): DigestEntity?

    @Query("DELETE FROM digests WHERE id = :id")
    suspend fun deleteDigest(id: Long)

    @Query("DELETE FROM digests")
    suspend fun deleteAllDigests()

    // ── To-dos ────────────────────────────────────────────────────

    @Insert
    suspend fun insertTodos(todos: List<TodoEntity>)

    /** Open first, then by due date (undated last), newest first. */
    @Query("SELECT * FROM todos ORDER BY done ASC, CASE WHEN dueAt IS NULL THEN 1 ELSE 0 END, dueAt ASC, createdAt DESC")
    fun todos(): Flow<List<TodoEntity>>

    @Query("SELECT * FROM todos WHERE done = 0 ORDER BY CASE WHEN dueAt IS NULL THEN 1 ELSE 0 END, dueAt ASC LIMIT :limit")
    suspend fun openTodos(limit: Int): List<TodoEntity>

    @Query("UPDATE todos SET done = :done WHERE id = :id")
    suspend fun setTodoDone(id: Long, done: Boolean)

    @Query("DELETE FROM todos WHERE id = :id")
    suspend fun deleteTodo(id: Long)

    @Query("DELETE FROM todos WHERE done = 1")
    suspend fun deleteDoneTodos()

    @Query("DELETE FROM todos")
    suspend fun deleteAllTodos()

    // ── Location ──────────────────────────────────────────────────

    @Insert
    suspend fun insertPoint(point: LocationPointEntity)

    @Query("SELECT * FROM location_points WHERE time >= :since ORDER BY time ASC")
    suspend fun pointsSince(since: Long): List<LocationPointEntity>

    @Query("DELETE FROM location_points")
    suspend fun deleteAllPoints()

    // ── Read-only queries for the on-device MCP tool server ───────

    @Query(
        "SELECT source, COUNT(*) AS count, MIN(timestamp) AS oldest, MAX(timestamp) AS newest " +
            "FROM ingested_items GROUP BY source"
    )
    suspend fun sourceStats(): List<SourceStat>

    /** [pattern] is a LIKE pattern (already escaped with '\') or '%' for everything; [source] null = any. */
    @Query(
        "SELECT * FROM ingested_items WHERE (:source IS NULL OR source = :source) " +
            "AND timestamp >= :since AND timestamp <= :until " +
            "AND (body LIKE :pattern ESCAPE '\\' OR sender LIKE :pattern ESCAPE '\\' " +
            "OR title LIKE :pattern ESCAPE '\\') " +
            "ORDER BY timestamp DESC LIMIT :limit"
    )
    suspend fun queryItems(pattern: String, source: String?, since: Long, until: Long, limit: Int): List<IngestedItemEntity>

    @Query("SELECT * FROM ingested_items WHERE id = :id")
    suspend fun itemById(id: Long): IngestedItemEntity?

    @Query("SELECT * FROM todos WHERE (:includeDone = 1 OR done = 0) ORDER BY done ASC, createdAt DESC LIMIT :limit")
    suspend fun todosForTools(includeDone: Boolean, limit: Int): List<TodoEntity>

    @Query("SELECT * FROM location_points WHERE time >= :since AND time <= :until ORDER BY time DESC LIMIT :limit")
    suspend fun pointsBetween(since: Long, until: Long, limit: Int): List<LocationPointEntity>

    // ── Read-only paged queries for the "Collected data" browser ──

    /** [pattern] is a LIKE pattern already escaped with '\' (or '%' for everything). */
    @Query(
        "SELECT * FROM ingested_items WHERE source = :source " +
            "AND (body LIKE :pattern ESCAPE '\\' OR sender LIKE :pattern ESCAPE '\\' " +
            "OR title LIKE :pattern ESCAPE '\\') " +
            "ORDER BY timestamp DESC, id DESC LIMIT :limit OFFSET :offset"
    )
    suspend fun itemsPage(source: String, pattern: String, limit: Int, offset: Int): List<IngestedItemEntity>

    @Query(
        "SELECT * FROM todos WHERE text LIKE :pattern ESCAPE '\\' " +
            "ORDER BY createdAt DESC, id DESC LIMIT :limit OFFSET :offset"
    )
    suspend fun todosPage(pattern: String, limit: Int, offset: Int): List<TodoEntity>

    @Query("SELECT * FROM location_points ORDER BY time DESC LIMIT :limit OFFSET :offset")
    suspend fun pointsPage(limit: Int, offset: Int): List<LocationPointEntity>

    @Query("SELECT COUNT(*) AS count, MIN(createdAt) AS oldest, MAX(createdAt) AS newest FROM todos")
    suspend fun todoStat(): RangeStat

    @Query("SELECT COUNT(*) AS count, MIN(time) AS oldest, MAX(time) AS newest FROM location_points")
    suspend fun pointStat(): RangeStat
}
