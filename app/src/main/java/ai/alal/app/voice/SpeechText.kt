package ai.alal.app.voice

/**
 * Pure-Kotlin text preparation for read-aloud. No Android imports so it can be unit tested.
 * Strips everything that sounds wrong when spoken (markdown, code, <think> blocks, URLs, emoji)
 * and splits the result into chunks under the TTS engine's input limit.
 */
object SpeechText {
    private val DOT_ALL_I = setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)

    private val THINK_CLOSED = Regex("<think>.*?</think>", DOT_ALL_I)
    private val THINK_OPEN = Regex("<think>.*", DOT_ALL_I)
    private val FENCE_CLOSED = Regex("```.*?```", RegexOption.DOT_MATCHES_ALL)
    private val FENCE_OPEN = Regex("```.*", RegexOption.DOT_MATCHES_ALL)
    private val IMAGE = Regex("!\\[[^\\]]*]\\([^)]*\\)")
    private val LINK = Regex("\\[([^\\]]*)]\\([^)]*\\)")
    private val URL = Regex("(https?://|www\\.)\\S+", RegexOption.IGNORE_CASE)
    private val INLINE_CODE = Regex("`([^`]*)`")
    private val TABLE_SEPARATOR = Regex("(?m)^\\s*\\|?\\s*:?-{3,}:?\\s*(\\|\\s*:?-{3,}:?\\s*)*\\|?\\s*$")
    private val RULE = Regex("(?m)^\\s*([-*_]\\s*){3,}$")
    private val HEADING = Regex("(?m)^\\s{0,3}#{1,6}\\s*")
    private val BULLET = Regex("(?m)^\\s*[-*+]\\s+")
    private val QUOTE = Regex("(?m)^\\s*>+\\s?")
    private val EMPHASIS = Regex("\\*+|~~|__")
    private val HORIZONTAL_SPACE = Regex("[ \\t]+")
    private val SPACE_BEFORE_MARK = Regex("[ \\t]+([.,!?;:،؛؟])")
    private val BLANK_LINES = Regex("\\n\\s*\\n+")
    private val HTML_TAG = Regex("</?[a-zA-Z][^<>\\n]{0,80}>")
    private val CITATION = Regex("\\[\\d{1,3}(?:\\s*[,–-]\\s*\\d{1,3})*]")
    private val LATEX = Regex("\\$\\$.*?\\$\\$", RegexOption.DOT_MATCHES_ALL)
    // Pictographs, dingbats, flags, arrows-as-emoji, skin tones, joiners and variation selectors.
    private val EMOJI = Regex(
        "[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{2B00}-\\x{2BFF}\\x{2190}-\\x{21FF}\\x{2300}-\\x{23FF}" +
            "\\x{25A0}-\\x{25FF}\\x{FE00}-\\x{FE0F}\\x{200D}\\x{20E3}\\x{E0020}-\\x{E007F}\\x{2022}\\x{25CF}]"
    )
    private val SENTENCE_BOUNDARY = Regex("(?<=[.!?…。！？؟۔])\\s+|\\n+")

    /**
     * Removes markdown, code, <think> blocks, URLs, HTML tags, citation marks and emoji; returns
     * plain speakable text. [keepParagraphs] keeps one blank line between paragraphs.
     */
    fun clean(input: String, keepParagraphs: Boolean = false): String {
        var t = input
        t = THINK_CLOSED.replace(t, " ")
        t = THINK_OPEN.replace(t, " ")
        t = FENCE_CLOSED.replace(t, " ")
        t = FENCE_OPEN.replace(t, " ")
        t = LATEX.replace(t, " ")
        t = IMAGE.replace(t, " ")
        t = LINK.replace(t, "$1")
        t = URL.replace(t, " ")
        t = INLINE_CODE.replace(t, "$1")
        t = HTML_TAG.replace(t, " ")
        t = CITATION.replace(t, "")
        t = EMOJI.replace(t, " ")
        t = TABLE_SEPARATOR.replace(t, " ")
        t = RULE.replace(t, " ")
        t = HEADING.replace(t, "")
        t = BULLET.replace(t, "")
        t = QUOTE.replace(t, "")
        t = EMPHASIS.replace(t, "")
        t = t.replace('|', ' ')
        t = HORIZONTAL_SPACE.replace(t, " ")
        t = SPACE_BEFORE_MARK.replace(t, "$1")
        t = t.lines().joinToString("\n") { it.trim() }
        t = BLANK_LINES.replace(t, if (keepParagraphs) "\n\n" else "\n")
        return t.trim()
    }

    /** Splits text on sentence boundaries into chunks of at most [maxLen] characters. */
    fun chunk(text: String, maxLen: Int): List<String> {
        val limit = maxLen.coerceAtLeast(1)
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        val cur = StringBuilder()
        fun flush() {
            if (cur.isNotEmpty()) {
                out.add(cur.toString())
                cur.setLength(0)
            }
        }
        for (piece in trimmed.split(SENTENCE_BOUNDARY)) {
            val p = piece.trim()
            if (p.isEmpty()) continue
            if (p.length > limit) {
                flush()
                hardSplit(p, limit, out)
                continue
            }
            val needed = if (cur.isEmpty()) p.length else cur.length + 1 + p.length
            if (needed > limit) flush()
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(p)
        }
        flush()
        return out
    }

    private fun hardSplit(p: String, limit: Int, out: MutableList<String>) {
        var rest = p
        while (rest.length > limit) {
            var cut = rest.lastIndexOf(' ', limit)
            if (cut <= 0) cut = limit
            out.add(rest.substring(0, cut).trim())
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out.add(rest)
    }

    /** Clean then chunk, ready to hand to TextToSpeech. */
    fun prepare(text: String, maxLen: Int): List<String> = chunk(clean(text), maxLen)

    /** Appends dictated text to whatever the user had already typed. */
    fun joinDictation(base: String, spoken: String): String {
        val s = spoken.trim()
        return if (base.isBlank()) s else base.trimEnd() + " " + s
    }
}
