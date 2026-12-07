package ai.abbas.app.insights

import java.util.Calendar
import java.util.TimeZone

/** Lightweight message projection (no body text) so aggregation never loads chat content. */
data class MessageRow(
    val sessionId: String,
    val isUser: Boolean,
    val timestamp: Long,
    val textLen: Int,
    val tokensPerSecond: Double?,
    val generationTimeMs: Long?
)

data class DocRow(val title: String, val sessionId: String?, val addedAt: Long, val chunkCount: Int)

/** One foreground-usage slice of a single app within a single hour (already bucketed by the source). */
data class UsageSlice(val pkg: String, val label: String, val category: String, val hourStartMs: Long, val ms: Long)

private fun hourOf(ts: Long, tz: TimeZone): Int =
    Calendar.getInstance(tz).apply { timeInMillis = ts }.get(Calendar.HOUR_OF_DAY)

private fun topN(map: Map<String, Long>, n: Int) =
    map.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
        .take(n).map { Ranked(it.key, it.value) }

object ChatAggregator {
    fun aggregate(
        rows: List<MessageRow>,
        sessionTitles: Map<String, String>,
        period: Period,
        tz: TimeZone = TimeZone.getDefault(),
        topN: Int = 3
    ): ChatStats {
        val cur = rows.filter { period.contains(it.timestamp) }
        val prev = rows.count { period.previousContains(it.timestamp) }
        val bySession = cur.groupingBy { it.sessionId }.eachCount()
        val users = cur.filter { it.isUser }
        val bots = cur.filter { !it.isUser }
        val peak = cur.groupingBy { hourOf(it.timestamp, tz) }.eachCount()
            .maxWithOrNull(compareBy<Map.Entry<Int, Int>> { it.value }.thenByDescending { it.key })?.key
        val top = topN(bySession.mapKeys { sessionTitles[it.key] ?: "Untitled chat" }
            .entries.groupBy({ it.key }, { it.value.toLong() }).mapValues { it.value.sum() }, topN)
        return ChatStats(
            messages = Delta(cur.size.toLong(), prev.toLong()),
            userMessages = users.size,
            assistantMessages = bots.size,
            activeSessions = bySession.size,
            topSessions = top,
            avgTokensPerSec = bots.mapNotNull { it.tokensPerSecond }.takeIf { it.isNotEmpty() }?.average(),
            avgGenSeconds = bots.mapNotNull { it.generationTimeMs }.takeIf { it.isNotEmpty() }?.average()?.div(1000.0),
            avgUserChars = if (users.isEmpty()) 0 else users.sumOf { it.textLen } / users.size,
            peakHour = peak,
            longestSessionTitle = top.firstOrNull()?.name
        )
    }
}

object DocumentAggregator {
    fun aggregate(docs: List<DocRow>, period: Period, topN: Int = 3): DocumentStats {
        val kinds = docs.groupingBy { extOf(it.title) }.eachCount().mapValues { it.value.toLong() }
        return DocumentStats(
            totalDocs = docs.size,
            totalChunks = docs.sumOf { it.chunkCount },
            addedInPeriod = Delta(
                docs.count { period.contains(it.addedAt) }.toLong(),
                docs.count { period.previousContains(it.addedAt) }.toLong()
            ),
            topDocs = docs.sortedWith(compareByDescending<DocRow> { it.chunkCount }.thenBy { it.title })
                .filter { it.chunkCount > 0 }.take(topN).map { Ranked(it.title, it.chunkCount.toLong()) },
            byKind = topN(kinds, 4),
            unattachedDocs = docs.count { it.sessionId == null },
            emptyDocs = docs.count { it.chunkCount == 0 }
        )
    }

    private fun extOf(title: String): String =
        title.substringAfterLast('.', "").lowercase().takeIf { it.isNotEmpty() && it.length <= 5 } ?: "other"
}

object UsageAggregator {
    const val LATE_START = 0
    const val LATE_END = 5 // exclusive: hours 0..4

    fun aggregate(
        slices: List<UsageSlice>,
        unlockTimes: List<Long>?,
        period: Period,
        tz: TimeZone = TimeZone.getDefault(),
        topN: Int = 5
    ): UsageStats {
        val cur = slices.filter { period.contains(it.hourStartMs) }
        val prev = slices.filter { period.previousContains(it.hourStartMs) }
        val total = cur.sumOf { it.ms }
        val days = ((period.endMs - period.startMs) / 86_400_000L).coerceAtLeast(1)
        fun late(l: List<UsageSlice>) = l.filter { hourOf(it.hourStartMs, tz) in LATE_START until LATE_END }.sumOf { it.ms }
        val byHour = cur.groupBy { hourOf(it.hourStartMs, tz) }.mapValues { e -> e.value.sumOf { it.ms } }
        return UsageStats(
            totalMs = Delta(total, prev.sumOf { it.ms }),
            avgDailyMs = total / days,
            topApps = topN(cur.groupBy { it.label }.mapValues { e -> e.value.sumOf { it.ms } }, topN),
            categories = topN(cur.groupBy { it.category }.mapValues { e -> e.value.sumOf { it.ms } }, 6),
            lateNightMs = late(cur),
            lateNightPrevMs = late(prev),
            unlocks = unlockTimes?.let { u ->
                Delta(u.count { period.contains(it) }.toLong(), u.count { period.previousContains(it) }.toLong())
            },
            peakHour = byHour.maxWithOrNull(compareBy<Map.Entry<Int, Long>> { it.value }.thenByDescending { it.key })?.key
        )
    }
}
