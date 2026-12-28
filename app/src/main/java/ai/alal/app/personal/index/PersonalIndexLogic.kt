package ai.alal.app.personal.index

import ai.alal.app.core.takeWhole
import ai.alal.app.core.NativeCore
import ai.alal.app.core.RustCore
import ai.alal.app.data.PersonalSource
import ai.alal.app.repository.Bm25
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.max
import kotlin.math.pow

/** Pure (Android-free) pieces of the personal index: text building and ranking. */
object PersonalIndexText {
    const val MAX_BODY_CHARS = 1000

    /**
     * Compact one-item text: `[SMS] 2026-12-09 14:30 | from: Ann | title | app` then the body
     * (whitespace collapsed, cut to [MAX_BODY_CHARS]). Blank fields are omitted.
     */
    fun build(
        source: String,
        timestamp: Long,
        sender: String?,
        title: String?,
        app: String?,
        body: String,
        zone: TimeZone = TimeZone.getDefault()
    ): String {
        val label = PersonalSource.values().firstOrNull { it.name == source }?.label ?: source
        RustCore.call {
            NativeCore.indexText(label, timestamp, zone.getOffset(timestamp), sender, title, app, body)
        }?.let { return it }
        return buildKotlin(label, timestamp, sender, title, app, body, zone)
    }

    /** Reference implementation and fallback for the Rust core. [label] is already resolved. */
    internal fun buildKotlin(
        label: String,
        timestamp: Long,
        sender: String?,
        title: String?,
        app: String?,
        body: String,
        zone: TimeZone = TimeZone.getDefault()
    ): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply { timeZone = zone }
        val head = buildList {
            add("[$label] ${fmt.format(java.util.Date(timestamp))}")
            sender?.trim()?.takeIf { it.isNotEmpty() }?.let { add("from: $it") }
            title?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            app?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
        }.joinToString(" | ")
        val cleaned = body.replace(Regex("\\s+"), " ").trim()
        val clipped = if (cleaned.length > MAX_BODY_CHARS) cleaned.takeWhole(MAX_BODY_CHARS).trimEnd() + "…" else cleaned
        return if (clipped.isEmpty()) head else "$head\n$clipped"
    }
}

object PersonalRanker {
    const val OLDER_WORDS = 4

    /**
     * Exactly [OLDER_WORDS] words to look for in rows too old to be held in memory, or null when
     * [query] has none. The most specific (longest) ones; a short list is padded by repeating.
     * "party" is looked up as "part": the index holds "parties" as written, not its stem.
     */
    fun olderWords(query: String): List<String>? {
        val words = Bm25.terms(query).distinct().sortedByDescending { it.length }.take(OLDER_WORDS)
            .map { if (it.length > 3 && it.endsWith("y")) it.dropLast(1) else it }
        if (words.isEmpty()) return null
        return List(OLDER_WORDS) { words[it.coerceAtMost(words.size - 1)] }
    }

    data class Candidate(val itemId: Long, val source: String, val timestamp: Long, val text: String)
    /** [score] is normalised and recency-boosted (ordering); [bm25] is the raw keyword score (gating). */
    data class Ranked(val candidate: Candidate, val score: Double, val bm25: Double = 0.0)

    /**
     * Keyword (BM25) relevance normalised to 0..1, multiplied by a mild recency boost
     * `1 + recencyWeight * 0.5^(ageDays / halfLifeDays)`. Items without any query-term match
     * are dropped, so recency alone never surfaces an item. Ties go to the newer item.
     */
    fun rank(
        query: String,
        candidates: List<Candidate>,
        k: Int,
        now: Long,
        recencyWeight: Double = 0.25,
        halfLifeDays: Double = 30.0,
        relativeFloor: Double = 0.2
    ): List<Ranked> {
        if (k <= 0 || candidates.isEmpty()) return emptyList()
        RustCore.call {
            NativeCore.personalRank(
                query,
                Array(candidates.size) { candidates[it].text },
                LongArray(candidates.size) { candidates[it].timestamp },
                k, now, recencyWeight, halfLifeDays, relativeFloor
            )
        }?.let { flat ->
            return List(flat.size / 3) { i -> Ranked(candidates[flat[3 * i].toInt()], flat[3 * i + 1], flat[3 * i + 2]) }
        }
        return rankKotlin(query, candidates, k, now, recencyWeight, halfLifeDays, relativeFloor)
    }

    /** Reference implementation and fallback for the Rust core. */
    internal fun rankKotlin(
        query: String,
        candidates: List<Candidate>,
        k: Int,
        now: Long,
        recencyWeight: Double = 0.25,
        halfLifeDays: Double = 30.0,
        relativeFloor: Double = 0.2
    ): List<Ranked> {
        if (k <= 0 || candidates.isEmpty()) return emptyList()
        val hits = Bm25.rankKotlin(
            query,
            candidates.map { Bm25.Doc(it.itemId, it.text) },
            candidates.size,
            relativeFloor
        )
        val best = hits.firstOrNull()?.score ?: return emptyList()
        val byId = candidates.associateBy { it.itemId }
        return hits.map { h ->
            val c = byId.getValue(h.key)
            val ageDays = max(0L, now - c.timestamp) / 86_400_000.0
            val recency = 0.5.pow(ageDays / halfLifeDays)
            Ranked(c, (h.score / best) * (1 + recencyWeight * recency), h.score)
        }.sortedWith(compareByDescending<Ranked> { it.score }.thenByDescending { it.candidate.timestamp })
            .take(k)
    }
}

/**
 * The newest index rows, kept in memory for a short while so a chat turn does not read and
 * decrypt thousands of rows for every question. Memory only: never written anywhere, dropped
 * after [ttlMs] and whenever the index changes. Pure Kotlin, unit tested.
 */
class IndexRowCache(
    private val maxRows: Int,
    private val ttlMs: Long = 5 * 60_000L,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private class Loaded(val rows: List<PersonalRanker.Candidate>, val complete: Boolean, val oldest: Long, val at: Long)

    @Volatile private var loaded: Loaded? = null

    /** Forget everything now (the index changed, or data was deleted). */
    fun clear() {
        loaded = null
    }

    /** Stores the newest rows, newest first; fewer than [maxRows] means the whole index is here. */
    fun put(newestFirst: List<PersonalRanker.Candidate>) {
        loaded = Loaded(
            newestFirst, newestFirst.size < maxRows,
            newestFirst.lastOrNull()?.timestamp ?: Long.MIN_VALUE, clock()
        )
    }

    /** True while rows are held and not yet too old. */
    fun isFresh(): Boolean {
        val l = loaded ?: return false
        if (clock() - l.at > ttlMs) { loaded = null; return false }
        return true
    }

    /**
     * The rows a database query with these filters would return, or null when the cache cannot
     * answer exactly (empty, too old, or the filter reaches past what is held): then ask the database.
     */
    fun rows(source: String?, since: Long, until: Long): List<PersonalRanker.Candidate>? {
        if (!isFresh()) return null
        val l = loaded ?: return null
        if (source == null && since <= 0L && until == Long.MAX_VALUE) return l.rows
        // Held: every row newer than `oldest`. A filter that reaches further back, or a source
        // filter over a partial cache, could miss rows the database would still return.
        if (!l.complete && (source != null || since <= l.oldest)) return null
        return l.rows.filter { (source == null || it.source == source) && it.timestamp >= since && it.timestamp <= until }
    }
}
