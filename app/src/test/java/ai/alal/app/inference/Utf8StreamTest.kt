package ai.alal.app.inference

import ai.alal.llama.Utf8Stream
import org.junit.Assert.assertEquals
import org.junit.Test

class Utf8StreamTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test fun textArrivesWholeHoweverItIsCut() {
        val text = "a\u00e9 \u0645\u0631\u062d\u0628\u0627 \u20ac \uD83D\uDE00!"
        val all = text.toByteArray()
        for (size in 1..5) {
            val stream = Utf8Stream()
            val pieces = all.toList().chunked(size).map { stream.push(it.toByteArray()) }
            assertEquals(text, pieces.joinToString("") + stream.flush())
            assertEquals("no half characters", false, pieces.any { it.contains('\uFFFD') })
        }
    }

    @Test fun aBadByteDoesNotHoldBackTheRest() {
        val stream = Utf8Stream()
        assertEquals("\uFFFDok", stream.push(bytes(0xFF, 'o'.code, 'k'.code)))
        assertEquals("more", stream.push("more".toByteArray()))
        assertEquals("", stream.flush())
    }

    @Test fun aCharacterThatIsNeverFinishedShowsAsUnknown() {
        val stream = Utf8Stream()
        assertEquals("", stream.push(bytes(0xE2, 0x82)))
        assertEquals("\uFFFDx", stream.push("x".toByteArray()))
        assertEquals("", stream.push(bytes(0xF0)))
        assertEquals("\uFFFD", stream.flush())
    }
}
