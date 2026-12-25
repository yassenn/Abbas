package ai.alal.desktop.data

import ai.alal.app.data.ChatSessionEntity
import ai.alal.app.data.MessageDao
import ai.alal.app.data.MessageEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types

/**
 * The Android app's [MessageDao], written by hand over JDBC with the same SQL that Room
 * generates from its annotations. Calls block for the short time a query takes: run them
 * off the UI thread.
 */
class DesktopMessageDao internal constructor(private val connection: Connection) : MessageDao {
    // Bumped after every write so the Flow queries run again, as Room's do.
    private val changes = MutableStateFlow(0L)

    fun sessions(): List<ChatSessionEntity> =
        query("SELECT * FROM chat_sessions ORDER BY timestamp DESC") { it.session() }

    fun messages(sessionId: String): List<MessageEntity> =
        query("SELECT * FROM messages WHERE sessionId = ? ORDER BY timestamp ASC", { setString(1, sessionId) }) { it.message() }

    override fun getMessagesForSession(sessionId: String): Flow<List<MessageEntity>> = changes.map { messages(sessionId) }

    override fun getAllSessions(): Flow<List<ChatSessionEntity>> = changes.map { sessions() }

    override suspend fun insertMessage(message: MessageEntity) = write(
        "INSERT OR REPLACE INTO messages (id, sessionId, text, isUser, timestamp, thought, thoughtTimeMs, " +
            "generationTimeMs, tokensPerSecond, cloudModel) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
    ) {
        setString(1, message.id)
        setString(2, message.sessionId)
        setString(3, message.text)
        setInt(4, if (message.isUser) 1 else 0)
        setLong(5, message.timestamp)
        setObject(6, message.thought, Types.VARCHAR)
        setObject(7, message.thoughtTimeMs, Types.BIGINT)
        setObject(8, message.generationTimeMs, Types.BIGINT)
        setObject(9, message.tokensPerSecond, Types.DOUBLE)
        setObject(10, message.cloudModel, Types.VARCHAR)
    }

    override suspend fun deleteMessagesForSession(sessionId: String) {
        write("DELETE FROM message_sources WHERE messageId IN (SELECT id FROM messages WHERE sessionId = ?)") { setString(1, sessionId) }
        write("DELETE FROM messages WHERE sessionId = ?") { setString(1, sessionId) }
    }

    /** The names of the documents each reply of a conversation was written from, by message id. */
    fun sources(sessionId: String): Map<String, List<String>> = query(
        "SELECT s.messageId, s.title FROM message_sources s JOIN messages m ON m.id = s.messageId " +
            "WHERE m.sessionId = ? ORDER BY s.messageId, s.ordinal",
        { setString(1, sessionId) },
    ) { it.getString(1) to it.getString(2) }.groupBy({ it.first }, { it.second })

    fun setSources(messageId: String, titles: List<String>) {
        write("DELETE FROM message_sources WHERE messageId = ?") { setString(1, messageId) }
        titles.forEachIndexed { i, title ->
            write("INSERT INTO message_sources (messageId, ordinal, title) VALUES (?, ?, ?)") {
                setString(1, messageId); setInt(2, i); setString(3, title)
            }
        }
    }

    /** Whether a conversation answers from the document library. On, until it is turned off. */
    fun usesDocuments(sessionId: String): Boolean =
        query("SELECT useDocuments FROM chat_options WHERE sessionId = ?", { setString(1, sessionId) }) { it.getInt(1) != 0 }
            .firstOrNull() ?: true

    fun setUsesDocuments(sessionId: String, on: Boolean) = write(
        "INSERT OR REPLACE INTO chat_options (sessionId, useDocuments) VALUES (?, ?)"
    ) { setString(1, sessionId); setInt(2, if (on) 1 else 0) }

    override suspend fun deleteMessage(messageId: String) =
        write("DELETE FROM messages WHERE id = ?") { setString(1, messageId) }

    override suspend fun insertSession(session: ChatSessionEntity) = write(
        "INSERT OR REPLACE INTO chat_sessions (id, title, lastMessage, timestamp) VALUES (?, ?, ?, ?)"
    ) {
        setString(1, session.id)
        setString(2, session.title)
        setString(3, session.lastMessage)
        setLong(4, session.timestamp)
    }

    override suspend fun deleteSession(sessionId: String) {
        write("DELETE FROM chat_options WHERE sessionId = ?") { setString(1, sessionId) }
        write("DELETE FROM chat_sessions WHERE id = ?") { setString(1, sessionId) }
    }

    override suspend fun updateSession(sessionId: String, title: String, lastMessage: String, timestamp: Long) = write(
        "UPDATE chat_sessions SET title = ?, lastMessage = ?, timestamp = ? WHERE id = ?"
    ) {
        setString(1, title)
        setString(2, lastMessage)
        setLong(3, timestamp)
        setString(4, sessionId)
    }

    private fun write(sql: String, bind: PreparedStatement.() -> Unit) {
        synchronized(connection) {
            connection.prepareStatement(sql).use { it.bind(); it.executeUpdate() }
        }
        changes.update { it + 1 }
    }

    private fun <T> query(sql: String, bind: PreparedStatement.() -> Unit = {}, row: (ResultSet) -> T): List<T> =
        synchronized(connection) {
            connection.prepareStatement(sql).use { statement ->
                statement.bind()
                statement.executeQuery().use { rows ->
                    buildList { while (rows.next()) add(row(rows)) }
                }
            }
        }

    private fun ResultSet.session() = ChatSessionEntity(
        id = getString("id"), title = getString("title"),
        lastMessage = getString("lastMessage"), timestamp = getLong("timestamp"),
    )

    private fun ResultSet.message() = MessageEntity(
        id = getString("id"),
        sessionId = getString("sessionId"),
        text = getString("text"),
        isUser = getInt("isUser") != 0,
        timestamp = getLong("timestamp"),
        thought = getString("thought"),
        thoughtTimeMs = getLong("thoughtTimeMs").takeUnless { wasNull() },
        generationTimeMs = getLong("generationTimeMs").takeUnless { wasNull() },
        tokensPerSecond = getDouble("tokensPerSecond").takeUnless { wasNull() },
        cloudModel = getString("cloudModel"),
    )
}
