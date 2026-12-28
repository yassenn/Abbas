package ai.alal.app.personal

import ai.alal.app.personal.PersonalSummarizer.DigestReply
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DigestInterruptedTest {
    private val good = "SUMMARY:\n- Ana asked about Friday\nTODOS:\n- Reply to Ana | due: none"

    private fun digest(mergePass: Boolean = false, vararg replies: DigestReply): ParsedDigest = runBlocking {
        var i = 0
        PersonalSummarizer.digestOf(List(replies.size.coerceAtMost(2)) { "items $it" }, mergePass) { replies[i++] }
    }

    private fun assertFails(mergePass: Boolean = false, vararg replies: DigestReply) {
        try {
            digest(mergePass, *replies)
            fail("a cut or empty pass must fail the digest so its items stay pending")
        } catch (e: SummaryException) {
            assertTrue(e.message.orEmpty().isNotBlank())
        }
    }

    @Test fun aCompleteReplyBecomesADigest() {
        val d = digest(false, DigestReply(good, interrupted = false))
        assertEquals(listOf("Ana asked about Friday"), d.summary)
        assertEquals(1, d.todos.size)
    }

    @Test fun anInterruptedPassFailsTheDigest() = assertFails(false, DigestReply("SUMMARY:\n- Ana asked ab", interrupted = true))

    @Test fun anEmptyPassFailsTheDigest() = assertFails(false, DigestReply("", interrupted = false))

    @Test fun aBlankPassFailsTheDigest() = assertFails(false, DigestReply(" \n ", interrupted = false))

    @Test fun oneCutBatchFailsTheWholeDigest() =
        assertFails(false, DigestReply(good, interrupted = false), DigestReply("", interrupted = true))

    @Test fun anInterruptedMergeFailsTheDigest() = assertFails(
        true, DigestReply(good, interrupted = false), DigestReply(good, interrupted = false),
        DigestReply("SUMMARY:\n- Ana", interrupted = true)
    )

    @Test fun anEmptyMergeKeepsTheBatchResults() {
        val d = digest(true, DigestReply(good, interrupted = false), DigestReply(good, interrupted = false), DigestReply("", interrupted = false))
        assertEquals(2, d.summary.size)
    }

    @Test fun aReplyThatSaysNothingImportantIsStillADigest() {
        val d = digest(false, DigestReply("SUMMARY:\n- none\nTODOS:\n- none", interrupted = false))
        assertTrue(d.todos.isEmpty())
    }
}
