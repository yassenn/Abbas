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
    fun longSentenceIsCapped() {
        val long = "word ".repeat(200).trim() + "."
        assertTrue(NeuralSentences.split(long).all { it.length <= 300 })
    }
}
