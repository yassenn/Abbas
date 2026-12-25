package ai.alal.app.voice

/**
 * Test path for Darija voice chat ("Alal Pivot" build only): instead of asking the loaded model to
 * think in Darija, the turn goes through English.
 *
 *   heard Darija → English (loaded model) → answer in English (loaded model) → Darija (loaded model) → voice
 *
 * The Darija speech model only writes down what was said; it cannot translate. So both
 * translations are done by the same on-device chat model that answers. Pure text handling.
 */
object DarijaPivot {
    const val TO_ENGLISH =
        "You are a translator. Translate the user's message from Moroccan Arabic (Darija) into plain English. " +
            "The text comes from speech recognition, so fix obvious mishearings by meaning. " +
            "Output only the English translation: no notes, no quotes, no answer to the message."

    const val TO_DARIJA =
        "You are a translator. Translate the user's message from English into Moroccan Arabic (Darija) " +
            "written in Arabic letters, the way Moroccans speak every day: not Modern Standard Arabic and not Latin letters. " +
            "Keep it short and natural, because it is read aloud. " +
            "Output only the Darija translation: no notes, no quotes, no English."

    const val ANSWER =
        "This is a spoken conversation. Answer in plain English in one to three short sentences. " +
            "Do not use emoji, lists, tables or markdown."

    const val MAX_HISTORY_TURNS = 6

    private val THINK = Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL)
    private val LABEL = Regex("^(english|translation|darija|moroccan arabic|الترجمة|الدارجة)\\s*[:：-]\\s*", RegexOption.IGNORE_CASE)

    /** A model's translation with its thinking, a leading label and wrapping quotes removed. */
    fun clean(raw: String): String {
        var s = THINK.replace(raw, "")
        s.indexOf("<think>").let { if (it >= 0) s = s.substring(0, it) }
        s = s.trim()
        s = LABEL.replace(s, "").trim()
        val quotes = "\"'“”«»‘’"
        while (s.length >= 2 && s.first() in quotes && s.last() in quotes) s = s.substring(1, s.length - 1).trim()
        return s
    }

    /** True when [text] is mostly Arabic letters, i.e. the model did translate into Darija script. */
    fun looksArabic(text: String): Boolean {
        val letters = text.filter { it.isLetter() }
        if (letters.isEmpty()) return false
        return letters.count { it in '\u0600'..'\u06FF' || it in '\u0750'..'\u077F' } * 2 >= letters.length
    }

    /** What is shown under the reply so each step of the pivot can be checked. */
    fun trace(heard: String, english: String, answer: String): String =
        "Heard (Darija): $heard\n\nTranslated to English: $english\n\nAnswer in English: $answer"

    /** The last turns only, so three model calls per turn stay fast. */
    fun <T> window(history: List<T>): List<T> = history.takeLast(MAX_HISTORY_TURNS * 2)
}
