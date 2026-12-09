package ai.alal.app.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTextTest {
    @Test fun stripsThinkBlocks() {
        assertEquals("Hello", SpeechText.clean("<think>secret plan</think>Hello"))
        assertEquals("Hi", SpeechText.clean("Hi <think>unfinished reasoning"))
    }

    @Test fun stripsCodeBlocksButKeepsInlineCodeText() {
        val out = SpeechText.clean("Run this:\n```kotlin\nval x = 1\n```\nThen use `foo` now.")
        assertFalse(out.contains("val x"))
        assertTrue(out.contains("Then use foo now."))
    }

    @Test fun stripsUrlsAndKeepsLinkText() {
        val out = SpeechText.clean("See [the docs](https://example.com/a) or https://example.org/x today.")
        assertEquals("See the docs or today.", out)
    }

    @Test fun stripsMarkdownFormatting() {
        val out = SpeechText.clean("# Title\n- **bold** item\n> quote\n1. first")
        assertEquals("Title\nbold item\nquote\n1. first", out)
    }

    @Test fun dropsTableSeparatorsAndPipes() {
        val out = SpeechText.clean("| a | b |\n|---|---|\n| 1 | 2 |")
        assertFalse(out.contains("|"))
        assertFalse(out.contains("---"))
    }

    @Test fun emptyInputGivesNoChunks() {
        assertTrue(SpeechText.prepare("<think>only thoughts</think>", 100).isEmpty())
        assertTrue(SpeechText.chunk("   ", 10).isEmpty())
    }

    @Test fun chunksStayUnderLimitAndKeepAllWords() {
        val text = "One two three. Four five six! Seven eight nine? Ten eleven twelve."
        val chunks = SpeechText.chunk(text, 20)
        assertTrue(chunks.all { it.length <= 20 })
        assertEquals(text.split(" "), chunks.joinToString(" ").split(" "))
    }

    @Test fun packsSentencesIntoOneChunkWhenTheyFit() {
        assertEquals(listOf("A b. C d."), SpeechText.chunk("A b. C d.", 50))
    }

    @Test fun hardSplitsOverlongSentences() {
        val chunks = SpeechText.chunk("aaaa bbbb cccc dddd eeee", 9)
        assertTrue(chunks.all { it.length <= 9 })
        assertEquals("aaaa bbbb cccc dddd eeee", chunks.joinToString(" "))
    }

    @Test fun splitsUnbrokenStrings() {
        val chunks = SpeechText.chunk("x".repeat(25), 10)
        assertEquals(listOf(10, 10, 5), chunks.map { it.length })
    }

    @Test fun joinsDictationOntoExistingText() {
        assertEquals("hello world", SpeechText.joinDictation("hello ", "world"))
        assertEquals("world", SpeechText.joinDictation("", " world "))
    }
}
