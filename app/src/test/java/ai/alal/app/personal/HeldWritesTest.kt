package ai.alal.app.personal

import org.junit.Assert.assertEquals
import org.junit.Test

class HeldWritesTest {
    private val log = mutableListOf<String>()
    private val writes = HeldWrites()

    @Test fun aStepWaitsUntilTheItemsAreStored() {
        writes.hold()
        writes.whenSaved { log += "cursor" }
        log += "items"
        writes.commit()
        assertEquals(listOf("items", "cursor"), log)
    }

    @Test fun nothingMovesWhenTheItemsWereNotStored() {
        writes.hold()
        writes.whenSaved { log += "cursor" }
        writes.discard()
        writes.commit()
        assertEquals(emptyList<String>(), log)
    }

    @Test fun withoutAHoldAStepRunsAtOnce() {
        writes.whenSaved { log += "now" }
        assertEquals(listOf("now"), log)
    }
}
