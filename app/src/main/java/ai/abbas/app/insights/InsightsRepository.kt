package ai.abbas.app.insights

import android.content.Context
import ai.abbas.app.data.AppDatabase
import ai.abbas.app.repository.KnowledgeRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.TimeZone

/** One row in the data view. */
data class DataTypeInfo(
    val type: DataType,
    val count: Long,
    val minTs: Long?,
    val maxTs: Long?,
    val storage: String,
    val encrypted: Boolean,
    val retention: String,
    val browsable: Boolean,
    val deletable: Boolean
)

/** A browsable record, already reduced to display strings. */
data class RecordRow(val id: String, val title: String, val subtitle: String, val ts: Long?)

/** All DB / file / OS reads happen on Dispatchers.IO. Everything here stays on-device. */
class InsightsRepository(private val context: Context) {
    private val db = AppDatabase.getInstance(context)
    private val msgDao = db.messageDao()
    private val kDao = db.knowledgeDao()
    private val usage = UsageStatsSource(context)

    fun usageSource() = usage

    suspend fun dataTypes(): List<DataTypeInfo> = withContext(Dispatchers.IO) {
        val m = msgDao.messageCountRange()
        val s = msgDao.sessionCountRange()
        val d = kDao.documentCountRange()
        val vec = File(context.filesDir, "vectors.bin")
        val ids = File(context.filesDir, "ids.txt")
        val vecCount = if (ids.exists()) ids.useLines { it.count { l -> l.isNotBlank() } }.toLong() else 0L
        val sqlcipher = "knowledge_database (SQLCipher)"
        listOf(
            DataTypeInfo(DataType.CHAT_MESSAGES, m.count.toLong(), m.minTs, m.maxTs, sqlcipher, true, "Until you delete it", true, true),
            DataTypeInfo(DataType.CHAT_SESSIONS, s.count.toLong(), s.minTs, s.maxTs, sqlcipher, true, "Until you delete it", true, true),
            DataTypeInfo(DataType.DOCUMENTS, d.count.toLong(), d.minTs, d.maxTs, sqlcipher, true, "Until you delete it", true, true),
            DataTypeInfo(DataType.DOCUMENT_CHUNKS, kDao.chunkCount().toLong(), null, null, sqlcipher, true, "Deleted with its document", true, false),
            DataTypeInfo(
                DataType.EMBEDDINGS, vecCount, null, vec.takeIf { it.exists() }?.lastModified(),
                "filesDir/vectors.bin (EncryptedFile AES-256-GCM)", true, "Deleted with its document", false, false
            ),
            DataTypeInfo(
                DataType.APP_USAGE, 0, null, null, "Not stored; read live from Android UsageStats",
                false, "OS keeps ~7-10 days; app keeps none", false, false
            )
        )
    }

    suspend fun page(type: DataType, query: String, page: Int, size: Int = PAGE_SIZE): List<RecordRow> =
        withContext(Dispatchers.IO) {
            val q = query.trim().replace("%", "").replace("_", "")
            val off = page * size
            when (type) {
                DataType.CHAT_MESSAGES -> msgDao.pageMessages(q, size, off).map {
                    RecordRow(it.id, (if (it.isUser) "You" else "Model") + " • " + it.text.take(80).replace('\n', ' '), "session ${it.sessionId.take(8)}", it.timestamp)
                }
                DataType.CHAT_SESSIONS -> msgDao.pageSessions(q, size, off).map {
                    RecordRow(it.id, it.title, it.lastMessage.take(80).replace('\n', ' '), it.timestamp)
                }
                DataType.DOCUMENTS -> kDao.pageDocuments(q, size, off).map {
                    RecordRow(it.id.toString(), it.title, if (it.sessionId == null) "unattached" else "chat ${it.sessionId.take(8)}", it.addedAt)
                }
                DataType.DOCUMENT_CHUNKS -> kDao.pageChunks(q, size, off).map {
                    RecordRow(it.id.toString(), it.text.take(100).replace('\n', ' '), "doc ${it.docId} • part ${it.ordinal}", null)
                }
                else -> emptyList()
            }
        }

    /** Per-type delete. Chunks/embeddings are removed via their documents so the vector store stays consistent. */
    suspend fun deleteAll(type: DataType) = withContext(Dispatchers.IO) {
        when (type) {
            DataType.CHAT_MESSAGES -> msgDao.deleteAllMessages()
            DataType.CHAT_SESSIONS -> { // sessions own messages & documents; remove them together
                msgDao.deleteAllMessages(); msgDao.deleteAllSessions()
                KnowledgeRepository.getInstance(context).deleteAllDocuments()
            }
            DataType.DOCUMENTS -> KnowledgeRepository.getInstance(context).deleteAllDocuments()
            else -> Unit
        }
    }

    // ---- Summaries inputs ----

    suspend fun chatInsight(g: Granularity, nowMs: Long = System.currentTimeMillis(), tz: TimeZone = TimeZone.getDefault()): TypeInsight =
        withContext(Dispatchers.IO) {
            val p = Period.of(g, nowMs, tz)
            val rows = msgDao.getMessageRowsSince(p.prevStartMs).map {
                MessageRow(it.sessionId, it.isUser, it.timestamp, it.textLen, it.tokensPerSecond, it.generationTimeMs)
            }
            val titles = msgDao.getSessionTitles().associate { it.id to it.title }
            SummaryPromptBuilder.chatInsight(ChatAggregator.aggregate(rows, titles, p, tz))
        }

    suspend fun documentInsight(g: Granularity, nowMs: Long = System.currentTimeMillis(), tz: TimeZone = TimeZone.getDefault()): TypeInsight =
        withContext(Dispatchers.IO) {
            val rows = kDao.getDocRows().map { DocRow(it.title, it.sessionId, it.addedAt, it.chunkCount) }
            SummaryPromptBuilder.documentInsight(DocumentAggregator.aggregate(rows, Period.of(g, nowMs, tz)))
        }

    /** Usage slices for the last [days] days (+ the equally long window before, for deltas). */
    suspend fun loadUsage(days: Int, nowMs: Long = System.currentTimeMillis(), tz: TimeZone = TimeZone.getDefault()): UsageStatsSource.Result? =
        withContext(Dispatchers.IO) {
            if (!usage.hasAccess()) return@withContext null
            val p = Period.of(if (days <= 1) Granularity.DAILY else Granularity.WEEKLY, nowMs, tz)
            val start = if (days > 7) p.startMs - (days - 7) * 86_400_000L else p.prevStartMs
            usage.load(start, p.endMs)
        }

    suspend fun usageInsight(g: Granularity, nowMs: Long = System.currentTimeMillis(), tz: TimeZone = TimeZone.getDefault()): TypeInsight =
        withContext(Dispatchers.IO) {
            val r = loadUsage(g.days, nowMs, tz) ?: return@withContext TypeInsight("App usage", emptyList())
            SummaryPromptBuilder.usageInsight(UsageAggregator.aggregate(r.slices, r.unlocks, Period.of(g, nowMs, tz), tz))
        }

    companion object { const val PAGE_SIZE = 30 }
}
