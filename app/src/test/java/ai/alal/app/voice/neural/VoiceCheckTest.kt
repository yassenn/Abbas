package ai.alal.app.voice.neural

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCheckTest {
    // What the recognizer wrote for a clear voice.
    private val clear = listOf(
        "السلام عليكم، كيف داير اليوم؟", "شنو بغيتي نعاونك فيه؟",
        "ممم، غادي نمشي للسوق باش نشري الخضرة والحوت", "ماشي مشكل، حنا هنا باش نعاونو",
    )

    @Test fun aClearVoicePassesWithSmallSlips() = assertEquals(VoiceVerdict.GOOD, VoiceCheck.verdict(clear))

    @Test fun oneLostSentenceIsAWarningAndTwoAreBad() {
        assertEquals(VoiceVerdict.SHAKY, VoiceCheck.verdict(listOf("") + clear.drop(1)))
        assertEquals(VoiceVerdict.BAD, VoiceCheck.verdict(listOf("", "واخا") + clear.drop(2)))
        assertEquals(VoiceVerdict.BAD, VoiceCheck.verdict(List(4) { "" }))
    }

    @Test fun lettersAreComparedWithoutMarksAndSpellingVariants() {
        assertEquals(0f, VoiceCheck.lettersWrong("إلى المدينة!", "الي المدينه"), 0f)
        assertEquals(0.25f, VoiceCheck.lettersWrong("كتاب", "كتاا"), 0.001f)
        assertEquals(1f, VoiceCheck.lettersWrong("كتاب", "hello"), 0f)
        assertTrue("extra words count too", VoiceCheck.lettersWrong("كتاب", "كتاب كتاب كتاب") > 1f)
    }
}
