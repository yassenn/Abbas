package ai.alal.app.voice.neural

import ai.alal.app.voice.SpeechText

/** Splits text into sentences for streaming synthesis, so speech starts after the first one. */
object NeuralSentences {
    private val BOUNDARY = Regex("(?<=[.!?…。！？])\\s+|\\n+")
    private const val MIN_LEN = 12
    private const val MAX_LEN = 400

    /** One sentence per item (never merged); only over-long ones are split, at spaces. */
    private fun addSentence(out: MutableList<String>, s: String) {
        if (s.length > MAX_LEN) out.addAll(SpeechText.chunk(s, MAX_LEN)) else out.add(s)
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
