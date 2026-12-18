package ai.alal.app.voice

import ai.alal.app.voice.neural.PcmShaping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechPlanTest {
    private fun texts(s: String) = SpeechPlan.plan(s).map { it.text }

    @Test fun oneChunkPerSentence() {
        assertEquals(
            listOf("Hello there, friend.", "How are you today?", "I am fine!"),
            texts("Hello there, friend. How are you today? I am fine!")
        )
    }

    @Test fun doesNotSplitAfterInitialsOrBeforeLowerCase() {
        assertEquals(listOf("J. R. Smith wrote it.", "It sold well."), texts("J. R. Smith wrote it. It sold well."))
        assertEquals(1, texts("The U.S. economy grew.").size)
        assertEquals(1, texts("It costs approx. the same.").size)
    }

    @Test fun numbersAreSpokenAndDecimalsDoNotSplit() {
        assertEquals(listOf("It is three point five meters.", "Done."), texts("It is 3.5 meters. Done."))
    }

    @Test fun pausesFollowTheBoundary() {
        val p = SpeechPlan.plan("First point. Is it?\n\nNew paragraph here.\n- one item\n- two items")
        assertEquals(SpeechPlan.PAUSE_SENTENCE, p[0].pauseAfterMs)
        assertEquals(SpeechPlan.PAUSE_PARAGRAPH, p[1].pauseAfterMs)
        assertEquals(SpeechPlan.PAUSE_LINE, p[2].pauseAfterMs)
        assertEquals(SpeechPlan.PAUSE_LINE, p[3].pauseAfterMs)
        assertEquals(SpeechPlan.PAUSE_PARAGRAPH, p[4].pauseAfterMs)
        assertEquals("two items", p[4].text)
    }

    @Test fun markdownEmojiAndCitationsAreNotSpoken() {
        val out = texts("## Result 🎉\n**Great** news [1]: it works ✅. See `code` and <b>bold</b>.").joinToString(" ")
        assertFalse(out.contains("#"))
        assertFalse(out.contains("*"))
        assertFalse(out.contains("["))
        assertFalse(out.contains("<"))
        assertFalse(out.contains("🎉"))
        assertFalse(out.contains("✅"))
        assertTrue(out.contains("Great news: it works."))
    }

    @Test fun numberedListsReadAsNumbers() {
        assertEquals(listOf("one, Wash the rice.", "two, Boil it."), texts("1. Wash the rice.\n2. Boil it."))
    }

    @Test fun longSentencesAreCutAtClauses() {
        val long = (1..40).joinToString(", ") { "part number $it of the sentence" } + "."
        val p = SpeechPlan.plan(long)
        assertTrue(p.size > 1)
        assertTrue(p.all { it.text.length <= SpeechPlan.MAX_LEN })
        assertEquals(SpeechPlan.PAUSE_CLAUSE, p[0].pauseAfterMs)
    }

    @Test fun emptyAndThinkingOnlyGiveNothing() {
        assertTrue(SpeechPlan.plan("   ").isEmpty())
        assertTrue(SpeechPlan.plan("<think>hidden</think>").isEmpty())
        assertTrue(SpeechPlan.plan("```\ncode only\n```").isEmpty())
    }

    @Test fun otherLanguagesAreNotRewritten() {
        assertEquals(listOf("Il y a 3 chats."), SpeechPlan.plan("Il y a 3 chats.", english = false).map { it.text })
    }

    // ── Streaming ────────────────────────────────────────────────────────

    @Test fun streamReleasesOnlyFinishedSentences() {
        val s = SpeechStream()
        assertTrue(s.push("Hello").isEmpty())
        assertTrue(s.push("Hello there.").isEmpty()) // no following space yet: could be "there.5"
        assertEquals(listOf("Hello there."), s.push("Hello there. How are").map { it.text })
        assertTrue(s.push("Hello there. How are you").isEmpty())
        assertEquals(listOf("How are you?"), s.finish("Hello there. How are you?").map { it.text })
    }

    @Test fun streamSpeaksEverythingExactlyOnce() {
        val full = "Sure. Here are 3 steps:\n1. Open the app.\n2. Tap Settings.\n\nThat is all! Anything else?"
        val s = SpeechStream()
        val got = ArrayList<String>()
        for (i in 1..full.length) got += s.push(full.substring(0, i)).map { it.text }
        got += s.finish(full).map { it.text }
        assertEquals(SpeechPlan.plan(full).map { it.text }, got)
    }

    @Test fun streamStartsEarlyOnALongFirstClause() {
        val s = SpeechStream()
        val out = s.push("Well, that is a really interesting question to think about, and the short answer is that it")
        assertEquals(1, out.size)
        assertTrue(out[0].text.endsWith("about,"))
        assertEquals(SpeechPlan.PAUSE_CLAUSE, out[0].pauseAfterMs)
    }

    @Test fun streamWaitsInsideCodeBlocks() {
        val s = SpeechStream()
        assertEquals(listOf("Run this:"), s.push("Run this:\n```kotlin\nval x = 1. Then\n").map { it.text })
        assertTrue(s.push("Run this:\n```kotlin\nval x = 1. Then\nmore. code\n").isEmpty())
        val rest = s.finish("Run this:\n```kotlin\nval x = 1. Then\nmore. code\n```\nDone now.").map { it.text }
        assertEquals(listOf("Done now."), rest)
    }

    @Test fun streamHandlesReplacedText() {
        val s = SpeechStream()
        s.push("Searching your phone data… ")
        val out = s.finish("You have two meetings today.")
        assertEquals(listOf("You have two meetings today."), out.map { it.text })
    }

    @Test fun streamDoesNotSplitNumberedItemsOrDecimals() {
        val s = SpeechStream()
        assertTrue(s.push("1. ").isEmpty())
        assertTrue(s.push("It weighs 2. ").isEmpty())
    }

    // ── PCM shaping ──────────────────────────────────────────────────────

    @Test fun shapingTrimsSilenceAndAddsThePause() {
        val rate = 1000
        val pcm = FloatArray(1000)
        for (i in 400 until 600) pcm[i] = 0.5f
        val out = PcmShaping.shape(pcm, rate, pauseMs = 300)
        // 200 voiced + 25 ms kept each side + 300 ms pause.
        assertEquals(200 + 25 + 25 + 300, out.size)
        assertEquals(0f, out[0], 0f)
        assertEquals(0f, out[out.size - 1], 0f)
        assertEquals(0.5f, out[125], 1e-6f)
    }

    @Test fun shapingOfSilenceIsJustThePause() {
        assertEquals(100, PcmShaping.shape(FloatArray(500), 1000, 100).size)
    }

    @Test fun levelIsZeroForSilenceAndBoundedForLoudAudio() {
        assertEquals(0f, PcmShaping.level(FloatArray(100), 0, 100), 0f)
        assertEquals(1f, PcmShaping.level(FloatArray(100) { 1f }, 0, 100), 0f)
        assertTrue(PcmShaping.level(FloatArray(100) { 0.1f }, 0, 100) in 0.3f..0.5f)
    }
}
