package ai.abbas.app.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface MessageDao {
    // Messages
    @Query("SELECT * FROM messages WHERE sessionId = :sessionId ORDER BY timestamp ASC")
    fun getMessagesForSession(sessionId: String): Flow<List<MessageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity)

    @Query("DELETE FROM messages WHERE sessionId = :sessionId")
    suspend fun deleteMessagesForSession(sessionId: String)

    @Query("DELETE FROM messages WHERE id = :messageId")
    suspend fun deleteMessage(messageId: String)

    // Sessions
    @Query("SELECT * FROM chat_sessions ORDER BY timestamp DESC")
    fun getAllSessions(): Flow<List<ChatSessionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSession(session: ChatSessionEntity)

    @Query("DELETE FROM chat_sessions WHERE id = :sessionId")
    suspend fun deleteSession(sessionId: String)

    // ---- Insights / data view (suspend + projections; callers run on Dispatchers.IO) ----

    /** Body-less projection of messages since [since]; keeps aggregation cheap. */
    @Query(
        "SELECT sessionId, isUser, timestamp, LENGTH(text) AS textLen, tokensPerSecond, generationTimeMs " +
            "FROM messages WHERE timestamp >= :since"
    )
    suspend fun getMessageRowsSince(since: Long): List<MessageRowDb>

    @Query("SELECT id, title FROM chat_sessions")
    suspend fun getSessionTitles(): List<SessionTitleDb>

    @Query("SELECT COUNT(*) AS count, MIN(timestamp) AS minTs, MAX(timestamp) AS maxTs FROM messages")
    suspend fun messageCountRange(): CountRange

    @Query("SELECT COUNT(*) AS count, MIN(timestamp) AS minTs, MAX(timestamp) AS maxTs FROM chat_sessions")
    suspend fun sessionCountRange(): CountRange

    @Query(
        "SELECT * FROM messages WHERE :q = '' OR text LIKE '%' || :q || '%' " +
            "ORDER BY timestamp DESC LIMIT :limit OFFSET :offset"
    )
    suspend fun pageMessages(q: String, limit: Int, offset: Int): List<MessageEntity>

    @Query(
        "SELECT * FROM chat_sessions WHERE :q = '' OR title LIKE '%' || :q || '%' OR lastMessage LIKE '%' || :q || '%' " +
            "ORDER BY timestamp DESC LIMIT :limit OFFSET :offset"
    )
    suspend fun pageSessions(q: String, limit: Int, offset: Int): List<ChatSessionEntity>

    @Query("DELETE FROM messages")
    suspend fun deleteAllMessages()

    @Query("DELETE FROM chat_sessions")
    suspend fun deleteAllSessions()

    @Query("UPDATE chat_sessions SET title = :title, lastMessage = :lastMessage, timestamp = :timestamp WHERE id = :sessionId")
    suspend fun updateSession(sessionId: String, title: String, lastMessage: String, timestamp: Long)
}
