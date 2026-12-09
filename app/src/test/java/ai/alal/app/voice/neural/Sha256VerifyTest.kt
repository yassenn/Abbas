package ai.alal.app.voice.neural

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Sha256VerifyTest {
    private val abcSha = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

    private fun temp(content: String): File =
        File.createTempFile("sha", ".bin").apply { deleteOnExit(); writeText(content) }

    @Test
    fun computesKnownDigest() {
        assertEquals(abcSha, Sha256Verify.hex(temp("abc")))
    }

    @Test
    fun acceptsMatchCaseInsensitive() {
        assertTrue(Sha256Verify.matches(temp("abc"), abcSha.uppercase()))
    }

    @Test
    fun rejectsMismatch() {
        assertFalse(Sha256Verify.matches(temp("abd"), abcSha))
    }

    @Test
    fun refusesEmptyExpected() {
        assertFalse(Sha256Verify.matches(temp("abc"), ""))
    }

    @Test
    fun rejectsMissingFile() {
        assertFalse(Sha256Verify.matches(File("/nonexistent/none.bin"), abcSha))
    }
}
