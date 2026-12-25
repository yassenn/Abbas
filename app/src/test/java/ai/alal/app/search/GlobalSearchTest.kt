package ai.alal.app.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlobalSearchTest {
    private val docs = listOf(
        SearchDoc(SearchType.CHAT, "c1", "Trip planning", "We should book the ferry to Tangier on Friday", 10),
        SearchDoc(SearchType.CHAT, "c1", "Trip planning", "The ferry leaves at nine and the ferry is cheap", 11),
        SearchDoc(SearchType.CHAT, "c2", "Dinner", "A tagine recipe with preserved lemon", 12),
        SearchDoc(SearchType.TASK, "5", "Summarise the ferry timetable", "Report written to Docs/ferry.md", 20),
        SearchDoc(SearchType.MEMORY, "3", "Preference", "Prefers the morning ferry", 30),
        SearchDoc(SearchType.LIBRARY, "ARTIFACT::Docs/ferry.md", "ferry.md", "Docs/ferry.md", 40),
        SearchDoc(SearchType.PROJECT, "7", "Morocco trip", "Keep answers short. Budget is small.", 50),
    )

    @Test
    fun resultsAreGroupedByTypeInAFixedOrder() {
        val r = GlobalSearch.search("ferry", docs)
        assertEquals(listOf(SearchType.CHAT, SearchType.TASK, SearchType.MEMORY, SearchType.LIBRARY), r.keys.toList())
        assertEquals(listOf("5"), r.getValue(SearchType.TASK).map { it.ref })
    }

    @Test
    fun aChatThatMatchesInSeveralMessagesIsListedOnce() {
        val chats = GlobalSearch.search("ferry", docs).getValue(SearchType.CHAT)
        assertEquals(listOf("c1"), chats.map { it.ref })
        assertTrue(chats.single().snippet.contains("ferry"))
    }

    @Test
    fun partOfAWordOrNameIsStillFound() {
        val r = GlobalSearch.search("Moroc", docs)
        assertEquals(listOf("7"), r.getValue(SearchType.PROJECT).map { it.ref })
        assertEquals(listOf("c2"), GlobalSearch.search("tagin", docs).getValue(SearchType.CHAT).map { it.ref })
    }

    @Test
    fun shortOrUnmatchedQueriesFindNothing() {
        assertTrue(GlobalSearch.search(" f ", docs).isEmpty())
        assertTrue(GlobalSearch.search("", docs).isEmpty())
        assertTrue(GlobalSearch.search("submarine", docs).isEmpty())
        assertTrue(GlobalSearch.search("ferry", emptyList()).isEmpty())
    }

    @Test
    fun eachTypeIsCapped() {
        val many = (1..50).map { SearchDoc(SearchType.MEMORY, "$it", "Note", "ferry note number $it", it.toLong()) }
        assertEquals(5, GlobalSearch.search("ferry", many, perType = 5).getValue(SearchType.MEMORY).size)
    }

    @Test
    fun snippetIsOneShortLineAroundTheMatch() {
        val long = "start ".repeat(80) + "the hidden\nneedle is here " + "end ".repeat(80)
        val s = GlobalSearch.snippet(long, "needle")
        assertTrue(s.contains("needle"))
        assertTrue(s.startsWith("…") && s.endsWith("…"))
        assertTrue(s.length <= 142)
        assertFalse(s.contains('\n'))
        assertEquals("short  text".replace("  ", " "), GlobalSearch.snippet("short \n text", "zzz"))
    }
}
