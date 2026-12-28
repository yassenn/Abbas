package ai.alal.app.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "messages", indices = [Index(value = ["sessionId", "timestamp"])])
data class MessageEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val text: String,
    val isUser: Boolean,
    val timestamp: Long = System.currentTimeMillis(),
    val thought: String? = null,
    val thoughtTimeMs: Long? = null,
    val generationTimeMs: Long? = null,
    val tokensPerSecond: Double? = null,
    /** "Provider · model" when a cloud model wrote this reply; null for on-device replies. */
    val cloudModel: String? = null
)
