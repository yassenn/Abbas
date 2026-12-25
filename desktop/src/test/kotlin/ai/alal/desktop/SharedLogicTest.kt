package ai.alal.desktop

import ai.alal.app.viewmodel.splitThinking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Proves the shared Android logic is compiled into the desktop build and behaves the same. */
class SharedLogicTest {

    // Built by concatenation so the literal tags survive tooling.
    private val open = "<" + "think" + ">"
    private val close = "<" + "/think" + ">"

    @Test
    fun `reasoning that is still streaming goes to the thought and not the answer`() {
        val split = splitThinking("Working it out", open, listOf(close), supportsThinking = true)
        assertEquals("Working it out", split.thought)
        assertEquals("", split.text)
        assertFalse(split.closed)
    }

    @Test
    fun `the desktop version comes from the build`() {
        assertEquals(true, AppInfo.version.matches(Regex("""\d+\.\d+\.\d+.*""")))
    }
}
