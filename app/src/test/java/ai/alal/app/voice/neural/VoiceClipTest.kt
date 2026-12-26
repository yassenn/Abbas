package ai.alal.app.voice.neural

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

class VoiceClipTest {
    private val rate = VoiceClip.RATE

    private fun voice(seconds: Double, level: Float = 0.3f) =
        FloatArray((seconds * rate).toInt()) { (level * sin(2 * PI * 180 * it / rate)).toFloat() }

    private fun quiet(seconds: Double, level: Float = 0.0005f): FloatArray {
        val r = Random(1)
        return FloatArray((seconds * rate).toInt()) { (r.nextFloat() * 2 - 1) * level }
    }

    @Test fun aClearSentenceIsCutOutAndLevelled() {
        val a = VoiceClip.analyze(quiet(1.0) + voice(4.0) + quiet(1.0))
        assertTrue(a.problems.isEmpty())
        assertEquals(4f, a.seconds, 0.1f)
        assertEquals(4.2f, a.clip.size / rate.toFloat(), 0.1f)
        assertEquals(0.7f, a.clip.maxOf { abs(it) }, 0.001f)
    }

    @Test fun shortPausesAreKeptInside() {
        val a = VoiceClip.analyze(quiet(0.5) + voice(2.0) + quiet(0.4) + voice(2.0) + quiet(0.5))
        assertTrue(a.usable)
        assertEquals(4.4f, a.seconds, 0.1f)
    }

    @Test fun theBestStretchOfALongRecordingIsUsedWhole() {
        // 2 s, a long gap, then 3 + 3 s that fit together, then 5 s that do not fit any more.
        val a = VoiceClip.analyze(
            voice(2.0) + quiet(2.0) + voice(3.0) + quiet(0.3) + voice(3.0) + quiet(0.3) + voice(5.0) + quiet(0.5)
        )
        assertEquals(6.3f, a.seconds, 0.1f)
    }

    @Test fun speechWithoutPausesIsCutAtTheLimit() {
        val a = VoiceClip.analyze(quiet(0.5) + voice(12.0) + quiet(1.0))
        assertEquals(VoiceClip.MAX_SECONDS, a.seconds, 0.05f)
    }

    @Test fun badRecordingsAreExplained() {
        assertEquals(listOf(ClipProblem.SILENT), VoiceClip.analyze(quiet(5.0)).problems)
        assertEquals(listOf(ClipProblem.SILENT), VoiceClip.analyze(FloatArray(0)).problems)
        assertTrue(ClipProblem.TOO_SHORT in VoiceClip.analyze(quiet(2.0) + voice(1.0) + quiet(1.0)).problems)
        val loud = VoiceClip.analyze(quiet(1.0) + voice(4.0, 3f).map { it.coerceIn(-1f, 1f) }.toFloatArray() + quiet(1.0))
        assertTrue(ClipProblem.CLIPPED in loud.problems)
        assertFalse(loud.usable)
        val noisy = VoiceClip.analyze(quiet(1.5, 0.08f) + voice(4.0, 0.2f) + quiet(1.5, 0.08f))
        assertTrue(ClipProblem.NOISY in noisy.problems)
        assertTrue("noise is a warning, not a refusal", noisy.usable)
    }

    @Test fun resamplingKeepsTheToneAndDropsWhatDoesNotFit() {
        fun tone(hz: Int, from: Int) = FloatArray(from) { (0.5 * sin(2 * PI * hz * it / from)).toFloat() }
        val kept = VoiceClip.resample(tone(440, 48_000), 48_000)
        assertEquals(rate, kept.size)
        for (i in 2_000 until 14_000 step 37) assertEquals(0.5 * sin(2 * PI * 440 * i / rate), kept[i].toDouble(), 0.01)
        val dropped = VoiceClip.resample(tone(12_000, 44_100), 44_100)
        assertTrue(dropped.drop(2_000).dropLast(2_000).maxOf { abs(it) } < 0.02f)
    }

    @Test fun theLongestClipFitsTheEncoder() {
        val longest = VoiceClip.analyze(quiet(1.0) + voice(12.0) + quiet(1.0)).clip
        assertTrue(longest.size <= VoiceMaker.INPUT)
        assertEquals(VoiceMaker.INPUT, VoiceMaker.padded(longest).size)
    }

    @Test fun theTextHasToFitTheRecording() {
        val text = "السلام عليكم كيف داير اليوم واش كلشي بخير"
        assertNull(VoiceMaker.textProblem(text, 4f))
        assertNotNull(VoiceMaker.textProblem("", 4f))
        assertNotNull(VoiceMaker.textProblem("hello how are you today my friend", 4f))
        assertNotNull(VoiceMaker.textProblem("السلام", 6f))
        assertNotNull(VoiceMaker.textProblem(text.repeat(5), 4f))
    }

    @Test fun addedVoicesSurviveStorage() {
        val v = CustomVoices.decode(CustomVoices.encode(NeuTtsVoice("خالد \"K\"", "", "ʃnˈuː", intArrayOf(1, 65_535))))
        assertEquals("خالد \"K\"", v.name)
        assertEquals("ʃnˈuː", v.phonemes)
        assertArrayEquals(intArrayOf(1, 65_535), v.codes)
        assertEquals("a b", CustomVoices.cleanName("  a \n b "))
        assertEquals(CustomVoices.MAX_NAME, CustomVoices.cleanName("x".repeat(99)).length)
    }

    @Test fun builtInVoicesKeepTheirNumbersAndNeverMeetAddedOnes() {
        val speakers = NeuTtsPack.pack.speakers
        assertEquals(listOf("F1", "F3", "M1", "M2"), speakers.take(4).map { it.name })
        assertEquals(speakers.indices.toList(), speakers.map { it.id })
        assertTrue(speakers.size < CustomVoices.DRAFT_ID)
        assertEquals(listOf("Woman 1", "Woman 2", "Man 1", "Man 2"), speakers.take(4).map { NeuTtsPack.label(it) })
        assertEquals(speakers.size, speakers.map { NeuTtsPack.label(it) }.toSet().size)
    }
}
