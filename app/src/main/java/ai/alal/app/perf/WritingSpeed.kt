package ai.alal.app.perf

/**
 * Tokens per second while the model is actually writing.
 *
 * The time before the first token (reading the prompt, lookups) is not writing, so it is left
 * out: a reply written at 23 tokens/s after a 40 s wait is still 23 tokens/s, not 1. A reply
 * made of several rounds (a tool lookup in between) adds up the writing time of each round.
 * Pure Kotlin, unit tested.
 */
class WritingSpeed(private val clock: () -> Long = System::nanoTime) {
    private var firstAt = 0L
    private var lastAt = 0L
    private var roundTokens = 0
    private var nanos = 0L
    private var intervals = 0

    /** Call once per token as it arrives. */
    fun token() {
        val now = clock()
        if (roundTokens == 0) firstAt = now
        lastAt = now
        roundTokens += 1
    }

    /** Call when one stream of tokens has ended (also safe to call with no tokens). */
    fun endRound() {
        if (roundTokens > 1) {
            nanos += lastAt - firstAt
            intervals += roundTokens - 1
        }
        roundTokens = 0
    }

    /** Tokens per second over the writing time only, or null when fewer than two tokens came. */
    fun tokensPerSecond(): Float? {
        endRound()
        if (intervals <= 0 || nanos <= 0L) return null
        return intervals / (nanos / 1_000_000_000f)
    }
}
