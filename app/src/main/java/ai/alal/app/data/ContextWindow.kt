package ai.alal.app.data

/** Pure helpers for the user-selectable context window (n_ctx). No Android dependencies. */
object ContextWindow {
    val STEPS = listOf(2048, 4096, 8192, 12288, 16384, 32768)

    /** Rough fp16 KV-cache cost per token (mid-size 3-4B model); an estimate, not exact. */
    const val KV_BYTES_PER_TOKEN = 96L * 1024
    const val RAM_SHARE_WARN = 0.25

    /** Steps offered for a model; [trainedContext] <= 0 means unknown (no cap). Never empty. */
    fun options(trainedContext: Int): List<Int> {
        if (trainedContext <= 0) return STEPS
        val capped = STEPS.filter { it <= trainedContext }
        return capped.ifEmpty { listOf(STEPS.first()) }
    }

    /** Closest allowed step to [value] (ties go to the smaller one). */
    fun snap(value: Int, options: List<Int> = STEPS): Int =
        options.minByOrNull { Math.abs(it - value) } ?: value

    /** [stored] == 0 means "use the model's default". Result is always one of [options] unless default is off-grid. */
    fun effective(stored: Int, modelDefault: Int, trainedContext: Int): Int {
        val opts = options(trainedContext)
        val base = if (stored > 0) snap(stored.coerceAtMost(opts.last()), opts) else modelDefault
        val safe = if (base <= 0) 4096 else base
        val capped = if (trainedContext > 0) minOf(safe, trainedContext) else safe
        return maxOf(capped, MIN_NCTX)
    }

    /** Never hand llama.cpp a zero/negative or tiny context. */
    const val MIN_NCTX = 512

    fun kvBytes(nCtx: Int): Long = nCtx.toLong() * KV_BYTES_PER_TOKEN

    fun kvExceedsRamShare(nCtx: Int, totalRamBytes: Long): Boolean =
        totalRamBytes > 0 && kvBytes(nCtx) > (totalRamBytes * RAM_SHARE_WARN).toLong()
}
