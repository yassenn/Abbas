package ai.abbas.app.insights

import java.util.Calendar
import java.util.TimeZone

/** Period an insight covers. Each granularity also defines the "previous" period used for deltas. */
enum class Granularity(val days: Int, val label: String) {
    DAILY(1, "today"),
    WEEKLY(7, "last 7 days")
}

/** Half-open time window [startMs, endMs) plus the equally long window just before it. */
data class Period(val startMs: Long, val endMs: Long, val prevStartMs: Long) {
    companion object {
        /**
         * DAILY = the local calendar day containing [nowMs]; WEEKLY = the 7 local days ending
         * with (and including) that day. Day boundaries follow [tz] so "late night" and
         * "today" mean what the user expects.
         */
        fun of(g: Granularity, nowMs: Long, tz: TimeZone = TimeZone.getDefault()): Period {
            val cal = Calendar.getInstance(tz).apply {
                timeInMillis = nowMs
                set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }
            val dayStart = cal.timeInMillis
            cal.add(Calendar.DAY_OF_YEAR, 1)
            val end = cal.timeInMillis
            cal.timeInMillis = dayStart
            cal.add(Calendar.DAY_OF_YEAR, -(g.days - 1))
            val start = cal.timeInMillis
            cal.add(Calendar.DAY_OF_YEAR, -g.days)
            return Period(start, end, cal.timeInMillis)
        }
    }

    fun contains(ts: Long) = ts in startMs until endMs
    fun previousContains(ts: Long) = ts in prevStartMs until startMs
}

/** The data types the app actually collects/reads. Used by the data view and the summarizers. */
enum class DataType(val title: String) {
    CHAT_MESSAGES("Chat messages"),
    CHAT_SESSIONS("Chat sessions"),
    DOCUMENTS("Documents"),
    DOCUMENT_CHUNKS("Document text chunks"),
    EMBEDDINGS("Embedding vectors"),
    APP_USAGE("App usage (screen time)")
}

/** Signed change vs the previous period; null previous means "no baseline". */
data class Delta(val current: Long, val previous: Long) {
    val diff: Long get() = current - previous
    val pct: Int? get() = if (previous <= 0L) null else ((current - previous) * 100 / previous).toInt()
    fun render(unit: String = ""): String {
        val sign = if (diff >= 0) "+" else ""
        val p = pct?.let { " ($sign$it%)" } ?: ""
        return "$sign$diff$unit$p"
    }
}

data class Ranked(val name: String, val value: Long)

// ---- Aggregated stats (compact, structured; this — not raw rows — is what reaches the model) ----

data class ChatStats(
    val messages: Delta,
    val userMessages: Int,
    val assistantMessages: Int,
    val activeSessions: Int,
    val topSessions: List<Ranked>,      // by message count in period
    val avgTokensPerSec: Double?,
    val avgGenSeconds: Double?,
    val avgUserChars: Int,
    val peakHour: Int?,                 // 0..23 local, busiest hour in period
    val longestSessionTitle: String?
)

data class DocumentStats(
    val totalDocs: Int,
    val totalChunks: Int,
    val addedInPeriod: Delta,
    val topDocs: List<Ranked>,          // by chunk count
    val byKind: List<Ranked>,           // file extension -> count
    val unattachedDocs: Int,            // legacy rows with no owning chat
    val emptyDocs: Int                  // zero chunks (extraction produced nothing)
)

data class UsageStats(
    val totalMs: Delta,
    val avgDailyMs: Long,
    val topApps: List<Ranked>,          // by foreground ms
    val categories: List<Ranked>,       // category -> ms
    val lateNightMs: Long,              // 00:00-05:00 local
    val lateNightPrevMs: Long,
    val unlocks: Delta?,                // null when the OS gave no unlock events
    val peakHour: Int?
)

/** One type's summary ready for prompting or display. */
data class TypeInsight(val type: String, val lines: List<String>) {
    val isEmpty get() = lines.isEmpty()
}

internal fun fmtDuration(ms: Long): String {
    val m = ms / 60_000
    return if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m"
}

internal fun hourLabel(h: Int) = "%02d:00".format(h)
