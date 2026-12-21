package ai.alal.app.inference

/**
 * Where each part of a chat prompt goes, chosen so the model's cache survives from one turn
 * to the next.
 *
 * The model keeps what it has already read and only reads what differs, from the first
 * difference onwards. So everything that changes from turn to turn (documents, web results,
 * phone data, remembered facts, tool instructions) is attached to the newest question at the
 * end of the prompt, and the system turn at the start holds only what stays the same. Putting
 * changing text in the system turn made every turn read the whole chat again.
 *
 * Pure Kotlin, unit tested.
 */
object PromptLayout {
    /** A context block up to this size stays attached to its question in later turns. */
    const val KEEP_IN_HISTORY_MAX_CHARS = 1_500

    const val HISTORY_MAX = 20
    const val HISTORY_STEP = 8

    private const val QUESTION_LABEL = "The user's message:"

    /** The newest user turn: this turn's context (if any), then the question itself. */
    fun userTurn(contextBlock: String, question: String): String {
        val block = contextBlock.trim()
        return if (block.isEmpty()) question else "$block\n\n$QUESTION_LABEL\n$question"
    }

    /**
     * Whether [contextBlock] should stay attached to its question in later turns. A small block
     * stays, so the next turn finds the earlier turns exactly as the model read them. A large
     * one (document excerpts, web pages) is left out to save room; the next turn then reads
     * the previous exchange once more, and nothing older.
     */
    fun keepInHistory(contextBlock: String): Boolean {
        val n = contextBlock.trim().length
        return n in 1..KEEP_IN_HISTORY_MAX_CHARS
    }

    /**
     * The most recent messages to send, at most [max]. Older messages are dropped [step] at a
     * time instead of one per turn: dropping one per turn moves the start of the prompt every
     * turn, which makes the model read the whole window again each time.
     */
    fun <T> historyWindow(history: List<T>, max: Int = HISTORY_MAX, step: Int = HISTORY_STEP): List<T> {
        if (history.size <= max) return history
        val over = history.size - max
        val drop = ((over + step - 1) / step) * step
        return history.subList(minOf(drop, history.size), history.size)
    }
}
