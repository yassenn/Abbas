package ai.abbas.app.data

/** Room projections used by the insights / data-view queries. */
data class CountRange(val count: Int, val minTs: Long?, val maxTs: Long?)

data class MessageRowDb(
    val sessionId: String,
    val isUser: Boolean,
    val timestamp: Long,
    val textLen: Int,
    val tokensPerSecond: Double?,
    val generationTimeMs: Long?
)

data class SessionTitleDb(val id: String, val title: String)

data class DocRowDb(val title: String, val sessionId: String?, val addedAt: Long, val chunkCount: Int)
