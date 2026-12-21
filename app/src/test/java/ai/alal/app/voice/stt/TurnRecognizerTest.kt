package ai.alal.app.voice.stt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnRecognizerTest {
    private fun SpeechSegmenter.feed(speech: Boolean, ms: Int): SpeechSegmenter.State {
        var s = state
        repeat(ms / 32) { s = onFrame(speech, 32) }
        return s
    }

    @Test fun aShortNoiseDoesNotStartATurn() {
        val s = SpeechSegmenter()
        assertEquals(SpeechSegmenter.State.Waiting, s.feed(true, 96))
        assertEquals(SpeechSegmenter.State.Waiting, s.feed(false, 2_000))
        // The earlier noise is forgotten: another short one still does not add up to a turn.
        assertEquals(SpeechSegmenter.State.Waiting, s.feed(true, 96))
    }

    @Test fun aTurnEndsAfterAPause() {
        val s = SpeechSegmenter()
        assertEquals(SpeechSegmenter.State.Speaking, s.feed(true, 1_000))
        // A breath between words is not the end.
        assertEquals(SpeechSegmenter.State.Speaking, s.feed(false, 500))
        assertEquals(SpeechSegmenter.State.Speaking, s.feed(true, 600))
        assertEquals(SpeechSegmenter.State.Ended, s.feed(false, 960))
    }

    @Test fun aTurnNeverRunsPastTheLimit() {
        val s = SpeechSegmenter(maxMs = 3_000)
        assertEquals(SpeechSegmenter.State.Ended, s.feed(true, 3_200))
        s.reset()
        assertEquals(SpeechSegmenter.State.Waiting, s.state)
    }

    @Test fun readsTheTranscriptOutOfTheModelAnswer() {
        assertEquals("التلفون ديالي طاح", AsrOutput.parse("language Darija<asr_text>التلفون ديالي طاح"))
        // The server form has no marker and the language runs straight into the Arabic text.
        assertEquals("التلفون ديالي طاح", AsrOutput.parse("language Darijaالتلفون ديالي طاح"))
        assertEquals("صباح الخير", AsrOutput.parse(" language Darija<asr_text> صباح   الخير <|im_end|>"))
        assertEquals("", AsrOutput.parse("language None<asr_text>"))
        assertEquals("hello there", AsrOutput.parse("hello there"))
    }

    @Test fun theDarijaPackIsPinnedFileByFile() {
        val p = SttPacks.darija
        assertEquals(SttKind.AUDIO_LLM, p.kind)
        assertEquals(setOf(SttPacks.MODEL_FILE, SttPacks.MMPROJ_FILE), p.files.map { it.name }.toSet())
        for (f in p.files) {
            assertTrue(f.url.startsWith("https://huggingface.co/"))
            // A fixed revision, never a moving branch.
            assertTrue(Regex("/resolve/[0-9a-f]{40}/").containsMatchIn(f.url))
            assertTrue(Regex("[0-9a-f]{64}").matches(f.sha256))
        }
        assertEquals(p.sizeBytes, p.files.sumOf { it.sizeBytes })
        assertEquals(SttPacks.darija, SttPacks.forLanguage(ai.alal.app.voice.VoiceLanguage.DARIJA))
        assertEquals(SttPacks.english, SttPacks.forLanguage(ai.alal.app.voice.VoiceLanguage.ENGLISH))
    }
}
