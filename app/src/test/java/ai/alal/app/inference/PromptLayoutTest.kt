package ai.alal.app.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptLayoutTest {
    @Test fun plainQuestionIsSentUnchanged() {
        assertEquals("Hi", PromptLayout.userTurn("", "Hi"))
        assertEquals("Hi", PromptLayout.userTurn("  \n", "Hi"))
    }

    @Test fun contextComesBeforeTheQuestion() {
        val turn = PromptLayout.userTurn("Notes: a", "What is a?")
        assertTrue(turn.startsWith("Notes: a"))
        assertTrue(turn.endsWith("What is a?"))
    }

    @Test fun onlySmallBlocksStayInHistory() {
        assertFalse(PromptLayout.keepInHistory(""))
        assertTrue(PromptLayout.keepInHistory("x".repeat(PromptLayout.KEEP_IN_HISTORY_MAX_CHARS)))
        assertFalse(PromptLayout.keepInHistory("x".repeat(PromptLayout.KEEP_IN_HISTORY_MAX_CHARS + 1)))
    }

    @Test fun shortHistoryIsKeptWhole() {
        val h = (1..20).toList()
        assertEquals(h, PromptLayout.historyWindow(h))
    }

    @Test fun longHistoryStartsAtTheSameMessageForSeveralTurns() {
        // Two messages are added per turn. The first message sent must not change every turn.
        val starts = (22..36 step 2).map { n -> PromptLayout.historyWindow((1..n).toList()).first() }
        assertEquals(listOf(9, 9, 9, 9, 17, 17, 17, 17), starts)
    }

    @Test fun windowNeverExceedsTheMaximumAndKeepsTheNewest() {
        for (n in 1..200) {
            val w = PromptLayout.historyWindow((1..n).toList())
            assertTrue(w.size <= PromptLayout.HISTORY_MAX)
            assertEquals(n, w.last())
            // An even number is dropped, so the window still starts on a user message.
            assertEquals(0, (n - w.size) % 2)
        }
    }
}
