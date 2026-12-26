package ai.alal.app.voice.neural

/** How well a new voice speaks, in words the person can act on. */
enum class VoiceVerdict(val message: String) {
    GOOD("Tested: the voice speaks clearly."),
    SHAKY("Tested: one of the test sentences came out garbled. Listen to it first. Another recording may work better."),
    BAD("Tested: this voice garbles its words. Record another clip, or choose a different part of the file."),
}

/**
 * Tests a new voice: it says [SENTENCES], the Darija recognizer writes down what it hears, and
 * the two are compared. A bad voice loses whole sentences while a good one hardly misses a
 * letter, so sentences are counted, not averaged. Pure Kotlin, unit tested.
 */
object VoiceCheck {
    val SENTENCES = listOf(
        "السلام عليكم, كيف داير اليوم?",
        "شنو بغيتي نعاونك فيه?",
        "غدا غادي نمشي للسوق باش نشري الخضرة والحوت.",
        "ماشي مشكل, حنا هنا باش نعاونوك.",
    )

    /** A sentence with more of its letters wrong than this is counted as garbled. */
    private const val MAX_WRONG = 0.3f

    /** [heard] is what was understood, one per sentence of [SENTENCES]. */
    fun verdict(heard: List<String>): VoiceVerdict {
        require(heard.size == SENTENCES.size)
        return when (SENTENCES.indices.count { lettersWrong(SENTENCES[it], heard[it]) > MAX_WRONG }) {
            0 -> VoiceVerdict.GOOD
            1 -> VoiceVerdict.SHAKY
            else -> VoiceVerdict.BAD
        }
    }

    /** The share of the letters of [said] that is wrong in [heard]; spelling variants are equal. */
    fun lettersWrong(said: String, heard: String): Float {
        val a = letters(said)
        val b = letters(heard)
        if (a.isEmpty()) return if (b.isEmpty()) 0f else 1f
        var row = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val next = IntArray(b.length + 1)
            next[0] = i
            for (j in 1..b.length) {
                next[j] = minOf(row[j] + 1, next[j - 1] + 1, row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            row = next
        }
        return row[b.length] / a.length.toFloat()
    }

    private fun letters(text: String) = buildString {
        for (c in text) when (c) {
            'أ', 'إ', 'آ' -> append('ا')
            'ى' -> append('ي')
            'ة' -> append('ه')
            in '\u0621'..'\u063A', in '\u0641'..'\u064A' -> append(c)
        }
    }
}
