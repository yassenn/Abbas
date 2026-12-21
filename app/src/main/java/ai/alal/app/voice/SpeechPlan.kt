package ai.alal.app.voice

/** One piece of text to synthesize, and the silence that follows it. */
data class SpeechChunk(val text: String, val pauseAfterMs: Int)

/**
 * Turns a reply into speakable chunks: markdown stripped, numbers and abbreviations spelled
 * out, one sentence per chunk, with a pause that matches the boundary (clause, sentence,
 * list item, paragraph). Pure Kotlin, unit tested. Text is never logged.
 */
object SpeechPlan {
    const val PAUSE_CLAUSE = 90
    const val PAUSE_SENTENCE = 260
    const val PAUSE_QUESTION = 320
    const val PAUSE_LINE = 380
    const val PAUSE_PARAGRAPH = 560

    /** Longest chunk handed to an engine. Longer sentences are cut at a clause mark. */
    const val MAX_LEN = 280

    private val LIST_NUMBER = Regex("^(\\d{1,2})[.)]\\s+")
    private val TERMINATORS = ".!?…。！？؟۔"
    private val CLOSERS = "\"')]”’»"
    private val CLAUSE_MARKS = charArrayOf(',', ';', ':', '—', '–', '،', '؛')

    /**
     * [english] spells out numbers and abbreviations in English; [arabic] prepares Arabic
     * letters for the Darija voice instead. Other languages are only cleaned.
     */
    fun plan(raw: String, english: Boolean = true, arabic: Boolean = false): List<SpeechChunk> {
        val cleaned = SpeechText.clean(raw, keepParagraphs = true)
        if (cleaned.isBlank()) return emptyList()
        val out = ArrayList<SpeechChunk>()
        for (paragraph in cleaned.split("\n\n")) {
            val before = out.size
            for (line in paragraph.split('\n')) {
                val text = prepareLine(line, english && !arabic, arabic)
                if (text.isEmpty()) continue
                val lineStart = out.size
                for (sentence in sentences(text)) addSentence(out, sentence)
                if (out.size > lineStart) out[out.size - 1] = out.last().copy(pauseAfterMs = PAUSE_LINE)
            }
            if (out.size > before) out[out.size - 1] = out.last().copy(pauseAfterMs = PAUSE_PARAGRAPH)
        }
        return out
    }

    private fun prepareLine(line: String, english: Boolean, arabic: Boolean): String {
        var t = LIST_NUMBER.replace(line.trim(), "$1, ")
        if (english) t = SpeechNormalizer.normalize(t)
        if (arabic) t = ArabicSpeech.normalize(t)
        return t.trim()
    }

    /**
     * Splits at sentence ends. A full stop is not a sentence end after a single letter
     * ("J. Smith", "U.S.") or when the next word starts in lower case.
     */
    fun sentences(text: String): List<String> {
        val out = ArrayList<String>()
        var start = 0
        var i = 0
        while (i < text.length) {
            if (text[i] in TERMINATORS) {
                var end = i + 1
                while (end < text.length && (text[end] in TERMINATORS || text[end] in CLOSERS)) end++
                if (end >= text.length) break
                if (text[end].isWhitespace() && isSentenceEnd(text, i, end)) {
                    out.add(text.substring(start, end).trim())
                    start = end
                }
                i = end
            } else i++
        }
        val tail = text.substring(start).trim()
        if (tail.isNotEmpty()) out.add(tail)
        return out.filter { s -> s.any { it.isLetterOrDigit() } }
    }

    private fun isSentenceEnd(text: String, mark: Int, end: Int): Boolean {
        if (text[mark] != '.') return true
        // Initial or dotted abbreviation: a lone letter before the stop.
        if (mark >= 1 && text[mark - 1].isLetter() && (mark == 1 || !text[mark - 2].isLetter())) return false
        val next = text.drop(end).firstOrNull { !it.isWhitespace() } ?: return true
        return !next.isLowerCase()
    }

    private fun pauseFor(sentence: String): Int {
        val last = sentence.trimEnd { it in CLOSERS }.lastOrNull()
        return when (last) {
            '?', '!', '？', '！', '؟' -> PAUSE_QUESTION
            ',', ';', ':', '—', '–', '،', '؛' -> PAUSE_CLAUSE
            else -> PAUSE_SENTENCE
        }
    }

