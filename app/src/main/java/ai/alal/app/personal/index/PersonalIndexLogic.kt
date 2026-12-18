package ai.alal.app.personal.index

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
        val clipped = if (cleaned.length > MAX_BODY_CHARS) cleaned.take(MAX_BODY_CHARS).trimEnd() + "…" else cleaned
        return if (clipped.isEmpty()) head else "$head\n$clipped"
    }
}

object PersonalRanker {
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
