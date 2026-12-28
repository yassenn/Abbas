package ai.alal.app.personal.index

import ai.alal.app.data.AppDatabase
import ai.alal.app.data.PersonalIndexEntity
import ai.alal.app.data.PersonalSource
import ai.alal.app.personal.PersonalSummarizer
import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** One search result: the item's id, origin, time and its indexed text. */
data class PersonalHit(
    val itemId: Long,
    val source: String,
    val timestamp: Long,
    val text: String,
    val score: Double,
    /** Raw BM25 score: the value [ContextPolicy.BM25_THRESHOLD] is defined against. */
    val bm25: Double = 0.0
)

/**
 * On-device search over everything collected into `ingested_items`. Fully local:
 * BM25 keyword ranking (no embedding engine exists in the app) with a mild recency boost.
 * Never logs content.
 */
object PersonalIndex {
    private const val BATCH = 200
    private const val MAX_CANDIDATES = 5000
    private val indexLock = Mutex()
    private val rowCache = IndexRowCache(MAX_CANDIDATES)

    /** Drops the in-memory copy of the newest index rows (call after deleting collected data). */
    fun dropCache() = rowCache.clear()

    /** Indexes every not-yet-indexed item in batches and sweeps rows of deleted items. Returns rows added. */
    suspend fun indexPending(context: Context): Int = withContext(Dispatchers.IO) {
        indexLock.withLock {
            val db = AppDatabase.getInstance(context.applicationContext)
            val dao = db.personalIndexDao()
            dao.deleteOrphans()
            var added = 0
            while (true) {
                val items = dao.unindexed(BATCH)
                if (items.isEmpty()) break
                val rows = items.map { item ->
                    // One-time codes are marked as indexed with empty text so they are never searchable.
                    val text = if (PersonalSummarizer.isNoise(item)) "" else PersonalIndexText.build(
                        item.source, item.timestamp, item.sender, item.title, item.app, item.body
                    )
                    PersonalIndexEntity(item.id, item.source, item.timestamp, text)
                }
                dao.upsert(rows)
                added += rows.size
            }
            rowCache.clear()
            added
        }
    }

    /** Top [k] items for [query], optionally limited to one [source] and a [since]..[until] time range (epoch ms). */
    suspend fun search(
        context: Context,
        query: String,
        k: Int = 8,
        source: PersonalSource? = null,
        since: Long? = null,
        until: Long? = null
    ): List<PersonalHit> = withContext(Dispatchers.IO) {
        val dao = AppDatabase.getInstance(context.applicationContext).personalIndexDao()
        val from = since ?: 0L
        val to = until ?: Long.MAX_VALUE
        suspend fun load(src: String?, a: Long, b: Long) = dao.candidates(src, a, b, MAX_CANDIDATES)
            .map { PersonalRanker.Candidate(it.itemId, it.source, it.timestamp, it.text) }
        // Reading and decrypting the rows is the slow part (0.6 to 2.4 s on a phone with 75,000
        // items); ranking them takes milliseconds. So the newest rows are kept for a few minutes.
        val rows = rowCache.rows(source?.name, from, to)
            ?: (if (rowCache.isFresh()) null else {
                rowCache.put(load(null, 0L, Long.MAX_VALUE))
                rowCache.rows(source?.name, from, to)
            })
            ?: load(source?.name, from, to)
        val now = System.currentTimeMillis()
        var ranked = PersonalRanker.rank(query, rows, k, now)
        // Only the newest rows were looked at. When they do not hold enough matches, the older ones
        // that contain a word of the question are ranked with them.
        val words = if (ranked.size < k && rows.size >= MAX_CANDIDATES) PersonalRanker.olderWords(query) else null
        if (words != null) {
            val held = rows.mapTo(HashSet()) { it.itemId }
            val older = dao.matching(
                source?.name, from, minOf(to, rows.last().timestamp), words[0], words[1], words[2], words[3], MAX_CANDIDATES
            ).filter { it.itemId !in held }
                .map { PersonalRanker.Candidate(it.itemId, it.source, it.timestamp, it.text) }
            if (older.isNotEmpty()) ranked = PersonalRanker.rank(query, rows + older, k, now)
        }
        ranked.map { PersonalHit(it.candidate.itemId, it.candidate.source, it.candidate.timestamp, it.candidate.text, it.score, it.bm25) }
    }
}

/** Background indexing: once on app start / after collection, and periodically as a safety net. */
class PersonalIndexWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            PersonalIndex.indexPending(applicationContext)
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {
        private const val ONCE = "alal_personal_index_once"
        private const val LATER = "alal_personal_index_later"
        private const val PERIODIC = "alal_personal_index_periodic"

        /** Index new items soon; safe to call often. */
        fun enqueue(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                ONCE, ExistingWorkPolicy.APPEND_OR_REPLACE, OneTimeWorkRequestBuilder<PersonalIndexWorker>().build()
            )
        }

        /** One pass in a few minutes for everything that comes in until then: for sources that never pause. */
        fun enqueueLater(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                LATER, ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<PersonalIndexWorker>().setInitialDelay(5, TimeUnit.MINUTES).build()
            )
        }

        /** Enqueue an immediate pass and keep a periodic one scheduled. */
        fun start(context: Context) {
            enqueue(context)
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<PersonalIndexWorker>(3, TimeUnit.HOURS).build()
            )
        }
    }
}
