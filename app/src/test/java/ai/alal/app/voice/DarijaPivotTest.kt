package ai.alal.app.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DarijaPivotTest {
    @Test fun cleanRemovesThinkingLabelsAndQuotes() {
        assertEquals("How are you?", DarijaPivot.clean("<think>hmm</think>\nEnglish: \"How are you?\""))
        assertEquals("كيف داير؟", DarijaPivot.clean("الدارجة: «كيف داير؟»"))
        assertEquals("Hello", DarijaPivot.clean("  Hello  "))
        assertEquals("Hello", DarijaPivot.clean("Hello<think>never closed"))
        assertEquals("", DarijaPivot.clean("<think>only thinking</think>"))
        assertEquals("It's fine", DarijaPivot.clean("It's fine"))
    }

    @Test fun looksArabicTellsDarijaScriptFromEnglish() {
        assertTrue(DarijaPivot.looksArabic("لاباس عليك، كلشي مزيان"))
        assertTrue(DarijaPivot.looksArabic("واش عندك WiFi فالدار؟"))
        assertFalse(DarijaPivot.looksArabic("I am fine, thanks"))
        assertFalse(DarijaPivot.looksArabic("123 !!"))
    }

    @Test fun traceShowsEveryStepAndHistoryIsWindowed() {
        val t = DarijaPivot.trace("شنو سميتك", "What is your name?", "I am Alal.")
        assertTrue(t.contains("شنو سميتك") && t.contains("What is your name?") && t.contains("I am Alal."))
        assertEquals(DarijaPivot.MAX_HISTORY_TURNS * 2, DarijaPivot.window((1..40).toList()).size)
        assertEquals(40, DarijaPivot.window((1..40).toList()).last())
    }
}