    /** Adds one sentence, cutting an over-long one at clause marks (then at spaces). */
    private fun addSentence(out: MutableList<SpeechChunk>, sentence: String) {
        var rest = sentence.trim()
        while (rest.length > MAX_LEN) {
            val window = rest.substring(0, MAX_LEN + 1)
            var cut = window.lastIndexOfAny(CLAUSE_MARKS)
            var pause = PAUSE_CLAUSE
            if (cut >= MAX_LEN / 3) {
                cut += 1
            } else {
                cut = window.lastIndexOf(' ')
                pause = 0
                if (cut <= 0) cut = MAX_LEN
            }
            val head = rest.substring(0, cut).trim()
            if (head.isNotEmpty()) out.add(SpeechChunk(head, pause))
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out.add(SpeechChunk(rest, pauseFor(rest)))
    }
}

/**
 * Feeds a reply to the speaker while it is still being written, so speech starts after the
 * first sentence instead of after the last one.
 *
 * Call [push] with the whole text so far each time it grows, then [finish] once. Only text
 * that can no longer change is released: complete sentences, outside an open code block.
 * To start sooner, the very first chunk may be a long opening clause. Pure Kotlin.
 */
class SpeechStream(private val english: Boolean = true, private val arabic: Boolean = false) {
    private var consumed = 0
    private var consumedText = ""
    private var emittedAny = false

    fun push(fullText: String): List<SpeechChunk> = take(fullText, final = false)

    fun finish(fullText: String): List<SpeechChunk> = take(fullText, final = true)

    private fun take(fullText: String, final: Boolean): List<SpeechChunk> {
        // The text was replaced rather than extended (a status line swapped for the answer):
        // continue from the part both versions share.
        if (!fullText.startsWith(consumedText)) {
            consumed = fullText.commonPrefixWith(consumedText).length
        }
        val limit = if (final) fullText.length else stableEnd(fullText, consumed)
        if (limit <= consumed) return emptyList()
        val piece = fullText.substring(consumed, limit)
        consumed = limit
        consumedText = fullText.substring(0, limit)
        var chunks = SpeechPlan.plan(piece, english, arabic)
        if (!final && chunks.isNotEmpty()) {
            // More text is coming: the last pause is a sentence or clause pause, not a paragraph end.
            val last = chunks.last()
            val endsInClause = piece.trimEnd().lastOrNull()?.let { it in CLAUSE_END } == true
            val pause = if (endsInClause) SpeechPlan.PAUSE_CLAUSE
            else minOf(last.pauseAfterMs, SpeechPlan.PAUSE_QUESTION)
            chunks = chunks.dropLast(1) + last.copy(pauseAfterMs = pause)
        }
        if (chunks.isNotEmpty()) emittedAny = true
        return chunks
    }

    /** End of the text after [from] that is safe to speak now, or [from] when there is none yet. */
    private fun stableEnd(text: String, from: Int): Int {
        var limit = text.length
        // Inside an unfinished code block or thinking block nothing is speakable yet.
        val fence = openFenceStart(text)
        if (fence >= 0) limit = minOf(limit, fence)
        val think = text.lastIndexOf("<think>", ignoreCase = true)
        if (think >= 0 && text.indexOf("</think>", think, ignoreCase = true) < 0) limit = minOf(limit, think)
        if (limit <= from) return from

        var best = -1
        var i = limit - 1
        while (i > from) {
            val c = text[i]
            if (c == '\n') { best = i + 1; break }
            if (c.isWhitespace() && text[i - 1] in SENTENCE_END && boundaryOk(text, i - 1)) { best = i; break }
            i--
        }
        if (best > from) return best
        if (emittedAny) return from
        // Nothing spoken yet: start with the opening clause once it is long enough.
        val window = text.substring(from, limit)
        if (window.length < FIRST_CLAUSE_MIN * 2) return from
        val cut = window.lastIndexOfAny(CLAUSE_END)
        return if (cut >= FIRST_CLAUSE_MIN && cut + 1 < window.length && window[cut + 1].isWhitespace()) from + cut + 1 else from
    }

    private fun boundaryOk(text: String, mark: Int): Boolean {
        if (text[mark] != '.') return true
        // "3. item", "e.g. x", "J. Smith": not sentence ends.
        if (mark >= 1 && text[mark - 1].isDigit()) return false
        if (mark >= 1 && text[mark - 1].isLetter() && (mark == 1 || !text[mark - 2].isLetter())) return false
        return true
    }

    private fun openFenceStart(text: String): Int {
        var idx = text.indexOf("```")
        var open = -1
        while (idx >= 0) {
            open = if (open < 0) idx else -1
            idx = text.indexOf("```", idx + 3)
        }
        return open
    }

    private companion object {
        const val FIRST_CLAUSE_MIN = 28
        const val SENTENCE_END = ".!?…。！？؟۔"
        val CLAUSE_END = charArrayOf(',', ';', ':', '—', '،', '؛')
    }
}
