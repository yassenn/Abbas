package ai.alal.app.personal.index

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class PersonalIndexLogicTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val day = 86_400_000L

    @Test fun buildIncludesLabelDateSenderAndBody() {
        val t = PersonalIndexText.build("SMS", 0L, " Ann ", null, "", "Dinner  at\n8?", utc)
        assertEquals("[SMS] 1970-01-01 00:00 | from: Ann\nDinner at 8?", t)
    }

    @Test fun buildTruncatesLongBodyAndKeepsUnknownSource() {
        val t = PersonalIndexText.build("MYSTERY", 0L, null, "Title", null, "x".repeat(5000), utc)
        val body = t.substringAfter('\n')
        assertTrue(body.length <= PersonalIndexText.MAX_BODY_CHARS + 1)
        assertTrue(t.startsWith("[MYSTERY] 1970-01-01 00:00 | Title"))
    }

    @Test fun buildWithEmptyBodyIsHeaderOnly() {
        assertEquals("[Call] 1970-01-01 00:00", PersonalIndexText.build("CALL", 0L, null, null, null, "  ", utc))
    }

    private fun c(id: Long, ts: Long, text: String) = PersonalRanker.Candidate(id, "SMS", ts, text)

    @Test fun relevanceBeatsRecencyAndNonMatchesAreDropped() {
        val now = 100 * day
        val hits = PersonalRanker.rank(
            "plumber invoice",
            listOf(
                c(1, now, "Lunch with the team tomorrow"),
                c(2, now - 60 * day, "Plumber invoice total 450 euros due Friday"),
                c(3, now, "Your parcel has shipped")
            ),
            8, now
        )
        assertEquals(listOf(2L), hits.map { it.candidate.itemId })
    }

    @Test fun recencyBreaksNearTies() {
        val now = 400 * day
        val text = "Meeting about budget"
        val hits = PersonalRanker.rank("budget meeting", listOf(c(1, now - 300 * day, text), c(2, now, text)), 8, now)
        assertEquals(listOf(2L, 1L), hits.map { it.candidate.itemId })
    }

    @Test fun limitsToKAndHandlesEmptyInput() {
        val now = 10 * day
        val docs = (1L..5L).map { c(it, now - it * day, "flight to Madrid $it") }
        assertEquals(2, PersonalRanker.rank("flight madrid", docs, 2, now).size)
        assertTrue(PersonalRanker.rank("flight", emptyList(), 5, now).isEmpty())
        assertTrue(PersonalRanker.rank("the of and", docs, 5, now).isEmpty())
        assertTrue(PersonalRanker.rank("flight", docs, 0, now).isEmpty())
    }

    // ── IndexRowCache ──

    private var clock = 1_000_000L
    private fun row(id: Long, ts: Long, source: String = "SMS") = PersonalRanker.Candidate(id, source, ts, "t$id")

    @Test fun cacheAnswersTheUnfilteredQueryAndExpires() {
        val cache = IndexRowCache(maxRows = 3, ttlMs = 1000) { clock }
        assertEquals(null, cache.rows(null, 0L, Long.MAX_VALUE))
        val rows = listOf(row(3, 300), row(2, 200), row(1, 100))
        cache.put(rows)
        assertEquals(rows, cache.rows(null, 0L, Long.MAX_VALUE))
        clock += 1001
        assertEquals(null, cache.rows(null, 0L, Long.MAX_VALUE))
        assertEquals(false, cache.isFresh())
    }

    @Test fun partialCacheOnlyAnswersWhatItFullyHolds() {
        val cache = IndexRowCache(maxRows = 3) { clock }
        cache.put(listOf(row(3, 300, "CALL"), row(2, 200), row(1, 100)))   // 3 = limit: older rows may exist
        // Newer than the oldest held row: everything in range is here.
        assertEquals(listOf(3L, 2L), cache.rows(null, 150L, Long.MAX_VALUE)!!.map { it.itemId })
        assertEquals(listOf(2L), cache.rows(null, 150L, 250L)!!.map { it.itemId })
        // Reaching back to the oldest row or past it, or filtering by source: ask the database.
        assertEquals(null, cache.rows(null, 100L, Long.MAX_VALUE))
        assertEquals(null, cache.rows(null, 0L, 250L))
        assertEquals(null, cache.rows("CALL", 150L, Long.MAX_VALUE))
    }

    @Test fun completeCacheAnswersEveryFilterAndClears() {
        val cache = IndexRowCache(maxRows = 10) { clock }
        cache.put(listOf(row(3, 300, "CALL"), row(2, 200), row(1, 100)))
        assertEquals(listOf(3L), cache.rows("CALL", 0L, Long.MAX_VALUE)!!.map { it.itemId })
        assertEquals(listOf(1L), cache.rows("SMS", 0L, 150L)!!.map { it.itemId })
        assertEquals(emptyList<PersonalRanker.Candidate>(), cache.rows("EMAIL", 0L, Long.MAX_VALUE))
        cache.clear()
        assertEquals(null, cache.rows(null, 0L, Long.MAX_VALUE))
    }

    @Test fun olderRowsAreSearchedByTheMostSpecificWords() {
        assertEquals(null, PersonalRanker.olderWords("what is the"))
        assertEquals(listOf("dentist", "dentist", "dentist", "dentist"), PersonalRanker.olderWords("the dentist?"))
        // "parties" is stored as written; its stem "party" would not be found in it.
        assertTrue(PersonalRanker.olderWords("parties").orEmpty().all { "birthday parties".contains(it) })
        val many = PersonalRanker.olderWords("invoice from the plumber about kitchen sink repair")!!
        assertEquals(PersonalRanker.OLDER_WORDS, many.size)
        assertTrue("plumber" in many && "sink" !in many)
    }

    @Test fun indexedBodyIsNotCutInsideAnEmoji() {
        val body = "a".repeat(PersonalIndexText.MAX_BODY_CHARS - 1) + "\uD83D\uDE00 end"
        val text = PersonalIndexText.buildKotlin("SMS", 0L, null, null, null, body)
        assertTrue(text.endsWith("a…"))
    }
}
