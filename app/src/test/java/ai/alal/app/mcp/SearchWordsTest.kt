package ai.alal.app.mcp

import ai.alal.app.data.IngestedItemEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchWordsTest {
    private val items = listOf(
        "Sara: the dentist moved it" to 1L, "Dentist appointment for Sara on Friday" to 2L,
        "Friday pizza" to 3L, "to be" to 4L
    ).map { (body, at) -> IngestedItemEntity(id = at, source = "SMS", sourceKey = "$at", body = body, timestamp = at) }

    private fun search(term: String?, limit: Int = 10) = runBlocking {
        searchWords(term, limit) { t, n ->
            items.filter { t == null || it.body.contains(t, ignoreCase = true) }.sortedByDescending { it.timestamp }.take(n)
        }.map { it.id }
    }

    @Test fun anExactPhraseWins() = assertEquals(listOf(3L), search("friday pizza"))

    @Test fun wordsInAnotherOrderAreFoundBestFirst() = assertEquals(listOf(2L, 3L, 1L), search("when to: friday, dentist appointment, pizza"))

    @Test fun shortWordsAreLeftOut() = assertEquals(listOf(1L, 2L), search("to the dentist sara"))

    @Test fun oneUnknownWordFindsNothing() = assertEquals(emptyList<Long>(), search("zebra"))

    @Test fun noTextMeansEverything() = assertEquals(listOf(4L, 3L), search(null, 2))
}
