package ai.alal.desktop.data

import ai.alal.app.data.IngestedItemEntity
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Types

/** Mail read from the person's accounts, in the Android app's `ingested_items` table. The queries are its PersonalDao's. */
class DesktopMailDao internal constructor(connection: Connection) {
    private val sql = Sql(connection)

    /** Saves what is new and returns how many that were: a message already stored is skipped. */
    fun insert(items: List<IngestedItemEntity>): Int = sql.transaction {
        items.sumOf { item ->
            update(
                "INSERT OR IGNORE INTO ingested_items (source, sourceKey, app, sender, title, body, timestamp, summarized) VALUES (?, ?, ?, ?, ?, ?, ?, ?)"
            ) {
                setString(1, item.source)
                setString(2, item.sourceKey)
                setObject(3, item.app, Types.VARCHAR)
                setObject(4, item.sender, Types.VARCHAR)
                setObject(5, item.title, Types.VARCHAR)
                setString(6, item.body)
                setLong(7, item.timestamp)
                setInt(8, if (item.summarized) 1 else 0)
            }
        }
    }

    /** Newest first. */
    fun recent(limit: Int): List<IngestedItemEntity> =
        sql.query("SELECT * FROM ingested_items ORDER BY timestamp DESC, id DESC LIMIT ?", { setInt(1, limit) }) { it.item() }

    fun markSummarized(ids: List<Long>): Unit = sql.transaction {
        ids.forEach { id -> update("UPDATE ingested_items SET summarized = 1 WHERE id = ?") { setLong(1, id) } }
    }

    /** Summarized mail older than [cutoff] has served its purpose. */
    fun pruneSummarized(cutoff: Long) {
        sql.update("DELETE FROM ingested_items WHERE summarized = 1 AND timestamp < ?") { setLong(1, cutoff) }
    }

    fun deleteAccount(id: String) {
        val prefix = "email:$id:"
        sql.update("DELETE FROM ingested_items WHERE substr(sourceKey, 1, ?) = ?") { setInt(1, prefix.length); setString(2, prefix) }
    }

    private fun ResultSet.item() = IngestedItemEntity(
        id = getLong("id"), source = getString("source"), sourceKey = getString("sourceKey"), app = getString("app"),
        sender = getString("sender"), title = getString("title"), body = getString("body"), timestamp = getLong("timestamp"),
        summarized = getInt("summarized") != 0,
    )
}
