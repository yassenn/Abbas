package ai.alal.app.perf

/**
 * Stage timings for one chat turn, from Send to the finished answer.
 *
 * Holds durations, token counts and sizes only: never the question, the answer or any
 * retrieved text, so a trace line is safe to log. Logging happens only when [enabled]
 * (debug builds). Pure Kotlin, unit tested.
 */
class PerfTrace(private val clock: () -> Long = System::nanoTime) {
    private val start = clock()
    private val stages = LinkedHashMap<String, Long>()
    private var lastMark = start

    /** Milliseconds since the trace began. */
    fun elapsedMs(): Long = (clock() - start) / 1_000_000

    /** Records how long the stage that just ended took. Repeated names add up. */
    fun mark(stage: String) {
        val now = clock()
        stages[stage] = (stages[stage] ?: 0L) + (now - lastMark) / 1_000_000
        lastMark = now
    }

    /** Records an absolute milestone (ms since start), first occurrence only. */
    fun milestone(name: String) {
        if (name !in stages) stages[name] = elapsedMs()
    }

    fun put(name: String, value: Long) {
        stages[name] = value
    }

    operator fun get(name: String): Long? = stages[name]

    /** "retrieval=12ms prefill=840ms first_token=901ms ..." in insertion order. */
    fun summary(): String = stages.entries.joinToString(" ") { (k, v) ->
        if (k.endsWith("_tok") || k.endsWith("_count") || k.endsWith("_chars")) "$k=$v" else "$k=${v}ms"
    }

    companion object {
        /** Set once at start-up; trace lines are written to logcat only when true. */
        @Volatile var enabled: Boolean = false
    }
}
