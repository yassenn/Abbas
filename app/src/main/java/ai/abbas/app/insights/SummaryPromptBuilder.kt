package ai.abbas.app.insights

/**
 * Turns aggregated stats into (a) deterministic one-line facts, shown even with no model loaded,
 * and (b) a compact prompt for the on-device model. Raw rows never reach this layer, and the
 * prompt is hard-capped at [MAX_PROMPT_CHARS] (~500 tokens) so summaries stay fast on small models.
 */
object SummaryPromptBuilder {
    const val MAX_PROMPT_CHARS = 2000
    private const val MAX_LINE = 160

    const val SYSTEM = "You summarize a user's own phone data on-device. Use only the facts given. " +
        "Reply in at most 4 short bullet points; flag anything unusual. No preamble."

    fun chatInsight(s: ChatStats): TypeInsight {
        if (s.messages.current == 0L && s.messages.previous == 0L) return TypeInsight("Chats", emptyList())
        val l = mutableListOf<String>()
        l += "messages ${s.messages.current} (${s.userMessages} you / ${s.assistantMessages} model), vs prev ${s.messages.render()}"
        l += "active chats ${s.activeSessions}" + if (s.topSessions.isNotEmpty())
            "; top: " + s.topSessions.joinToString { "${clip(it.name, 28)} (${it.value})" } else ""
        s.peakHour?.let { l += "busiest hour ${hourLabel(it)}" }
        if (s.avgTokensPerSec != null) l += "avg speed %.1f tok/s, avg reply %.1fs".format(s.avgTokensPerSec, s.avgGenSeconds ?: 0.0)
        if (s.avgUserChars > 0) l += "avg prompt ${s.avgUserChars} chars"
        return TypeInsight("Chats", l)
    }

    fun documentInsight(s: DocumentStats): TypeInsight {
        if (s.totalDocs == 0) return TypeInsight("Documents", emptyList())
        val l = mutableListOf<String>()
        l += "${s.totalDocs} docs, ${s.totalChunks} chunks; added in period ${s.addedInPeriod.render()}"
        if (s.topDocs.isNotEmpty()) l += "largest: " + s.topDocs.joinToString { "${clip(it.name, 28)} (${it.value} chunks)" }
        if (s.byKind.isNotEmpty()) l += "types: " + s.byKind.joinToString { "${it.name} ${it.value}" }
        if (s.unattachedDocs > 0) l += "${s.unattachedDocs} not attached to any chat"
        if (s.emptyDocs > 0) l += "${s.emptyDocs} produced no text"
        return TypeInsight("Documents", l)
    }

    fun usageInsight(s: UsageStats): TypeInsight {
        if (s.totalMs.current == 0L && s.totalMs.previous == 0L) return TypeInsight("App usage", emptyList())
        val l = mutableListOf<String>()
        l += "screen time ${fmtDuration(s.totalMs.current)} (avg ${fmtDuration(s.avgDailyMs)}/day), " +
            "vs prev ${fmtDuration(s.totalMs.previous)} ${s.totalMs.pct?.let { "(${if (it >= 0) "+" else ""}$it%)" } ?: ""}".trim()
        if (s.topApps.isNotEmpty()) l += "top apps: " + s.topApps.joinToString { "${clip(it.name, 20)} ${fmtDuration(it.value)}" }
        if (s.categories.isNotEmpty() && s.totalMs.current > 0)
            l += "categories: " + s.categories.joinToString { "${it.name} ${it.value * 100 / s.totalMs.current}%" }
        if (s.lateNightMs > 0) l += "late-night (00-05h) ${fmtDuration(s.lateNightMs)} vs prev ${fmtDuration(s.lateNightPrevMs)}"
        s.unlocks?.let { l += "unlocks ${it.current} (${it.render()})" }
        s.peakHour?.let { l += "peak hour ${hourLabel(it)}" }
        return TypeInsight("App usage", l)
    }

    /** Deterministic plain-text rendering (no model needed). */
    fun render(i: TypeInsight): String =
        if (i.isEmpty) "${i.type}: no data" else "${i.type}\n" + i.lines.joinToString("\n") { "• $it" }

    /** Prompt for a single data type. Always <= [MAX_PROMPT_CHARS]. */
    fun typePrompt(i: TypeInsight, g: Granularity): String =
        cap("Period: ${g.label}.\nData (${i.type}):\n" + i.lines.joinToString("\n") { "- ${clip(it, MAX_LINE)}" } +
            "\nSummarize.")

    /** Overall digest across every non-empty type; the per-type budget shrinks as types are added. */
    fun digestPrompt(insights: List<TypeInsight>, g: Granularity): String {
        val live = insights.filter { !it.isEmpty }
        if (live.isEmpty()) return "Period: ${g.label}.\nNo data collected. Say so in one line."
        val perType = ((MAX_PROMPT_CHARS - 120) / live.size).coerceAtLeast(200)
        val body = live.joinToString("\n") { t ->
            val sb = StringBuilder("[${t.type}] ")
            for (line in t.lines) {
                val piece = clip(line, MAX_LINE) + "; "
                if (sb.length + piece.length > perType) break
                sb.append(piece)
            }
            sb.toString().trimEnd()
        }
        return cap("Period: ${g.label}.\n$body\nWrite an overall digest.")
    }

    private fun clip(s: String, n: Int) = if (s.length <= n) s else s.take(n - 1) + "…"
    private fun cap(s: String) = if (s.length <= MAX_PROMPT_CHARS) s else s.take(MAX_PROMPT_CHARS - 1) + "…"
}
