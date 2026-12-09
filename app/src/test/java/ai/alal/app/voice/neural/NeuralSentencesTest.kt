package ai.alal.app.voice.neural

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NeuralSentencesTest {
    @Test
    fun splitsOnSentenceBoundaries() {
        val out = NeuralSentences.split("Hello there, friend. How are you today? I am fine!")
        assertEquals(3, out.size)
        assertEquals("Hello there, friend.", out[0])
    }

    @Test
    fun mergesVeryShortFragments() {
        val out = NeuralSentences.split("Ok. Sure. That works for me now.")
        assertEquals(1, out.size)
    }

    @Test
    fun emptyInputGivesNothing() {
        assertTrue(NeuralSentences.split("   ").isEmpty())
    }

    @Test
    fun longSentenceSplitsAtClauseBoundaries() {
        val clause = "this is a fairly long clause that keeps going for a while"
        val long = (1..8).joinToString(", ") { clause } + "."
        val out = NeuralSentences.split(long)
        assertTrue(out.size > 1)
        assertTrue(out.all { it.length <= NeuralSentences.MAX_LEN })
        // every chunk except the last ends on a clause comma, never mid-word
        assertTrue(out.dropLast(1).all { it.endsWith(",") })
        assertTrue(out.last().endsWith("."))
    }

    @Test
    fun longSentenceIsCapped() {
        val long = "word ".repeat(200).trim() + "."
        assertTrue(NeuralSentences.split(long).all { it.length <= 300 })
    }
}
