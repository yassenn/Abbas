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

    /** Drops a stored item whose text has grown since, so the longer one can take its place. */
    @Query("DELETE FROM ingested_items WHERE sourceKey = :sourceKey AND length(body) < :length")
    suspend fun deleteShorter(sourceKey: String, length: Int)

    /** Stores [items]; one that is stored already is replaced when it has more text now. */
    @Transaction
    suspend fun insertOrExtend(items: List<IngestedItemEntity>) {
        for (item in items) deleteShorter(item.sourceKey, item.body.codePointCount(0, item.body.length))
        insertItems(items)
    }

    /** Drops a stored item whose text is not [body] any more. */
    @Query("DELETE FROM ingested_items WHERE sourceKey = :sourceKey AND body != :body")
    suspend fun deleteChanged(sourceKey: String, body: String)

    /** Drops the stored items of [source] whose key starts with [prefix], except [sourceKey]. */
    @Query(
        "DELETE FROM ingested_items WHERE source = :source AND sourceKey != :sourceKey " +
            "AND substr(sourceKey, 1, length(:prefix)) = :prefix"
    )
    suspend fun deleteOtherVersions(source: String, prefix: String, sourceKey: String)

    /** Drops the items of [source] between two times that are not in [keys]. */
    @Query(
        "DELETE FROM ingested_items WHERE source = :source AND timestamp > :after AND timestamp < :before " +
            "AND sourceKey NOT IN (:keys)"
    )
    suspend fun deleteMissing(source: String, after: Long, before: Long, keys: List<String>)

    /**
     * Stores what a collector read. An event that was changed or a file that was edited takes the
     * place of what was stored for it, and a coming event that is no longer in the calendar (moved
     * or cancelled) goes. Returns how many items are new.
     */
    @Transaction
    suspend fun insertCurrent(items: List<IngestedItemEntity>, now: Long = System.currentTimeMillis()): Int {
        val events = items.filter { it.source == PersonalSource.CALENDAR.name }
        // Only up to the last event that was read: the calendar gives a limited number.
        if (events.isNotEmpty()) {
            deleteMissing(PersonalSource.CALENDAR.name, now, events.maxOf { it.timestamp }, events.map { it.sourceKey })
        }
        for (item in items) when (item.source) {
            PersonalSource.CALENDAR.name -> deleteChanged(item.sourceKey, item.body)
            // The key ends in the time the file was changed.
            PersonalSource.FILE.name ->
                deleteOtherVersions(item.source, item.sourceKey.substringBeforeLast(':') + ":", item.sourceKey)
        }
        return insertItems(items).count { it != -1L }
    }

    /**
     * Summarised items older than [cutoff] have served their purpose. Chats the user imported
     * are kept: they are old by nature and were added to be searched.
     */
    @Query("DELETE FROM ingested_items WHERE summarized = 1 AND timestamp < :cutoff AND source != 'IMPORT'")
    suspend fun pruneSummarized(cutoff: Long)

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

    @Query("DELETE FROM location_points WHERE time < :cutoff")
    suspend fun prunePoints(cutoff: Long)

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
