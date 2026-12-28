package ai.alal.app.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ShownMessagesTest {
    private fun items(postTime: Long, vararg messages: ShownMessage) =
        messageItems("0|chat|1", postTime, "WhatsApp", "Family", messages.toList())

    @Test fun aMessageShownAgainIsTheSameItem() {
        val first = ShownMessage("Sara", "Dinner at 8?", 1_000)
        val second = ShownMessage("Omar", "Yes", 2_000)
        val before = items(1_001, first)
        val after = items(2_001, first, second)
        assertEquals(before[0].sourceKey, after[0].sourceKey)
        assertEquals(2, after.map { it.sourceKey }.toSet().size)
        assertEquals(listOf(1_000L, 2_000L), after.map { it.timestamp })
        assertEquals("Omar: Yes", after[1].body)
    }

    @Test fun theSameWordsFromTwoPeopleAreTwoItems() {
        val both = items(9, ShownMessage("Sara", "ok", 5), ShownMessage("Omar", "ok", 5))
        assertNotEquals(both[0].sourceKey, both[1].sourceKey)
    }

    @Test fun emptyOnesAreSkippedAndTheTimeFallsBack() {
        val out = items(77, ShownMessage(null, "  ", 1), ShownMessage("Family", " hi ", 0))
        assertEquals(1, out.size)
        assertEquals("hi", out[0].body)
        assertEquals(77L, out[0].timestamp)
    }
}
