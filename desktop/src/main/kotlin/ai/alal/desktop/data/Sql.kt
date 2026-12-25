package ai.alal.desktop.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet

/**
 * Small JDBC helpers shared by the hand-written DAOs. Every call holds the connection's
 * lock for the time the statement takes: run them off the UI thread.
 */
internal class Sql(private val connection: Connection) {
    private val _revision = MutableStateFlow(0L)

    /** Goes up after every write, so lists that were read before know to read again. */
    val revision: StateFlow<Long> = _revision.asStateFlow()

    fun <T> query(sql: String, bind: PreparedStatement.() -> Unit = {}, row: (ResultSet) -> T): List<T> =
        synchronized(connection) {
            connection.prepareStatement(sql).use { statement ->
                statement.bind()
                statement.executeQuery().use { rows -> buildList { while (rows.next()) add(row(rows)) } }
            }
        }

    fun update(sql: String, bind: PreparedStatement.() -> Unit = {}): Int {
        val changed = synchronized(connection) { run(sql, bind) }
        _revision.update { it + 1 }
        return changed
    }

    /** Runs an INSERT and returns the new row's id. */
    fun insert(sql: String, bind: PreparedStatement.() -> Unit): Long {
        val id = synchronized(connection) { insertLocked(sql, bind) }
        _revision.update { it + 1 }
        return id
    }

    /** Everything [block] writes is saved together, or not at all. */
    fun <T> transaction(block: Writer.() -> T): T {
        val result = synchronized(connection) {
            connection.autoCommit = false
            try {
                val value = Writer().block()
                connection.commit()
                value
            } catch (e: Throwable) {
                runCatching { connection.rollback() }
                throw e
            } finally {
                connection.autoCommit = true
            }
        }
        _revision.update { it + 1 }
        return result
    }

    inner class Writer {
        fun update(sql: String, bind: PreparedStatement.() -> Unit = {}): Int = run(sql, bind)
        fun insert(sql: String, bind: PreparedStatement.() -> Unit): Long = insertLocked(sql, bind)
    }

    private fun run(sql: String, bind: PreparedStatement.() -> Unit): Int =
        connection.prepareStatement(sql).use { it.bind(); it.executeUpdate() }

    private fun insertLocked(sql: String, bind: PreparedStatement.() -> Unit): Long {
        run(sql, bind)
        return connection.createStatement().use { s ->
            s.executeQuery("SELECT last_insert_rowid()").use { rows -> rows.next(); rows.getLong(1) }
        }
    }
}
