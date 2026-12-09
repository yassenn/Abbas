package ai.alal.app.voice.neural

import ai.alal.app.voice.SpeechText

/** Splits text into sentences for streaming synthesis, so speech starts after the first one. */
object NeuralSentences {
    private val BOUNDARY = Regex("(?<=[.!?…。！？])\\s+|\\n+")
    private const val MIN_LEN = 12
    private const val MAX_LEN = 300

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
                out.addAll(SpeechText.chunk(candidate, MAX_LEN))
                pending = ""
            }
        }
        if (pending.isNotEmpty()) out.addAll(SpeechText.chunk(pending, MAX_LEN))
        return out
    }
}
