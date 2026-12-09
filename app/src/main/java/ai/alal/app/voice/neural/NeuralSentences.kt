package ai.alal.app.voice.neural

import ai.alal.app.voice.SpeechText

/** Splits text into sentences for streaming synthesis, so speech starts after the first one. */
object NeuralSentences {
    private val BOUNDARY = Regex("(?<=[.!?…。！？])\\s+|\\n+")
    private const val MIN_LEN = 12
    const val MAX_LEN = 300
    private val CLAUSE_MARKS = charArrayOf(',', ';', ':', '—')

    /** One sentence per item (never merged); only over-long ones are split: clause marks first, then spaces. */
    private fun addSentence(out: MutableList<String>, s: String) {
        var rest = s.trim()
        while (rest.length > MAX_LEN) {
            val window = rest.substring(0, MAX_LEN + 1)
            var cut = window.lastIndexOfAny(CLAUSE_MARKS)
            // Cut after the mark; ignore clause marks too early to make a useful chunk.
            if (cut >= MAX_LEN / 3) {
                cut += 1
            } else {
                cut = window.lastIndexOf(' ')
                if (cut <= 0) cut = MAX_LEN
            }
            val head = rest.substring(0, cut).trim()
            if (head.isNotEmpty()) out.add(head)
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out.add(rest)
    }

    fun split(text: String): List<String> {
        val cleaned = SpeechText.clean(text)
        if (cleaned.isBlank()) return emptyList()
        val out = ArrayList<String>()
        var pending = ""
        for (raw in cleaned.split(BOUNDARY)) {
            val piece = raw.trim()
            if (piece.isEmpty()) continue
            val candidate = if (pending.isEmpty()) piece else "$pending $piece"
            if (candidate.length < MIN_LEN) {
                pending = candidate
            } else {
                addSentence(out, candidate)
                pending = ""
            }
        }
        if (pending.isNotEmpty()) addSentence(out, pending)
        return out
    }
}
