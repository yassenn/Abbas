package ai.alal.app.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicSpeechTest {
    @Test fun lettersTheVoiceNeverSawAreMapped() {
        assertEquals("قالس فالفيلا", ArabicSpeech.normalize("ڭالس فالڤيلا"))
        assertEquals("عندي 3 كتب", ArabicSpeech.normalize("عنـــدي  ٣ كتب"))
    }

    @Test fun tellsArabicFromLatinText() {
        assertTrue(ArabicScript.isMostlyArabic("واش بغيتي نعاونك؟"))
        assertTrue(ArabicScript.isMostlyArabic("عندي meeting دابا"))
        assertFalse(ArabicScript.isMostlyArabic("Hello, how are you?"))
        assertFalse(ArabicScript.isMostlyArabic("123 ..."))
    }

    @Test fun arabicSentencesAreSplitAtArabicMarks() {
        val chunks = SpeechPlan.plan("السلام عليكم، كيف داير؟ لاباس عليك. أنا مزيان", english = false, arabic = true)
        assertEquals(listOf("السلام عليكم, كيف داير?", "لاباس عليك.", "أنا مزيان"), chunks.map { it.text })
        assertEquals(SpeechPlan.PAUSE_QUESTION, chunks[0].pauseAfterMs)
    }

    @Test fun arabicTextIsNotSpelledOutInEnglish() {
        val chunks = SpeechPlan.plan("عندي 3 ديال الأفكار", english = true, arabic = true)
        assertEquals("عندي 3 ديال الأفكار", chunks.single().text)
    }

    @Test fun aReplyBeingWrittenIsReleasedAtTheArabicQuestionMark() {
        val stream = SpeechStream(english = false, arabic = true)
        assertTrue(stream.push("واش بغيتي").isEmpty())
        assertEquals(listOf("واش بغيتي نعاونك?"), stream.push("واش بغيتي نعاونك؟ عندي").map { it.text })
        assertEquals(listOf("عندي شي أفكار"), stream.finish("واش بغيتي نعاونك؟ عندي شي أفكار").map { it.text })
    }

    @Test fun arabicPunctuationBecomesTheKindTheVoicePausesAt() {
        assertEquals("واخا, شنو بغيتي? مزيان; صافي.", ArabicSpeech.normalize("واخا، شنو بغيتي؟ مزيان؛ صافي۔"))
    }

    @Test fun languageCodesRoundTrip() {
        assertEquals(VoiceLanguage.DARIJA, VoiceLanguage.byCode("ary"))
        assertEquals(VoiceLanguage.ENGLISH, VoiceLanguage.byCode(null))
        assertEquals(VoiceLanguage.ENGLISH, VoiceLanguage.byCode("xx"))
        assertTrue(VoiceLanguage.ENGLISH.replyInstruction.isEmpty())
        assertTrue(VoiceLanguage.DARIJA.replyInstruction.contains("Darija"))
    }
}
