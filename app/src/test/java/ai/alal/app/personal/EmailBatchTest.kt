package ai.alal.app.personal

import org.junit.Assert.assertEquals
import org.junit.Test

class EmailBatchTest {
    @Test fun aBusyInboxIsReadWithoutGaps() {
        val inbox = (1..100).toList()
        val read = mutableListOf<Int>()
        repeat(3) {
            val last = read.maxOrNull() ?: 0
            read += EmailCollector.batch(inbox.filter { it > last }, resume = true, max = 40)
        }
        assertEquals(inbox, read)
    }

    @Test fun theFirstSyncTakesTheNewest() {
        assertEquals(listOf(4, 5), EmailCollector.batch(listOf(1, 2, 3, 4, 5), resume = false, max = 2))
    }
}
