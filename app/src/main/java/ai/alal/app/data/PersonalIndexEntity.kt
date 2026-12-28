package ai.alal.app.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * Search-index row for one [IngestedItemEntity]: its compact searchable [text]
 * (empty when the item was skipped, e.g. a one-time code). Lives in the encrypted
 * database; rows whose item no longer exists are ignored by queries and swept on
 * every indexing pass.
 */
@Entity(
    tableName = "personal_index",
    indices = [Index("source"), Index("timestamp")]
)
data class PersonalIndexEntity(
    @PrimaryKey val itemId: Long,
    val source: String,
    val timestamp: Long,
    val text: String
)

@Dao
interface PersonalIndexDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rows: List<PersonalIndexEntity>)

    /** Items not yet in the index, newest first so recent data becomes searchable first. */
    @Query(
        "SELECT * FROM ingested_items WHERE id NOT IN (SELECT itemId FROM personal_index) " +
            "ORDER BY timestamp DESC LIMIT :limit"
    )
    suspend fun unindexed(limit: Int): List<IngestedItemEntity>

    @Query("DELETE FROM personal_index WHERE itemId NOT IN (SELECT id FROM ingested_items)")
    suspend fun deleteOrphans()

    /** Drops the search text of [itemIds] only; the items stay and are indexed again. */
    @Query("DELETE FROM personal_index WHERE itemId IN (:itemIds)")
    suspend fun deleteFor(itemIds: List<Long>)

    @Query("DELETE FROM personal_index")
    suspend fun deleteAll()

    /** Searchable rows of existing items, newest first, optionally narrowed by source and time. */
    @Query(
        "SELECT * FROM personal_index WHERE text != '' " +
            "AND itemId IN (SELECT id FROM ingested_items) " +
            "AND (:source IS NULL OR source = :source) " +
            "AND timestamp >= :since AND timestamp <= :until " +
            "ORDER BY timestamp DESC LIMIT :limit"
    )
    suspend fun candidates(source: String?, since: Long, until: Long, limit: Int): List<PersonalIndexEntity>

    /** As [candidates], but only rows that contain at least one of the four words. */
    @Query(
        "SELECT * FROM personal_index WHERE text != '' " +
            "AND itemId IN (SELECT id FROM ingested_items) " +
            "AND (:source IS NULL OR source = :source) " +
            "AND timestamp >= :since AND timestamp <= :until " +
            "AND (text LIKE '%' || :a || '%' OR text LIKE '%' || :b || '%' " +
            "OR text LIKE '%' || :c || '%' OR text LIKE '%' || :d || '%') " +
            "ORDER BY timestamp DESC LIMIT :limit"
    )
    suspend fun matching(
        source: String?, since: Long, until: Long, a: String, b: String, c: String, d: String, limit: Int
    ): List<PersonalIndexEntity>
}
