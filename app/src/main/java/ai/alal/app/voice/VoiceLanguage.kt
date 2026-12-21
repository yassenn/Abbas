package ai.alal.app.voice

/** A language the hands-free voice conversation can be held in. */
enum class VoiceLanguage(
    val code: String,
    /** Shown in settings. */
    val label: String,
    /** Added to the system turn so the model answers in this language; empty for the default. */
    val replyInstruction: String,
) {
    ENGLISH("en", "English", ""),
    DARIJA(
        "ary", "الدارجة (Moroccan Darija)",
        "This is a spoken conversation in Moroccan Arabic (Darija). Always answer in Moroccan Darija " +
            "written in Arabic letters, the way Moroccans speak every day, not in Modern Standard Arabic " +
            "and not in Latin letters. Keep answers short and natural, because they are read aloud. " +
            "Do not use emoji, lists, tables or markdown.",
    );

    val isArabic: Boolean get() = this == DARIJA

    companion object {
        fun byCode(code: String?): VoiceLanguage = values().firstOrNull { it.code == code } ?: ENGLISH
    }
}

/** Helpers for telling Arabic-script text from the rest. Pure Kotlin. */
object ArabicScript {
    fun isArabicLetter(c: Char): Boolean = c in 'ء'..'ي' || c in 'ٮ'..'ۓ' || c in 'ݐ'..'ݿ'

    /** True when most of the letters in [text] are Arabic. */
    fun isMostlyArabic(text: String): Boolean {
        var arabic = 0
        var other = 0
        for (c in text) {
            if (isArabicLetter(c)) arabic++ else if (c.isLetter()) other++
        }
        return arabic > 0 && arabic >= other
    }
}

/**
 * Prepares Arabic-script text for the Darija voice: the voice was trained on plain Arabic
 * letters, so letters it never saw are mapped to the ones its model card names, and marks
 * that are not pronounced are dropped. Arabic punctuation becomes its Latin twin, which is
 * the only kind the voice pauses at. Pure Kotlin, unit tested.
 */
object ArabicSpeech {
    private val TATWEEL_AND_MARKS = Regex("[ـ‎‏؜]")
    private val SPACES = Regex("[ \\t]+")

    fun normalize(input: String): String {
        val sb = StringBuilder(input.length)
        for (c in TATWEEL_AND_MARKS.replace(input, "")) {
            sb.append(
                when (c) {
                    'ڭ', 'گ' -> 'ق'
                    'ڤ', 'ڥ' -> 'ف'
                    'پ' -> 'ب'
                    'ی' -> 'ي'
                    'ک' -> 'ك'
                    in '٠'..'٩' -> '0' + (c - '٠')
                    // The phonemizer drops Arabic punctuation, and with it the pause.
                    '،' -> ','
                    '؛' -> ';'
                    '؟' -> '?'
                    '۔' -> '.'
                    else -> c
                }
            )
        }
        return SPACES.replace(sb.toString(), " ").trim()
    }
}
