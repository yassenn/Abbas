package ai.alal.app.core

import org.junit.Assert.assertEquals
import org.junit.Test

class TextCutTest {
    private val smile = "\uD83D\uDE00"

    @Test fun cutsBetweenCharactersOnly() {
        assertEquals("ab", "ab$smile".takeWhole(3))
        assertEquals("ab$smile", "ab${smile}c".takeWhole(4))
        assertEquals("ab$smile", "ab$smile".takeWhole(4))
        assertEquals("", smile.takeWhole(1))
        assertEquals("", "abc".takeWhole(0))
        assertEquals("ab", "abc".takeWhole(2))
    }
}
