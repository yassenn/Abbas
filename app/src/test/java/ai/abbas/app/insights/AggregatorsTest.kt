package ai.abbas.app.insights

import ai.abbas.app.ui.buildUsageChartData
import org.junit.Assert.*
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class AggregatorsTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val H = 3_600_000L
    private val D = 24 * H
    // 2026-12-07 12:00 UTC
    private val now = Calendar.getInstance(utc).apply { clear(); set(2026, Calendar.DECEMBER, 7, 12, 0) }.timeInMillis
    private val today0 = now - 12 * H

    @Test fun periodDailyAndWeekly() {
        val d = Period.of(Granularity.DAILY, now, utc)
        assertEquals(today0, d.startMs); assertEquals(today0 + D, d.endMs); assertEquals(today0 - D, d.prevStartMs)
        val w = Period.of(Granularity.WEEKLY, now, utc)
        assertEquals(today0 - 6 * D, w.startMs); assertEquals(today0 - 13 * D, w.prevStartMs)
    }

    @Test fun chatAggregates() {
        val p = Period.of(Granularity.DAILY, now, utc)
        fun m(s: String, user: Boolean, t: Long, tps: Double? = null, gen: Long? = null) = MessageRow(s, user, t, 40, tps, gen)
        val rows = listOf(
            m("a", true, today0 + 9 * H), m("a", false, today0 + 9 * H + 1, 10.0, 4000),
            m("a", true, today0 + 9 * H + 5), m("b", true, today0 + 20 * H),
            m("a", true, today0 - H) // previous day
        )
        val s = ChatAggregator.aggregate(rows, mapOf("a" to "Alpha", "b" to "Beta"), p, utc)
        assertEquals(4, s.messages.current); assertEquals(1, s.messages.previous)
        assertEquals(3, s.userMessages); assertEquals(1, s.assistantMessages); assertEquals(2, s.activeSessions)
        assertEquals("Alpha", s.topSessions.first().name); assertEquals(3L, s.topSessions.first().value)
        assertEquals(9, s.peakHour); assertEquals(10.0, s.avgTokensPerSec!!, 0.001); assertEquals(4.0, s.avgGenSeconds!!, 0.001)
        assertEquals(300, s.messages.pct)
    }

    @Test fun chatEmpty() {
        val s = ChatAggregator.aggregate(emptyList(), emptyMap(), Period.of(Granularity.WEEKLY, now, utc), utc)
        assertEquals(0, s.messages.current); assertNull(s.peakHour); assertNull(s.avgTokensPerSec)
        assertTrue(SummaryPromptBuilder.chatInsight(s).isEmpty)
    }

    @Test fun documentAggregates() {
        val p = Period.of(Granularity.WEEKLY, now, utc)
        val docs = listOf(
            DocRow("a.pdf", "s1", now - D, 12), DocRow("b.pdf", null, now - 2 * D, 3),
            DocRow("c.txt", "s1", now - 9 * D, 0), DocRow("noext", "s2", now - 8 * D, 5)
        )
        val s = DocumentAggregator.aggregate(docs, p)
        assertEquals(4, s.totalDocs); assertEquals(20, s.totalChunks)
        assertEquals(2L, s.addedInPeriod.current); assertEquals(2L, s.addedInPeriod.previous)
        assertEquals("a.pdf", s.topDocs.first().name); assertEquals("pdf", s.byKind.first().name)
        assertEquals(1, s.unattachedDocs); assertEquals(1, s.emptyDocs)
    }

    @Test fun usageAggregates() {
        val p = Period.of(Granularity.DAILY, now, utc)
        val sl = listOf(
            UsageSlice("x", "Chrome", "Other", today0 + 2 * H, 30 * 60_000L),   // late night
            UsageSlice("x", "Chrome", "Other", today0 + 10 * H, 60 * 60_000L),
            UsageSlice("y", "Game", "Games", today0 + 10 * H, 30 * 60_000L),
            UsageSlice("x", "Chrome", "Other", today0 - 5 * H, 60 * 60_000L)    // previous day
        )
        val unlocks = listOf(today0 + H, today0 + 2 * H, today0 - H)
        val s = UsageAggregator.aggregate(sl, unlocks, p, utc)
        assertEquals(120 * 60_000L, s.totalMs.current); assertEquals(60 * 60_000L, s.totalMs.previous)
        assertEquals("Chrome", s.topApps.first().name); assertEquals(90 * 60_000L, s.topApps.first().value)
        assertEquals("Games", s.categories.last().name)
        assertEquals(30 * 60_000L, s.lateNightMs); assertEquals(10, s.peakHour)
        assertEquals(2L, s.unlocks!!.current); assertEquals(1L, s.unlocks!!.previous)
        assertNull(UsageAggregator.aggregate(sl, null, p, utc).unlocks)
    }

    @Test fun usageSlicesSplitChartData() {
        val sl = listOf(UsageSlice("x", "A", "Other", today0 - D + 3 * H, 60_000L * 10), UsageSlice("x", "A", "Other", today0 + H, 60_000L * 20))
        val c = buildUsageChartData(sl, listOf(today0 + H), 7, now, utc)
        assertEquals(7, c.dayMinutes.size); assertEquals(10f, c.dayMinutes[5]); assertEquals(20f, c.dayMinutes[6])
        assertEquals(24, c.hourMinutes.size); assertEquals(20f, c.hourMinutes[1]); assertEquals(1f, c.unlocksPerDay!![6])
        assertTrue(buildUsageChartData(emptyList(), null, 30, now, utc).dayMinutes.all { it == 0f })
    }

    @Test fun promptStaysUnderBudget() {
        val longName = "x".repeat(500)
        val chat = ChatStats(Delta(500, 100), 300, 200, 40, List(3) { Ranked(longName, 9) }, 12.0, 5.0, 80, 14, null)
        val docs = DocumentStats(300, 9000, Delta(9, 1), List(3) { Ranked(longName, 99) }, List(4) { Ranked("pdf", 5) }, 3, 2)
        val use = UsageStats(Delta(900_000_000, 800_000_000), 90_000_000, List(5) { Ranked(longName, 600_000) },
            List(6) { Ranked("Cat$it", 100_000) }, 3_600_000, 1_000_000, Delta(90, 80), 21)
        val all = listOf(SummaryPromptBuilder.chatInsight(chat), SummaryPromptBuilder.documentInsight(docs), SummaryPromptBuilder.usageInsight(use))
        val digest = SummaryPromptBuilder.digestPrompt(all, Granularity.WEEKLY)
        assertTrue(digest.length <= SummaryPromptBuilder.MAX_PROMPT_CHARS)
        all.forEach { assertTrue(SummaryPromptBuilder.typePrompt(it, Granularity.DAILY).length <= SummaryPromptBuilder.MAX_PROMPT_CHARS) }
        assertTrue(digest.contains("[Chats]") && digest.contains("[App usage]") && digest.contains("[Documents]"))
        // Compact stats, not a raw dump: even a 40k-message week yields a bounded prompt.
        assertTrue(SummaryPromptBuilder.digestPrompt(emptyList(), Granularity.DAILY).length < 200)
    }
}
